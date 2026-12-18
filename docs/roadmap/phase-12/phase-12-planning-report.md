# PulseTrace APM — Phase 12 Planning & Architecture Research
## Continuous Profiling & eBPF Zero-Code Instrumentation

**Date:** 2026-12-17  
**Repository:** `/Users/shivam/Desktop/APM_Tool`  
**Branch / HEAD:** `main` @ `b780b9d` (`chore: initialize PulseTrace APM Phase 0 foundation and research blueprint`)  
**Phase:** 12 — Planning Only *(zero application, frontend, schema, configuration, container, or test modifications performed)*  
**Readiness Disposition:** **READY WITH QUALIFICATIONS** *(Architecture and milestones `12A`–`12D` are actionable; final AGPL-3.0 vs Apache-2.0 licensing sign-off for Pyroscope vs Parca and Linux kernel `>=5.8` BTF target validation remain pre-implementation gates)*

---

## 1. Executive Summary

PulseTrace APM has completed Phases 0–11B, establishing a full-stack observability platform spanning Java bytecode instrumentation, polyglot OTel onboarding, Envoy `ext_authz`-authenticated two-tier OTLP ingestion (`spanmetrics` + `tail_sampling`), ClickHouse HA (`ReplicatedMergeTree` + 3-node Keeper), PostgreSQL control-plane metadata with PITR WAL archiving, bounded ClickHouse query isolation (`ClickHouseQueryExecutor`), dynamic service topology, custom dashboards, threshold/baseline alerting, SLOs & multi-window burn-rate alerts, deployment markers & release regression correlation, and deterministic causal RCA.

Phase 12 extends PulseTrace into **code-level hot-spot diagnosis** (**Continuous Profiling**) and **kernel-level zero-code observability** (**eBPF Zero-Code Instrumentation**), without rebuilding a custom profiler or kernel engine:
1. **Continuous Profiling (Milestone 12A):** Integrate **Grafana Pyroscope** as an independent profiling backend behind a PulseTrace `ProfilingQueryAdapter` in `apm-server` (with **Parca** documented as the Apache-2.0 alternative if AGPL-3.0 server redistribution is restricted). Keep ClickHouse focused on traces/metrics/logs/rollups rather than forcing raw `pprof`/JFR samples into trace tables. For Java, combine PulseTrace's existing Java agent with `async-profiler` + `otel-profiling-java` (`span_id`/`trace_id` correlation); for Go/Python/Node.js/.NET, support Pyroscope SDKs and node-level eBPF profiling.
2. **eBPF Zero-Code Instrumentation (Milestone 12B):** Adopt **OpenTelemetry eBPF Instrumentation (OBI)** (upstream CNCF/OTel project donated from Grafana Beyla, **Apache-2.0**) as an optional Kubernetes `DaemonSet` (and standalone Linux systemd unit) emitting standard OTLP traces and RED metrics into PulseTrace's existing Envoy → Tier-1 Collector → Tier-2 Collector → ClickHouse pipeline.
3. **Correlation, UI & Hardening (Milestones 12C & 12D):** Expose `/profiling` and `/ebpf` (or integrated Infrastructure/Topology views), contextual **Trace-to-Profile** (`span_id`) and **Deployment-to-Profile** differential flame graphs, RCA hot-spot evidence, granular Linux capabilities (`CAP_BPF`, `CAP_PERFMON`, never blanket `privileged: true` on `>=5.8` BTF kernels), and `<2%` CPU/memory overhead benchmarks.

---

## 2. Repository Baseline & 3. Existing Architecture Assessment

- **Git State:** `main` @ `b780b9d` with `101` uncommitted entries preserved untouched (`0` commits, pushes, or CI triggers).
- **Control & Query Plane:** Java 21 + Spring Boot `4.2.0` (`apm-server` packaging `apm-shared`, `apm-storage`, `apm-control-plane`, `apm-telemetry-ingestion`). All 11 ClickHouse analytical services run through `ClickHouseQueryExecutor` (`maxConcurrent`, `queueCapacity`, `maxPerTenant`, `max_execution_time`, Micrometer metrics).
- **Agent (`agent/`):** Independent Maven build (`pulsetrace-javaagent` + `pulsetrace-otel-extension`) using OTel Java Instrumentation + Byte Buddy (`minimal`/`balanced`/`full` profiles, HikariCP, Tomcat, PG SQLCommenter).
- **Ingestion Pipeline:** Envoy `v1.31` (`ext_authz` → `/api/v1/internal/auth/otlp`) → Tier-1 `otel-collector` (`0.167.0`, `spanmetrics` + `loadbalancing` by `traceID`) → Tier-2 `otel-collector-tail` (`tail_sampling` + `file_storage`) → ClickHouse `25.12.5`.
- **Packaging & Security:** Helm chart `deploy/helm/pulsetrace/` (`values-dev.yaml`, `values-prod.yaml`), Calico-verified `NetworkPolicy`, PostgreSQL `V1`–`V10` (`TenantContext`, RBAC, `audit_events`, ShedLock, `slos`, `deployment_markers`).

