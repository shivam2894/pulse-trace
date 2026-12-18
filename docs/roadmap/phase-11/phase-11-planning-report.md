# PulseTrace APM — Phase 11 Comprehensive Planning & Architecture Assessment

**Date:** 2026-12-16  
**Repository:** `/Users/shivam/Desktop/APM_Tool`  
**Branch / HEAD:** `main` @ `b780b9d` (`chore: initialize PulseTrace APM Phase 0 foundation and research blueprint`)  
**Assessment Mode:** Strictly Planning-Only *(zero application, frontend, schema, configuration, container, or test modifications performed)*  
**Current Platform Baseline:** Phases 0–10B + Phase 10B Qualification Closure (`PASS WITH QUALIFICATIONS`)

---

## 1. Executive Summary

PulseTrace APM has completed Phases 0 through 10B Qualification Closure, evolving from a Java-centric research blueprint into a working, end-to-end observability platform spanning Java bytecode instrumentation, polyglot OpenTelemetry onboarding, Envoy `ext_authz`-authenticated two-tier OTLP ingestion (`spanmetrics` + trace-ID-affine `tail_sampling`), ClickHouse analytical storage and rollups, dynamic service topology, custom dashboards, threshold/baseline alerting with causal RCA, host/container infrastructure metrics, log management, Browser RUM, independent database monitoring (PostgreSQL, MySQL, MariaDB, Redis + opt-in PostgreSQL SQLCommenter), isolated HTTP/Playwright synthetic monitoring, multi-user PostgreSQL RBAC, OIDC PKCE SSO, `TenantContext` isolation, ShedLock distributed coordination, and automated backup/restore.

Phase 10B Qualification Closure (`docs/roadmap/phase-10B-closure/phase-10B-closure-report.md`) closed live OIDC integration, `FilterRegistrationBean` OTLP rate-limit remediation (`14,416 spans/s` @ 0% `429`, `23,552 spans/s` peak @ 20 VUs, `498,650` spans accepted with `0` refused), full cross-tenant isolation, and ShedLock safety, leaving **two environmental/deployment qualifications**:
1. **Synthetic Runner OS/Network-Level Egress Isolation:** `apm-synthetic-runner` uses `cap_drop: [ALL]` and `no-new-privileges: true`, preventing in-container `iptables`. While `synthetic_egress` blocks Docker-internal services, production enforcement against RFC1918 and cloud metadata (`169.254.169.254/32`) requires Kubernetes `NetworkPolicy` or a dedicated egress proxy.
2. **ClickHouse Production Sizing & High Availability:** Single-node ClickHouse reached `1.808 GiB / 2 GiB` (`90.39%`) under `k6` burst load; production requires `ReplicatedMergeTree` with a dedicated 3-node `clickhouse-keeper` ensemble and appropriately sized memory/storage.

**Strategic Recommendation:** Split Phase 11 into two focused, high-leverage sub-phases before expanding into heavy kernel/profiling signals:
- **Phase 11A — Production Packaging, HA Storage & Security Hardening:** Close both Phase 10B qualifications via Kubernetes Helm/Kustomize deployment manifests, `NetworkPolicy` egress isolation, ClickHouse Keeper + `ReplicatedMergeTree` HA, PostgreSQL WAL archiving (`pgBackRest`/`WAL-G`), and query/ingestion rate-limit decoupling.
- **Phase 11B — SLOs, Error Budgets, Deployment Markers & Release Correlation:** Deliver the highest-value missing enterprise APM workflows (OpenSLO-aligned SLO burn-rate tracking and CI/CD release regression correlation) on top of the existing Phase 5–7 rollup and RCA engine.
- **Phases 12–14:** Progress sequentially to Continuous Profiling (Grafana Pyroscope + experimental OTel `Profiles` abstraction) & eBPF zero-code instrumentation (OpenTelemetry eBPF Instrumentation / OBI / Beyla), OpAMP Collector fleet management + extended DBM/SAML/SCIM, and AI/LLM Observability (OTel GenAI Semantic Conventions).

---

## 2. Mandatory Repository & Documentation Baseline

### 2.1 Git & Working Tree State
- **Branch & HEAD:** `main` @ `b780b9d` (`chore: initialize PulseTrace APM Phase 0 foundation and research blueprint`)
- **Uncommitted Entries:** `93` entries in `git status --short` encompassing Phases 1–10B Closure and UI Excellence. Zero destructive Git operations, commits, or branch switches were performed.