---

## 4. Open-Source Research & Comparison Tables

### 4.1 Continuous Profiling Comparison

| Dimension | Grafana Pyroscope | Parca (CNCF Sandbox) | OpenTelemetry `Profiles` Signal | `async-profiler` / JFR (Standalone) |
|---|---|---|---|---|
| **Repo & Docs** | `github.com/grafana/pyroscope` (`grafana.com/docs/pyroscope`) | `github.com/parca-dev/parca` (`parca.dev/docs`) | `github.com/open-telemetry/opentelemetry-proto` | `github.com/async-profiler/async-profiler` / JDK JFR |
| **License** | Server: **AGPL-3.0**; SDKs (`pyroscope-java`, `otel-profiling-java`): **Apache-2.0** | **Apache-2.0** (Server + Agent) | **Apache-2.0** | **Apache-2.0** (`async-profiler`) / GPLv2+CE (OpenJDK) |
| **Origin / Status** | Merged Pyroscope + Grafana Phlare; actively released | Active CNCF Sandbox | **Experimental / active development** (breaking changes possible) | Mature JVM-only profilers |
| **Profiling Dimensions** | CPU, wall-clock, alloc/heap, lock/mutex, goroutines, off-CPU (eBPF) | eBPF whole-system CPU & memory | Protocol/schema only (no storage backend) | CPU, alloc, lock, wall-clock (JVM only) |
| **Runtime Coverage** | Java (`async-profiler` + JFR fallback), Go, Python, Node.js, .NET, Rust, eBPF | Linux eBPF (Go, Rust, C/C++, Python/Node/JVM symbols) | Depends on SDKs / OTel eBPF Profiler | JVM only |
| **Trace-to-Profile** | **Native** via `otel-profiling-java` (`span_id` / `trace_id` tagging) | Partial / emerging | Planned in OTLP `Profiles` spec | Manual correlation unless wrapped by Pyroscope |
| **Multi-Tenancy** | Native `X-Scope-OrgID` tenant header | Label-based | Attribute-based | None |
| **Selection Verdict** | **RECOMMENDED** (if AGPL-3.0 unmodified server deployment is acceptable) | **BACKUP** (if strict Apache-2.0 is mandatory for commercial SaaS) | **ADAPTER TARGET** (do not couple directly yet) | **REUSE VIA PYROSCOPE** (`pyroscope.jar` bundles `async-profiler`) |

### 4.2 eBPF Zero-Code Instrumentation Comparison

| Dimension | OpenTelemetry eBPF Instrumentation (OBI) / Grafana Beyla | Cilium Hubble | Pixie (CNCF Sandbox) | Inspektor Gadget |
|---|---|---|---|---|
| **Repo & Docs** | `github.com/open-telemetry/opentelemetry-ebpf-instrumentation` / `grafana/beyla` | `github.com/cilium/hubble` | `github.com/pixie-io/pixie` | `github.com/inspektor-gadget/inspektor-gadget` |
| **License** | **Apache-2.0** (user-space) + GPL-compatible BPF | **Apache-2.0** + GPLv2 BPF | **Apache-2.0** | **Apache-2.0** + GPLv2 BPF |
| **Primary Focus** | Zero-code APM: HTTP/HTTPS/gRPC/Kafka/SQL RED metrics + OTLP spans | L3/L4/L7 network flows, DNS, NetworkPolicy drops | In-cluster debugging & full payload capture | Ad-hoc `kubectl` container/syscall debugging |
| **Export Format** | **Native OTLP** (gRPC/HTTP) | Prometheus / Hubble CLI / JSON | Internal RAM store + custom `PxL` UI | stdout / JSON / Prometheus |
| **K8s / Process Discovery** | Native K8s Pod/Deployment/Namespace + process discovery | Cilium CNI identity | K8s DaemonSet | K8s DaemonSet / CLI |
| **Kernel / BTF Req.** | Linux **>=5.8** CO-RE BTF (`>=5.17` for `bpf_loop` HTTP header parsing) | Linux >=4.19 / 5.x + **requires Cilium CNI** | Linux >=4.14 (higher RAM overhead) | Linux >=5.4 BTF |
| **Trace Propagation** | W3C `traceparent` via socket/TLS/TC hooks (`CAP_NET_ADMIN`) & Go/Node runtime hooks | No application span injection | Passive correlation | No |
| **Selection Verdict** | **RECOMMENDED** (native OTLP, CNI-agnostic, low overhead) | **REJECTED for APM** (CNI-locked to Cilium) | **REJECTED** (heavy RAM store, non-OTLP) | **REJECTED** (ad-hoc CLI, not continuous APM) |