### 2.2 Verified Repository Inventory
- **Backend (`backend/pom.xml`):** Java `21`, Spring Boot `4.2.0` (`spring-boot-starter-parent`), 5 Maven modules: `apm-shared`, `apm-storage`, `apm-control-plane`, `apm-telemetry-ingestion`, `apm-server`.
- **PostgreSQL Migrations (`backend/apm-control-plane/src/main/resources/db/migration/`):** `V1__init_control_plane.sql` through `V9__phase10b_shedlock.sql` (9 migrations).
- **ClickHouse Migrations (`infra/clickhouse/migrations/`):** `001_init_telemetry.sql` through `006_phase9_synthetics.sql` (6 migrations).
- **Agent (`agent/`):** Independent Maven build containing `pulsetrace-javaagent` and `pulsetrace-otel-extension`.
- **Frontend (`frontend/package.json`):** React `18.3.1`, Ant Design `5.22.5`, `@tanstack/react-query` `5.62.7`, `cytoscape` `3.35.1`, `uplot` `1.6.32`, `react-grid-layout` `3.0.0`, `motion` `15.0.3`, `web-vitals` `6.2.3`, Vite `5.4.11`, Vitest `2.1.8`, Orval `7.3.0`.
- **Infrastructure (`infra/`):** `docker-compose.yml`, `envoy/`, `otel-collector/`, `alertmanager/`, `clickhouse/`, `scripts/`, `logs/`.

### 2.3 Latest Verified Test Baselines (from Phase 10B Closure)
| Component | Baseline Result | Source |
|---|---|---|
| **Backend (`mvn test`, `pgtest`)** | `54/54` passed, `0` failed, `0` skipped | `phase-10B-closure-report.md` |
| **Synthetic Runner (`npm test`)** | `5/5` passed | `phase-10B-closure-report.md` |
| **Frontend (`vitest run` + `vite build`)** | `12/12` files, `31/31` tests passed | `phase-10B-closure-report.md` |
| **Java Agent (`agent/`)** | `8/8` tests passed | Phase 9 M2 / Phase 10 baseline |

---

## 3. Current Architecture Assessment

### 3.1 Control Plane, Query Plane & Security
- **Deployment Unit:** `apm-server` packages `apm-shared`, `apm-storage`, `apm-control-plane`, and `apm-telemetry-ingestion` in a single Spring Boot `4.2.0` / Java `21` process with separated Tomcat request handling (`max: 64`) and `telemetryIngestionExecutor` (`core: 4, max: 16, queue: 1024`).
- **Identity & Access Control:** PostgreSQL-backed RBAC (`V8`: `ORG_ADMIN`, `OPERATOR`, `DEVELOPER`, `VIEWER`, `authVersion` session invalidation) + OIDC Authorization Code with PKCE (`spring-boot-starter-oauth2-client`, `iss + sub` mapping, JIT provisioned role capped to `VIEWER`).
- **Tenant Isolation:** `TenantContext.requireTenantId()` enforced across PostgreSQL JPA queries (`findByIdAndTenantId`), ClickHouse parameterized queries (`ResourceAttributes['pulsetrace.tenant.id'] = {tenantId:String}`), `ApiKeyPrincipal.tenantId()` ingestion attribution, async `CompletableFuture` wrappers, and ShedLock `@Scheduled` jobs (`V9`, ShedLock `6.6.0`).
- **Audit & Self-Observability:** Append-only PostgreSQL `audit_events` (`V7`) + Audit Viewer UI; `/actuator/prometheus` and Collector `:8888/metrics` exposed.

### 3.2 Ingestion Edge & Telemetry Pipeline
- **Edge Gateway:** Envoy `v1.31` (`:4317` gRPC, `:4318` HTTP) performs `ext_authz` against `/api/v1/internal/auth/otlp` (shared internal secret `PULSETRACE_INTERNAL_AUTH_SECRET`, 30s Caffeine cache, `internal-auth-rpm=6000`).
- **Two-Tier Collector Pipeline:** Tier-1 `otel-collector` (`0.167.0`, non-root `10001:10001`, `file_storage` bbolt persistence) computes `spanmetrics` (`DELTA` 15s) and routes spans via `loadbalancing` (`traceID` affinity) to Tier-2 `otel-collector-tail-{1,2}` (`tail_sampling`: 100% errors, 100% `>=500ms`, 25% baseline) before writing to ClickHouse `25.12.5`.
- **Supporting Collectors & Runners:** `docker-socket-proxy:0.3.0` (read-only Docker API for `docker_stats`), `filelog` (`bbolt` checkpoints + Java multiline), `otel-collector-dbm` + `DbmTargetService` (PostgreSQL, MySQL, MariaDB, Redis), `apm-synthetic-runner` (`pwuser`, `512m`, isolated on `synthetic_egress`), and `apm-alertmanager:v0.28.1` (authenticated callback).

---

## 4. Architecture Evolution Assessment

Per `docs/architecture-evolution-policy.md`, architecture is evaluated against measured workload, operational isolation, and OSS maturity rather than locked to a permanent style.

1. **Keep `apm-server` Unified for Current Single-Cluster / `< 50k spans/s` Deployments:**
   - Phase 10B Closure proved `apm-server` handles `14,416`–`23,552 spans/s` with `p95 = 19.08ms–60.17ms`, and ShedLock `6.6.0` safely coordinates multiple `apm-server` replicas. Splitting `apm-control-plane` from `apm-storage` prematurely would add RPC serialization overhead without solving a verified bottleneck.
2. **Extract / Scale Only at Verified Quantitative Triggers:**
   - **Query-Path Isolation (`apm-query-service` or dedicated read pool):** Trigger when heavy analytical ClickHouse queries (Topology, Query Builder, RCA) starve control-plane/auth endpoints (`p95 > 200ms` on `/api/v1/internal/auth/otlp` or `/api/v1/auth/**`). Immediate Phase 11A mitigation: dedicated ClickHouse read `Executor` + per-tenant query concurrency/timeout guardrails (`max_execution_time`).
   - **ClickHouse HA (`clickhouse-keeper` + `ReplicatedMergeTree`):** Triggered **now** for production readiness—single-node `MergeTree` has zero failover and hit `90.39%` of the `2 GiB` dev container budget during `k6` bursts.
   - **Kafka Buffer:** Keep **deferred** until Collector `file_storage` (`bbolt`) cannot absorb sustained multi-minute ClickHouse maintenance/outage windows or ingestion exceeds `~100k spans/s` across multiple regions.
   - **Dedicated `synthetic-runner` Isolation:** Retain as an independent Node.js/Playwright service; enforce OS-level network egress via Kubernetes `NetworkPolicy` in production.

---

## 5. Comprehensive APM Feature-Gap Assessment (Domains A–I)

| Domain | Current PulseTrace State | Leading APM Benchmark (Datadog / Dynatrace / New Relic / SigNoz) | Gap & Priority |
|---|---|---|---|
| **A. Core APM & Distributed Tracing** | Java agent (`minimal`/`balanced`/`full`), polyglot OTel onboarding, Waterfall + Flame Graph, Error Grouping, `/jvm`, Topology, Rollups | Full parity across Go/Python/Node/.NET/Ruby/PHP, messaging/async span linking, trace-to-profile & trace-to-SLO drilldowns | **Low–Medium:** Deepen non-Java verification & exemplar links |
| **B. SLOs, SLIs & Error Budgets** | **Not Implemented** (only raw threshold/baseline alert rules in Phase 7) | First-class Availability/Latency SLIs, multi-window error-budget burn-rate alerts, SLO compliance widgets | **HIGH (Phase 11B)** |
| **C. Release Tracking & Change Correlation** | **Not Implemented** (service `version` attribute exists, no deployment event timeline) | CI/CD deployment markers on latency/error charts, automated regression detection post-deploy, RCA release correlation | **HIGH (Phase 11B)** |
| **D. Continuous Profiling** | **Deferred** (only JVM thread/GC snapshots) | Always-on CPU, heap/alloc, lock, and wall-clock flame graphs correlated with span IDs (Pyroscope / Parca / Datadog Profiler) | **Medium–High (Phase 12)** |
| **E. eBPF Zero-Code Instrumentation** | **Deferred** (`hostmetrics` + `docker_stats` only) | Kernel-level HTTP/gRPC/SQL/DNS/TLS golden signals without language agent injection (OBI / Beyla) | **Medium (Phase 12)** |
| **F. Collector & Agent Fleet Management** | **Partial** (Java agent ETag config polling; Collectors statically configured) | Centralized remote Collector config push, health, canary rollouts, binary upgrades via OpAMP | **Medium (Phase 13)** |
| **G. Extended Database Monitoring** | PostgreSQL, MySQL, MariaDB, Redis + opt-in PG SQLCommenter | Oracle (`DBMS_APPLICATION_INFO`), SQL Server, MongoDB, automated `EXPLAIN` plan capture & lock-tree visualization | **Medium (Phase 13)** |
| **H. AI / LLM & GenAI Observability** | **Not Implemented** | Token usage, TTFT, cost attribution, model latency, prompt/completion trace inspection, RAG/agent spans (OTel GenAI) | **Strategic Growth (Phase 14)** |
| **I. Enterprise Production Ops, HA & Packaging** | Docker Compose dev stack, manual backup/restore scripts, OIDC PKCE + RBAC | Kubernetes Helm/Kustomize, `NetworkPolicy`, ClickHouse HA (`Keeper`), PG WAL archiving, Multi-Org onboarding UI, SAML 2.0 / SCIM | **CRITICAL (Phase 11A + Phase 13)** |