**Explicit Distinction (eBPF vs Java Agent):**
- **eBPF Networking (Cilium/Hubble):** L3/L4 packet drops, DNS, socket flows.
- **eBPF Application Instrumentation (OBI/Beyla):** Kernel/uprobe HTTP, TLS, gRPC, SQL, Kafka spans & RED metrics for **uninstrumented** runtimes (Go, Python, Node.js, .NET, Rust, Nginx).
- **PulseTrace Java Agent (`pulsetrace-javaagent`):** In-process bytecode spans, HikariCP/Tomcat JMX, PostgreSQL SQLCommenter, exception stacktraces, and `otel-profiling-java` `span_id` profiling tags. **Rule:** OBI excludes processes already instrumented by `pulsetrace-javaagent` (via port/process/OTel-SDK detection) to prevent duplicate spans.

---

## 5. Build-versus-Buy Decisions

| Component | Strategy | Rationale |
|---|---|---|
| **Profiling Storage & Query Engine** | **Integrate** (Grafana Pyroscope; Parca fallback) | Eliminates building custom `pprof`/block compression, symbolication, and flame-graph diffing. |
| **Java Span-Level Profiler** | **Direct Reuse** (`pyroscope-java` / `otel-profiling-java` wrapping `async-profiler`) | Safepoint-unbiased CPU/alloc/lock + `span_id` tagging. |
| **Control-Plane Profiling Proxy** | **Custom Build (Small Adapter)** (`ProfilingQueryAdapter` in `apm-server`) | Enforces PulseTrace `TenantContext`, RBAC, `X-Scope-OrgID`, and shields UI from experimental OTel `Profiles` churn. |
| **eBPF Zero-Code Collector** | **Integrate** (OpenTelemetry eBPF Instrumentation / OBI) | Emits standard OTLP directly into Envoy + Tier-1/Tier-2 Collectors. |
| **Profiling & eBPF UI** | **Extend** (`/profiling` + contextual links in `/traces`, `/services`, `/slos`, `/rca`) | Preserves PulseTrace Ant Design + React UI without embedding Grafana iframes. |

---

## 6. Recommended Target Architecture & Data Flow

```mermaid
flowchart LR
  subgraph K8sNode["Linux / Kubernetes Node"]
    JavaApp["Java App + PulseTrace Agent + otel-profiling-java"]
    PolyApp["Go / Python / Node / .NET App"]
    OBI["OBI eBPF DaemonSet (CAP_BPF, CAP_PERFMON)"]
  end

  subgraph Ingestion["Existing PulseTrace OTLP Pipeline"]
    Envoy["Envoy Edge (:4317/:4318 ext_authz)"]
    T1["Tier-1 OTel Collector (spanmetrics + loadbalancing)"]
    T2["Tier-2 Tail Collector (tail_sampling)"]
    CH[("ClickHouse HA (Traces, Rollups, Topology)")]
  end

  subgraph ProfilingPlane["New Profiling Plane (Phase 12A)"]
    Pyro[("Grafana Pyroscope (Object/PVC Storage, X-Scope-OrgID)")]
  end

  subgraph ControlPlane["PulseTrace Control & Query Plane (apm-server)"]
    API["Spring Boot REST + RBAC + TenantContext"]
    Adapter["ProfilingQueryAdapter + RcaAnalysisService"]
    PG[("PostgreSQL (Users, SLOs, Deployments)")]
  end

  JavaApp -->|"OTLP Traces/Metrics"| Envoy
  PolyApp -.->|"Socket / uprobe / TLS"| OBI
  OBI -->|"OTLP Traces/RED (excluded if OTel SDK active)"| Envoy
  Envoy --> T1 --> T2 --> CH
  JavaApp -->|"pprof + span_id"| Pyro
  OBI -->|"Node eBPF CPU Profiles (optional)"| Pyro
  API --> Adapter
  Adapter -->|"X-Scope-OrgID"| Pyro
  API --> CH
  API --> PG
```