---

## 6. Phase 10B Qualification Carry-Forward & Remediation Plan

### Qualification 1: Synthetic Runner OS/Network-Level Egress Isolation (`Qualification C`)
- **Verified Gap:** `apm-synthetic-runner` drops all Linux capabilities (`cap_drop: [ALL]`, `no-new-privileges: true`), so `iptables` cannot run inside the container. In Docker Compose, `synthetic_egress` blocks internal service DNS (`apm-postgres`, `apm-clickhouse`, etc.), but Chromium could still attempt RFC1918 (`10.0.0.0/8`, `172.16.0.0/12`, `192.168.0.0/16`) or cloud metadata (`169.254.169.254/32`) egress if reachable on the host/VPC network, bypassing Chromium-only route interception via WebRTC/raw sockets or DNS rebinding edge cases.
- **Phase 11A Remediation:**
  1. Ship a Kubernetes `NetworkPolicy` (`policyTypes: [Egress]`) for the `apm-synthetic-runner` Deployment allowing **only**: (a) UDP/TCP `:53` to `kube-dns`/`CoreDNS`, (b) internal OTLP submission to `envoy:4318`, and (c) `0.0.0.0/0` **with explicit `except` blocks** excluding `169.254.169.254/32`, `10.0.0.0/8`, `172.16.0.0/12`, `192.168.0.0/16`, `100.64.0.0/10`, and `127.0.0.0/8`.
  2. Enforce `hostNetwork: false` via Pod Security Standards (`restricted` profile), since `hostNetwork: true` pods bypass `NetworkPolicy`.
  3. Document CNI requirement (Calico, Cilium, Antrea, or GKE Dataplane V2 / AWS VPC CNI with policy enforcement) and optional dedicated egress proxy (`tinyproxy`/`envoy` forward proxy) for non-Kubernetes VM deployments.

### Qualification 2: ClickHouse Production Sizing & High Availability (`Qualification B / Runtime`)
- **Verified Gap:** Under `k6` Stage 2/3 (`498,650` spans ingested, `124,600` persisted), `apm-clickhouse` hit `1.808 GiB / 2 GiB` (`90.39%` memory) on a single `MergeTree` node.
- **Phase 11A Remediation:**
  1. Migrate ClickHouse DDL templates (`001`–`006` production overlay) from `MergeTree` / `SummingMergeTree` to `ReplicatedMergeTree` / `ReplicatedSummingMergeTree` using `ON CLUSTER` macros (`{shard}`, `{replica}`).
  2. Deploy a **dedicated 3-node `clickhouse-keeper` ensemble** across 3 Availability Zones / failure domains (never co-located on heavy ClickHouse data nodes), provisioned on SSD/NVMe with `2–4 vCPU` and `4–8 GiB RAM` baseline (`8–16 GiB+` for high DDL/part churn) per official ClickHouse Keeper guidelines.
  3. Set production ClickHouse server baseline (`16–32 GiB RAM`, `4–8 vCPU`, `max_server_memory_usage_to_ram_ratio = 0.8`), explicit table TTLs, and `internal-auth-rpm` tuning on `apm-server` alongside Envoy `ext_authz` cache sizing.

---

## 7. Production Deployment Strategy

1. **Packaging (`deploy/helm/pulsetrace/`):** Official Helm chart with separate sub-charts/values profiles for `dev` (single-node Compose parity) and `prod` (HA Kubernetes).
2. **Stateless Control & Ingestion Tier:**
   - `envoy` Deployment (`>=2` replicas, HPA on CPU/RPS, PodDisruptionBudget `minAvailable: 1`).
   - `otel-collector` Tier-1 Deployment (`>=2` replicas, `spanmetrics` + `loadbalancing` by `traceID` targeting headless Service DNS of Tier-2).
   - `otel-collector-tail` StatefulSet (`>=2` replicas, stable headless DNS + `PVC` for `file_storage` bbolt queue).
   - `apm-server` Deployment (`>=2` replicas, ShedLock `V9` coordinating DBM/Alerting/Synthetics, Prometheus `/actuator/prometheus` `ServiceMonitor`).
   - `apm-synthetic-runner` Deployment (`cap_drop: [ALL]`, `readOnlyRootFilesystem`, strict `NetworkPolicy`).
3. **Stateful Data Tier:**
   - **PostgreSQL 16+:** Primary + Standby streaming replication (e.g., CloudNativePG or managed RDS/Cloud SQL) with continuous WAL archiving (`pgBackRest` or `WAL-G`) for point-in-time recovery (PITR).
   - **ClickHouse 25.12+:** 2+ replicas per shard (`ReplicatedMergeTree`) + 3 dedicated `clickhouse-keeper` nodes on NVMe/SSD + scheduled `clickhouse-backup` to S3/GCS.
4. **Secrets & TLS:** External Secrets Operator / Kubernetes `Secret` injection for `PULSETRACE_INTERNAL_AUTH_SECRET`, `PULSETRACE_ALERTMANAGER_SINK_SECRET`, OIDC client secrets, and mTLS/TLS termination at Ingress/Envoy.

---

## 8. Performance & Scalability Roadmap

| Bottleneck / Target | Current Measured Baseline | Phase 11+ Target & Engineering Action |
|---|---|---|
| **Envoy `ext_authz` Single-IP Throttling** | `14,416 spans/s` @ 0% `429`; `internal-auth-rpm=6000` (`~100 req/s`) throttled Stage 2/3 (`23.5k` peak) | Configurable `internal-auth-rpm` per Envoy replica + longer `ext_authz` cache TTL (`60s`–`120s` with negative-cache separation) + per-API-key token bucket in Envoy/Redis if needed |
| **ClickHouse Burst Memory** | `1.808 GiB / 2 GiB` (`90.39%`) under `k6` | Dedicated `16–32 GiB` ClickHouse nodes, `async_insert=1` / `wait_for_async_insert=0` tuning on Collector exporter, `max_bytes_before_external_group_by`, materialized rollup TTLs |
| **Query-Path Isolation** | Shared `apm-server` pool | Bounded ClickHouse query `Executor` + `max_execution_time=15` + per-tenant query rate limit so heavy Query Builder queries cannot degrade OTLP auth |
| **Continuous Regression** | Manual `k6` run in Phase 10B Closure | Automated `performance/k6/` CI/staging gate asserting `0%` `429` at baseline SLO and `< 0.1%` Collector dropped spans |

---

## 9. OSS Reuse Research & Technical Evaluation

| Target Capability | Recommended OSS Project | Technical Findings & Integration Notes |
|---|---|---|
| **ClickHouse HA Coordination** | **ClickHouse Keeper** (`clickhouse/ClickHouse`) | C++ Raft consensus; 3 dedicated nodes on SSD/NVMe (`2–4 vCPU`, `4–8 GiB RAM` baseline); eliminates external JVM ZooKeeper dependency. |
| **Kubernetes SSRF Egress Guard** | **Kubernetes `NetworkPolicy`** (`networking.k8s.io/v1`) | Native `ipBlock` + `except` blocks `169.254.169.254/32` & RFC1918 CIDRs; requires policy-capable CNI (Calico/Cilium) and `hostNetwork: false`. |
| **SLOs & Error Budgets** | **OpenSLO** (`openslo/openslo`) + **Pyrra** patterns (`pyrra-dev/pyrra`) | Adopt OpenSLO YAML/JSON schema for SLI/SLO specs (`ratioMetric`, `thresholdMetric`, `budgetingMethod`) and Pyrra-style multi-window burn-rate ClickHouse queries over Phase 5 `otel_metrics_rollup_1m`. |
| **Continuous Profiling** | **Grafana Pyroscope** (`grafana/pyroscope`) + **OTel `Profiles`** | **Critical Finding:** OpenTelemetry `Profiles` signal & OTLP profile protocol remain **experimental / under active development** with potential breaking changes. Reuse Pyroscope (`ebpf`/Java async-profiler/JFR) as the profiling backend behind an internal PulseTrace `ProfilingQueryAdapter` so OTLP `Profiles` can be swapped in once stable. |
| **eBPF Zero-Code Instrumentation** | **OpenTelemetry eBPF Instrumentation (OBI)** / **Grafana Beyla** | Grafana donated Beyla to CNCF/OpenTelemetry as **OBI** (`OTEL_EBPF_*` env vars, `obi_*` metrics, Config v2); Beyla wraps OBI core. Deploy as a Linux/Kubernetes `DaemonSet` emitting standard OTLP traces/metrics into PulseTrace's existing Envoy/Collector pipeline. |
| **Collector Fleet Management** | **OpenTelemetry OpAMP** (`open-telemetry/opamp-spec`) + **`opampsupervisor`** | Protobuf over WebSocket/HTTP; `opentelemetry-collector-contrib/cmd/opampsupervisor` manages Collector lifecycle, remote config push, health reporting, and cert rotation without building a custom agent daemon. |
| **AI / LLM Observability** | **OTel GenAI Semantic Conventions** + **OpenLLMetry** (`traceloop/openllmetry`) | Standard `gen_ai.*` span attributes (`gen_ai.system`, `gen_ai.request.model`, `gen_ai.usage.input_tokens`, `gen_ai.usage.output_tokens`) ingest cleanly via existing OTLP pipeline into ClickHouse. |