### Correlation Model (Honest Boundaries)
- **Service / Environment / Deployment Version:** Pyroscope labels (`service_name`, `deployment_environment`, `service_version`) align 1:1 with OTel ResourceAttributes and Phase 11B `deployment_markers`, enabling **Deployment-to-Profile** differential flame graphs (`v2.3.0` vs `v2.4.0`).
- **Trace-to-Profile (`span_id`):** **Supported** for Java via `otel-profiling-java` (`async-profiler` tags samples with active `span_id` / `trace_id`) and Go (`pprof` labels). **Not promised** for eBPF-only or async/uninstrumented runtimes where user-space `span_id` context is unavailable—UI gracefully falls back to **time-window + service-name** filtering for those spans.
- **eBPF-to-Topology & RCA:** OBI emits standard `SpanKind = Client/Server` OTLP spans with `peer.address` / `db.system`, which automatically flow through `otel_service_edges_1m_mv` into `/topology` and `RcaAnalysisService`!

---

## 7. Security, Isolation & Operational Requirements

1. **Least-Privilege Linux Capabilities (No blanket `privileged: true` on Kernel `>=5.8`):**
   - Core OBI capabilities: `CAP_BPF`, `CAP_PERFMON`, `CAP_NET_RAW`, `CAP_SYS_PTRACE`, `CAP_DAC_READ_SEARCH`, `CAP_CHECKPOINT_RESTORE`.
   - `CAP_NET_ADMIN` added **only** when TC network-level `traceparent` propagation is enabled.
   - `CAP_SYS_ADMIN` **not** granted by default (required only on legacy `<5.8` kernels lacking `CAP_BPF`/`CAP_PERFMON`, or optional Go `bpf_probe_write_user`).
2. **Host Access & Pod Security:** OBI DaemonSet requires `hostPID: true` and read-only `/sys/kernel/btf/vmlinux` + `/proc` mounts; **never** grant `hostNetwork: true` unless TC host-interface inspection requires it. Isolate OBI into a dedicated namespace/DaemonSet (`--set ebpf.enabled=true`) with `PodSecurity` `privileged` scoped strictly to that DaemonSet, while `apm-server`, `envoy`, `otel-collector*`, and `synthetic-runner` remain `restricted`.
3. **Privacy & Payload Safety:** OBI extracts L7 metadata (method, route, status code, SQL operation/table); **disable raw SQL parameter/HTTP body capture** by default so PII/secrets never enter OTLP spans.
4. **Tenant Isolation:**
   - **Profiling:** `ProfilingQueryAdapter` in `apm-server` injects `X-Scope-OrgID: <TenantContext.requireTenantId()>` on every Pyroscope query; Pyroscope port `:4040` is `ClusterIP` only (never exposed publicly), and ingestion agents authenticate through Envoy/API-key or cluster-internal `X-Scope-OrgID` mapping.
   - **eBPF:** OBI tags tenant via Kubernetes namespace/deployment annotation or Envoy `X-APM-API-Key` header.
5. **Environments Matrix:**
   - **Local Dev (macOS Docker):** Java `async-profiler` / JFR works inside Linux containers; CO-RE eBPF requires Linux kernel (Docker Desktop LinuxKit VM supports basic eBPF, but full kernel BTF validation should target Linux/kind/cloud VMs).
   - **K8s Staging / Prod:** Dedicated OBI DaemonSet on Linux `>=5.8` (`>=5.17` for full HTTP header parsing) with `BTF` enabled; graceful no-op/warning if kernel unsupported.
   - **Standalone Linux Hosts:** Optional `pulsetrace-obi.service` systemd unit forwarding OTLP to Envoy `:4317`.

---

## 8. UI/UX Proposal

Preserve PulseTrace's Ant Design + `uPlot` design system without broad redesign:
1. **New `/profiling` Route (`ProfilingPage`):** Service/Environment/Profile-Type (`CPU`, `ALLOC`, `LOCK`, `WALL`) selectors, interactive flame graph viewer, and **Compare Mode** (Time Range A vs B, or Deployment Version A vs B differential flame graph).
2. **Contextual Drill-Downs in Existing Pages:**
   - **`TracesPage`:** Add a `"Profile"` tab in Span Details (queries `ProfilingQueryAdapter` by `spanId` when Java/Go `span_id` tags exist, or falls back to `[spanStart, spanEnd]` + `serviceName`).
   - **`SlosPage` (Deployment Regression Drawer) & `RcaPage`:** Add `"Compare Profile Before/After Deploy"` link opening `/profiling` pre-filtered to `before`/`after` windows.
   - **`ApplicationsPage` (Onboarding):** Add `"Zero-Code eBPF (Linux/K8s)"` tab alongside Java/Node/Python/Go/.NET snippets.