---

## 10. Prioritized Phase 11+ Roadmap

### Phase 11A — Production Packaging, HA Storage & Security Hardening
- **Phase ID / Name:** `Phase 11A` — Production Packaging, HA Storage & Security Hardening
- **Priority:** `P0 (Release-Blocking for Production)`
- **Objective:** Close both Phase 10B Closure qualifications and ship repeatable Kubernetes production deployment + HA storage.
- **Problem Solved:** Eliminates single-node ClickHouse SPOF/memory pressure, closes OS-level Chromium SSRF egress gap, and protects PostgreSQL with PITR WAL archiving.
- **Dependencies:** Phase 10A, Phase 10B, Phase 10B Closure.
- **Architecture Impact:** Introduces Helm chart (`deploy/helm/pulsetrace/`), `clickhouse-keeper` 3-node ensemble, PostgreSQL WAL archiving, and `apm-server` query-path isolation.
- **Storage / Schema Changes:** Production ClickHouse DDL overlay (`ReplicatedMergeTree` / `ReplicatedSummingMergeTree` `ON CLUSTER`); no breaking Flyway schema changes.
- **API / Contract Changes:** Configurable `internal-auth-rpm` & ClickHouse query timeout headers/error codes (`504 QUERY_TIMEOUT`).
- **UI / UX Scope:** Cluster health & storage replication status indicators in Platform Self-Observability / Settings view.
- **OSS Reuse Strategy:** ClickHouse Keeper, `clickhouse-backup`, CloudNativePG / `pgBackRest`, Kubernetes `NetworkPolicy`, Helm v3.
- **Security & Tenant Isolation:** `NetworkPolicy` blocking `169.254.169.254/32` and RFC1918 CIDRs for `apm-synthetic-runner`; `hostNetwork: false`; External Secrets integration; mTLS/TLS at Envoy.
- **Testing & Verification:** Helm `lint`/`template`, kind/minikube `NetworkPolicy` egress block test (`169.254.169.254` + RFC1918), ClickHouse failover test (kill 1 replica), `k6` sustained load test (`>=25k spans/s` @ 0% `429`).
- **Operational / Deployment Impact:** Enables production Kubernetes deployment with documented RPO/RTO.
- **Exit Criteria:** Both Phase 10B qualifications `CLOSED`; `k6` baseline passes with 0% `429`; ClickHouse replica failover verified with zero data loss.
- **Estimated Effort:** `2–3 weeks`.
- **Risks & Deferrals:** CNI plugin variance across customer clusters (mitigated by documenting Calico/Cilium validation).

### Phase 11B — SLOs, Error Budgets, Deployment Markers & Release Correlation
- **Phase ID / Name:** `Phase 11B` — SLOs, Error Budgets, Deployment Markers & Release Correlation
- **Priority:** `P1 (High Product Value)`
- **Objective:** Add OpenSLO-aligned SLO/Error-Budget tracking and CI/CD deployment markers with automated regression correlation.
- **Problem Solved:** Bridges raw telemetry/alerts to business reliability targets and immediately answers *"what changed before latency/errors spiked?"*
- **Dependencies:** Phase 5 (`otel_metrics_rollup_1m`), Phase 7 (Alerting & RCA), Phase 10B (`TenantContext`, ShedLock).
- **Architecture Impact:** Reuses `apm-server` + ShedLock for SLO burn-rate evaluation and ClickHouse rollup queries; no new infrastructure services required.
- **Storage / Schema Changes:** Flyway `V10__phase11b_slos_and_releases.sql` (`slos`, `slo_burn_alerts`, `deployment_markers` with `tenant_id`); ClickHouse `deployment_events` or `slo_snapshots` if needed for fast time-series overlay.
- **API / Contract Changes:** `/api/v1/slos/**` (CRUD, burn-rate, error-budget remaining), `/api/v1/releases/**` (CI/CD webhook ingestion with API-key/RBAC auth + query).
- **UI / UX Scope:** `/slos` page (error budget gauges, burn-rate charts, OpenSLO export/import), deployment marker vertical annotations on Service Inventory & Trace/Error charts, release regression cards in RCA.
- **OSS Reuse Strategy:** OpenSLO spec (`openslo/openslo`) + Pyrra-style multi-window burn-rate formulas (`5m/1h`, `30m/6h`, `2h/24h`, `6h/72h`).
- **Security & Tenant Isolation:** `TenantContext` on all SLO/release queries; `OPERATOR`/`DEVELOPER` RBAC for creation; `AuditService` events for SLO & release mutations.
- **Testing & Verification:** Backend MockMvc + ShedLock burn-rate tests, CI/CD webhook integration test, Playwright/Vitest UI tests.
- **Operational / Deployment Impact:** Zero new containers; leverages existing Alertmanager notification pipeline.
- **Exit Criteria:** Live SLO burn-rate alert fires via Alertmanager; deployment marker overlays on Service charts and surfaces in RCA.
- **Estimated Effort:** `2–3 weeks`.
- **Risks & Deferrals:** Complex multi-service composite SLOs deferred to Phase 12+.

### Phase 12 — Continuous Profiling & eBPF Zero-Code Instrumentation
- **Phase ID / Name:** `Phase 12` — Continuous Profiling & eBPF Zero-Code Instrumentation
- **Priority:** `P1–P2 (Differentiating Depth)`
- **Objective:** Integrate always-on CPU/memory profiling (Pyroscope) and Linux kernel eBPF zero-code instrumentation (OBI / Beyla).
- **Problem Solved:** Enables code-line hot-spot diagnosis without heavy agent overhead and monitors un-instrumented Linux/polyglot workloads.
- **Dependencies:** Phase 11A (Kubernetes Helm & sizing).
- **Architecture Impact:** Adds optional `pyroscope` StatefulSet and `obi` (`otel-ebpf-instrumentation`) Kubernetes `DaemonSet` feeding existing OTLP Collectors.
- **Storage / Schema Changes:** Pyroscope object/local storage; ClickHouse span-to-profile link attributes (`pyroscope.profile.id` / `span_id` correlation).
- **API / Contract Changes:** `/api/v1/profiling/**` proxy/adapter (`ProfilingQueryAdapter`) + eBPF onboarding snippet generator.
- **UI / UX Scope:** "Profiles" tab in Trace Waterfall & `/jvm` / Service detail views (interactive flame graph).
- **OSS Reuse Strategy:** Grafana Pyroscope (pinned behind adapter due to experimental OTel `Profiles` status) + OpenTelemetry eBPF Instrumentation (OBI / Beyla).
- **Security & Tenant Isolation:** Strict tenant-ID injection at Pyroscope/Collector boundary; scoped Linux capabilities (`BPF`, `PERFMON`, `SYS_RESOURCE`) on `obi` DaemonSet only.
- **Testing & Verification:** Kind/Linux eBPF + Pyroscope integration test correlating HTTP span to CPU flame graph.
- **Operational / Deployment Impact:** Linux kernel `>=5.8` (CO-RE BTF) required for eBPF; optional Helm profile (`--set ebpf.enabled=true`).
- **Exit Criteria:** End-to-end span-to-profile drilldown and zero-code OBI service discovery in Topology.
- **Estimated Effort:** `3–4 weeks`.
- **Risks & Deferrals:** Experimental OTel `Profiles` spec changes (mitigated via `ProfilingQueryAdapter`).