---

## 9. Storage & Capacity Model (Measurement Plan)

Because profiling overhead and Pyroscope block sizes depend heavily on stack depth, symbol count, and sampling rate:
- **Defaults:** CPU sampling `100 Hz` (`10ms` interval, or `19 Hz` for ultra-low-overhead prod), allocation profiling `512 KiB` TLAB threshold.
- **Estimated Variables:** Pyroscope compresses repeated stack frames heavily (`~5–20 KB/s` per active service instance at `100 Hz` -> `~0.4–1.7 GB/day` per service instance, stored on Pyroscope PVC/S3 with configurable `7d`–`14d` retention).
- **Mandatory Phase 12D Benchmark Plan:** Measure **uninstrumented baseline vs OBI-only vs Java-agent + `otel-profiling-java`** on a realistic Spring Boot + Go workload using `k6` (`cpu%`, `rss_mb`, `p95_latency_ms`, `throughput_rps`, target `<2%` CPU & `<2%` p95 regression).

---

## 10. Proposed Phase 12 Milestone Breakdown (12A–12D)

### Phase 12A — Continuous Profiling Foundation
- **Scope & Objectives:** Deploy Grafana Pyroscope in `deploy/helm/pulsetrace/` (`--set profiling.enabled=true`) + `docker-compose.yml` optional profile; implement `ProfilingQueryAdapter` + `/api/v1/profiling/**` in `apm-server`; bundle `otel-profiling-java` / `pyroscope-java` option in `agent/`.
- **Architecture & Dependencies:** Depends on Phase 11A Helm chart. No PostgreSQL schema changes required unless saving profile bookmarks; ClickHouse unchanged.
- **APIs & Security:** `GET /api/v1/profiling/labels`, `/api/v1/profiling/flamegraph`, `/api/v1/profiling/diff` (`TenantContext` -> `X-Scope-OrgID`, `TELEMETRY_READ` RBAC, bounded timeout).
- **Test & Acceptance Criteria:** Java sample app pushes CPU/alloc profiles + `span_id` tags to Pyroscope; `apm-server` returns tenant-isolated flame graph JSON; cross-tenant query returns empty/403.
- **Exclusions:** No eBPF DaemonSet yet; no UI flame graph yet (or minimal smoke).

### Phase 12B — eBPF Zero-Code Instrumentation
- **Scope & Objectives:** Package OpenTelemetry eBPF Instrumentation (OBI) as an optional Kubernetes `DaemonSet` in `deploy/helm/pulsetrace/` (`--set ebpf.enabled=true`) and Linux systemd guide; configure OTLP export to Envoy (`:4317`) with API key / tenant metadata and OTel-SDK exclusion rules.
- **Dependencies:** Phase 11A Helm + Phase 3–6 OTLP/Topology pipeline.
- **Security & Kernel:** Granular capabilities (`CAP_BPF`, `CAP_PERFMON`, `CAP_NET_RAW`, `CAP_SYS_PTRACE`, `CAP_DAC_READ_SEARCH`, `CAP_CHECKPOINT_RESTORE`); PII body capture disabled.
- **Test & Acceptance Criteria:** Uninstrumented Go/Node.js HTTP + PostgreSQL app on Linux/kind emits OTLP traces & RED metrics into ClickHouse and appears in `/services` and `/topology` without code changes; Java app with `pulsetrace-javaagent` is excluded from duplicate OBI spans.
- **Exclusions:** No Cilium Hubble CNI dependency; no raw packet payload capture.

### Phase 12C — Correlation, UI & RCA Integration
- **Scope & Objectives:** Build `/profiling` (`ProfilingPage.tsx`) with CPU/Alloc/Lock flame graphs + differential comparison; add `"Profile"` tab to `TracesPage`, `"Compare Profiles"` action to `SlosPage` regression drawer, eBPF onboarding tab in `ApplicationDetailPage`, and profiling hot-spot summary in `RcaAnalysisService` / `RcaPage`.
- **Dependencies:** Phase 12A + Phase 12B + Phase 11B.
- **Test & Acceptance Criteria:** Vitest + `tsc -b && vite build` pass; live trace-to-profile drilldown from `TracesPage` and before/after deployment diff from `SlosPage` verified in Chrome.
- **Exclusions:** No unrelated UI redesign.

### Phase 12D — Performance, Security & Production Hardening
- **Scope & Objectives:** Run `k6` overhead benchmarks (uninstrumented vs OBI vs Java `otel-profiling-java`), validate Kubernetes `PodSecurity` isolation, kernel `<5.8` graceful fallback, Pyroscope S3/retention tuning, and write Phase 12 completion report.
- **Acceptance Criteria:** Measured CPU/latency overhead documented (`<2%` target), zero privilege escalation on non-eBPF pods, Pyroscope retention/backup documented.

---

## 11. Architecture Decision Records (ADRs 1–12)

| # | Decision Area | Recommended Decision | Unresolved / Qualification |
|---|---|---|---|
| **ADR-1** | Profiling Backend | **Grafana Pyroscope** behind `ProfilingQueryAdapter` | Confirm AGPL-3.0 server compliance vs **Parca (Apache-2.0)** before 12A |
| **ADR-2** | Profiling Storage | **Pyroscope native block/object storage** (not ClickHouse) | Retention default `7d` dev / `14d` prod |
| **ADR-3** | Profiling Ingestion | Direct `pyroscope-java` / SDK push (or OTel Collector when `Profiles` stabilizes) | Monitor OTel `Profiles` spec stability |
| **ADR-4** | eBPF Selection | **OpenTelemetry eBPF Instrumentation (OBI)** (Apache-2.0) | Beyla compatible downstream |
| **ADR-5** | Deployment Model | Optional K8s `DaemonSet` (`ebpf.enabled=true`) + Linux systemd | Unsupported on macOS native host (requires Linux VM/node) |
| **ADR-6** | Runtime Coverage | Java (`async-profiler`+JFR) + Go/Python/Node/.NET via Pyroscope SDKs & OBI | — |
| **ADR-7** | Trace-to-Profile | `otel-profiling-java` `span_id` tagging; time-window fallback elsewhere | Honest fallback when `span_id` absent |
| **ADR-8** | eBPF-to-Topology | OBI OTLP `Client`/`Server` spans -> existing `otel_service_edges_1m_mv` | Exclude OTel-agent-instrumented PIDs |
| **ADR-9** | Tenant Isolation | `ProfilingQueryAdapter` enforces `X-Scope-OrgID: <tenantId>`; Pyroscope internal only | Never trust client-supplied org header |
| **ADR-10** | Security Model | Granular `CAP_BPF`/`CAP_PERFMON` on OBI DaemonSet only; `apm-server` stays `restricted` | `CAP_SYS_ADMIN` avoided on `>=5.8` |
| **ADR-11** | UI Integration | Dedicated `/profiling` + contextual drilldowns in `Traces`, `Slos`, `Rca` | No Grafana iframe embedding |
| **ADR-12** | Capacity/Retention | `100 Hz` CPU / `512 KiB` alloc; `7d`–`14d` Pyroscope retention | Validate via 12D `k6` benchmark |

---

## 12. Source References

- Grafana Pyroscope (`grafana/pyroscope`, AGPL-3.0) & `grafana/otel-profiling-java` (Apache-2.0)
- Parca (`parca-dev/parca`, CNCF Sandbox, Apache-2.0)
- OpenTelemetry `Profiles` Signal & OTLP Profiling docs
- OpenTelemetry eBPF Instrumentation (`open-telemetry/opentelemetry-ebpf-instrumentation`, Apache-2.0) & Grafana Beyla (`grafana/beyla`)
- Cilium Hubble (`cilium/hubble`), Pixie (`pixie-io/pixie`), Inspektor Gadget (`inspektor-gadget/inspektor-gadget`)

---

## 13. Final Readiness Assessment & Handover

- **Final Disposition:** **READY WITH QUALIFICATIONS**
- **Qualification:** Confirm legal/licensing preference (**Grafana Pyroscope AGPL-3.0** unmodified server vs **Parca Apache-2.0**) and target Linux kernel version (`>=5.8` CO-RE BTF) prior to implementation.
- **Recommended First Implementation Milestone:** **Phase 12A — Continuous Profiling Foundation** (`ProfilingQueryAdapter` + Pyroscope Helm/Compose integration + Java `otel-profiling-java` support).
- **STOP:** Awaiting explicit authorization before beginning Phase 12A implementation.