### Phase 13 — Collector Fleet Management (OpAMP) & Extended Enterprise Integrations
- **Phase ID / Name:** `Phase 13` — OpAMP Fleet Management, Extended DBM & Enterprise Directory
- **Priority:** `P2 (Enterprise Scale)`
- **Objective:** Centralize Collector fleet management via OpAMP, add Oracle/SQL Server/MongoDB DBM, and deliver SAML 2.0 / SCIM + Multi-Org UI.
- **Problem Solved:** Eliminates manual Collector YAML restarts at fleet scale and satisfies large-enterprise IdP/database requirements.
- **Dependencies:** Phase 10B (OIDC/RBAC), Phase 11A (Helm).
- **Architecture Impact:** Adds OpAMP WebSocket control endpoint in `apm-control-plane` + `opampsupervisor` wrapping Collectors; extends `DbmTargetService` adapters.
- **Storage / Schema Changes:** Flyway `V11` (`opamp_agents`, `opamp_config_revisions`, `organizations`, `scim_tokens`); ClickHouse `007` DBM extensions.
- **API / Contract Changes:** OpAMP WebSocket/HTTP endpoint (`/api/v1/opamp`), `/api/v1/fleet/**`, `/scim/v2/**`, SAML ACS endpoints.
- **UI / UX Scope:** `/fleet` Collector & Agent Fleet console (config push, diff, health), `/orgs` Multi-Org switcher, Oracle/MSSQL/MongoDB views in `/databases`.
- **OSS Reuse Strategy:** `open-telemetry/opamp-spec` + `opampsupervisor`, Spring Security SAML2 (`spring-security-saml2-service-provider`), Oracle `DBMS_APPLICATION_INFO` / `OCSID` correlation.
- **Security & Tenant Isolation:** Client mTLS or API-key auth for OpAMP; strict `ORG_ADMIN` & cross-org isolation on `/orgs` & SCIM.
- **Testing & Verification:** Live `opampsupervisor` config push/rollback test; SAML2 IdP test; Oracle/MSSQL/MongoDB container integration tests.
- **Operational / Deployment Impact:** Zero-downtime Collector pipeline reloads via OpAMP.
- **Exit Criteria:** Remote Collector config update & rollback verified via UI; SAML2 + SCIM provisioning verified.
- **Estimated Effort:** `4 weeks`.
- **Risks & Deferrals:** Oracle licensing/container availability in CI (use Oracle Free container image).

### Phase 14 — AI / LLM Observability & Intelligent Assistant
- **Phase ID / Name:** `Phase 14` — AI / LLM Observability & Intelligent RCA Summarization
- **Priority:** `P3 (Strategic Differentiation)`
- **Objective:** Monitor LLM/GenAI applications (tokens, cost, TTFT, guardrails, RAG traces) and optionally summarize RCA incidents.
- **Problem Solved:** Gives engineering teams visibility into AI-powered microservices using standard OTel GenAI conventions.
- **Dependencies:** Phase 3–7 (Traces, Rollups, RCA), Phase 11B (SLOs).
- **Architecture Impact:** Extends OTLP ingestion/ClickHouse rollups for `gen_ai.*` attributes; optional BYO-LLM adapter for RCA summarization (disabled by default for air-gapped security).
- **Storage / Schema Changes:** ClickHouse `008_phase14_genai.sql` (`genai_usage_rollup_1m`, model pricing catalog).
- **API / Contract Changes:** `/api/v1/genai/**` (token/cost/latency/prompt-trace APIs).
- **UI / UX Scope:** `/ai-observability` view (model latency, token burn, cost by tenant/service, prompt/completion trace viewer with PII redaction).
- **OSS Reuse Strategy:** OpenTelemetry GenAI Semantic Conventions + OpenLLMetry (`traceloop/openllmetry`).
- **Security & Tenant Isolation:** Strict PII scrubbing on prompt/completion attributes; opt-in external LLM calls.
- **Testing & Verification:** Simulated OTel GenAI OTLP trace suite + PII redaction regression tests.
- **Operational / Deployment Impact:** Minimal; reuses existing ClickHouse/Collector pipeline.
- **Exit Criteria:** Token/cost/TTFT dashboard and trace drilldown verified with OpenLLMetry sample app.
- **Estimated Effort:** `2–3 weeks`.
- **Risks & Deferrals:** Evolving OTel GenAI attribute names (isolated via ClickHouse schema mapping).

---

## 11. Product Direction & Competitive Differentiation

PulseTrace's differentiator is **unified, OTel-native, self-hostable enterprise APM without proprietary lock-in or SaaS egress tax**:
1. **Zero-Lock-In OpenTelemetry Core:** Native Envoy + stock OTel Collector Contrib + OBI/OpAMP means customers never rewrite instrumentation to adopt or leave PulseTrace.
2. **Full-Stack Correlation in One Self-Hosted Stack:** Traces, RED rollups, Topology, Error Grouping, JVM, DBM (PG/MySQL/Redis + SQLCommenter), Infrastructure, Logs, Browser RUM, and Playwright Synthetics share one `traceId` and `tenantId` model—and adding **Phase 11B SLOs + Release Correlation** turns raw telemetry into actionable engineering decisions.
3. **Production-First Maturity:** Executing **Phase 11A** before adding new signals ensures PulseTrace is genuinely deployable, HA-resilient, and network-isolated in enterprise Kubernetes clusters.
