# PulseTrace APM — Phase 9 Planning & Architecture Assessment

**Date:** 2026-12-16  
**Repository:** `/Users/shivam/Desktop/APM_Tool`  
**Branch / Base Commit:** `main` @ `b780b9d` (with uncommitted Phase 5–8, UI Excellence, and Phase 8R working-tree implementation preserved)  
**Assessment Mode:** Planning & Architecture Reassessment ONLY (zero code, schema, test, or infrastructure modifications performed)  
**Disposition:** **READY WITH QUALIFICATIONS** *(see Section 21)*

---

## 1. Executive Summary

Phases 0–8 and Phase 8R have established PulseTrace APM as a working full-stack observability platform spanning Java bytecode instrumentation, Envoy-authenticated two-tier OpenTelemetry Collector ingestion (with `spanmetrics` and trace-ID-affine `tail_sampling`), ClickHouse analytical storage and rollups, dynamic service topology, custom dashboards, threshold/baseline alerting with Prometheus Alertmanager, causal root-cause analysis (RCA), host/container infrastructure metrics, log management, and Browser RUM.

However, a read-only audit of the actual codebase against `docs/roadmap/unified-feature-inventory.md` reveals **significant roadmap-vs-implementation drift**:
1. **Unfinished Phase 0–8 Commitments:**
   - **`/jvm` (`JVM & Pool Diagnostics`)**—one of the four first-class product sections mandated in Phase 0—still renders `UpcomingSectionPage` in `frontend/src/App.tsx`, despite the Java agent and backend already collecting JVM/HikariCP/Tomcat metrics into ClickHouse.
   - **Independent Database Monitoring (DBM)** for PostgreSQL (originally planned Phase 7) and MySQL/MariaDB/Redis (originally planned Phase 8), along with opt-in PostgreSQL SQLCommenter app-to-DB correlation, remains **unimplemented**.
   - **Multi-Language OTel Onboarding** (`.NET`, `Node.js`, `Python`, `Go` — proposed for Phases 6–7) remains **unimplemented** (`ApplicationDtos` only accepts `java` and `browser`).
2. **Operational & Codebase Technical Debt:**
   - `otel-collector-tail-1` and `otel-collector-tail-2` in `infra/docker-compose.yml` still run as `user: "0:0"` without `cap_drop: [ALL]`, `no-new-privileges:true`, or `read_only: true` (unlike `otel-collector`, hardened in Phase 8R).
   - Seven ClickHouse query services in `apm-storage` duplicate `HttpClient` and fixed-thread-pool setup.
   - Frontend production bundle `dist/assets/index-*.js` is `1,430.07 kB` (`464.21 kB` gzip) without `manualChunks` splitting.

Rather than jumping directly into high-privilege kernel eBPF (`CAP_BPF`/`CAP_SYS_PTRACE`) or experimental alpha OTel `Profiles` storage, **Phase 9 should close PulseTrace's highest-value core APM gaps and add isolated Synthetic Monitoring**:
- **M1 — Platform Hardening & First-Class `/jvm` Diagnostics + Polyglot OTel Onboarding**
- **M2 — Independent Database Monitoring (PostgreSQL, MySQL/MariaDB, Redis) & Opt-In PG SQLCommenter Correlation**
- **M3 — Synthetic Monitoring (Scheduled API/HTTP & Playwright Browser Checks) integrated with Phase 7 Alerting**

High-privilege **eBPF Zero-Code Tracing (Grafana Beyla / OTel OBI)**, **Continuous Profiling (Async-Profiler/JFR + Pyroscope/Parca)**, and **Oracle / SQL Server / MongoDB DBM** are explicitly deferred to **Phase 10+ / Phase 9B** with clear technical justifications.

---

## 2. Assessment Scope and Methodology

This assessment was conducted strictly read-only against the live repository and local Docker environment:
- Reviewed `docs/architecture-evolution-policy.md`, `docs/roadmap/unified-feature-inventory.md`, and Phase 0–8R reports (`phase-0-report.md` through `phase-8R-report.md`, `phase-8-hardening-audit-report.md`, `consolidated-audit-report.md`, `ui-redesign-report.md`, `application-only-appcds.md`, and `final-research-report.md`).
- Inspected actual backend source files (`apm-shared`, `apm-storage`, `apm-control-plane`, `apm-telemetry-ingestion`, `apm-server`), Flyway migrations (`V1`–`V4`), ClickHouse migrations (`001`–`004`), `infra/docker-compose.yml`, `infra/otel-collector/*.yaml`, `frontend/src/App.tsx`, and `frontend/package.json`.
- Inspected local Docker Desktop Linux VM kernel (`6.10.14-linuxkit`, `x86_64`) and conducted targeted external research on OpenTelemetry eBPF Instrumentation (OBI)/Grafana Beyla and OpenTelemetry `Profiles` / Pyroscope / Parca.

---

## 3. Current Repository and Git State

- **Workspace:** `/Users/shivam/Desktop/APM_Tool`
- **Branch & HEAD:** `main` @ `b780b9d` (`chore: initialize PulseTrace APM Phase 0 foundation and research blueprint`)
- **Working Tree:** 67 modified/untracked entries containing all Phase 1–8, UI Excellence, and Phase 8R implementations (`agent/`, `backend/`, `frontend/`, `infra/`, `docs/`). All uncommitted work was preserved untouched.
- **Verified Baseline (from Phase 8R completion):**
  - Backend: `mvn test package` (`apm-server`: `33/33` tests passing, `BUILD SUCCESS`).
  - Frontend: `npx vitest run` (`7/7` files, `22/22` tests passing) + `tsc -b && vite build` passing.

---

## 4. Completed Phase 0–8R Capability Reconciliation

| Capability | Inventory Status | Verified Actual State | Discrepancy / Note |
|---|---|---|---|
| **Application, API Key, Agent Registry, ETag Config** | Implemented (Ph 1) | **Verified Implemented** (`V1`/`V2`, `ApplicationController`, `ApiKeyController`, `AgentController`) | None |
| **Java Agent (`balanced`/`minimal`/`full`, BT, JDBC, JVM, Tomcat)** | Partial / Qualified (Ph 2) | **Verified Implemented** (`agent/pulsetrace-javaagent`, `pulsetrace-otel-extension`) | `+2.54s` Docker startup vs `+1.5s` target; `+4.47%` CPU at 100% sampling |
| **Envoy `ext_authz` + OTel Collector + ClickHouse** | Implemented (Ph 3) | **Verified Implemented** (`infra/envoy/envoy.yaml`, `otel-collector.yaml`, `001_init_telemetry.sql`) | None |
| **Service Inventory + Day-Before + `uPlot` Charts** | Implemented (Ph 3–4) | **Verified Implemented** (`ServicesPage.tsx`, `TelemetryQueryController`) | None |
| **Trace Investigation (Flame Graph + Waterfall)** | Implemented (Ph 3) | **Verified Implemented** (`TracesPage.tsx`, `001_init_telemetry.sql`) | None |
| **Error Grouping & Culprit Investigation** | Implemented (Ph 4) | **Verified Implemented** (`ErrorGroupingHelper`, `ErrorsPage.tsx`) | None |
| **Two-Tier Tail Sampling & `1m/10m/1h` Rollups** | Implemented (Ph 5) | **Verified Implemented** (`otel-collector-tail.yaml`, `002_phase5_rollups.sql`) | Tail collectors still run as `user: "0:0"` in `docker-compose.yml` |
| **Dynamic Service Topology Map (`Cytoscape.js`)** | Implemented (Ph 6) | **Verified Implemented** (`003_phase6_topology.sql`, `TopologyPage.tsx`) | None |
| **Custom Dashboards & Allowlisted Query Builder** | Implemented (Ph 6) | **Verified Implemented** (`V3__phase6_dashboards.sql`, `DashboardsPage.tsx`, `QueryBuilderPanel.tsx`) | None |
| **Threshold/Baseline Alerting + Alertmanager + Causal RCA** | Implemented (Ph 7) | **Verified Implemented** (`V4__phase7_alerting_and_rca.sql`, `AlertsPage.tsx`, `RcaPage.tsx`, `apm-alertmanager`) | None |
| **Host/Container Infra, Log Explorer, Browser RUM** | Implemented (Ph 8 + 8R) | **Verified Implemented** (`004_phase8_infra_logs_rum.sql`, `InfrastructurePage`, `LogsPage`, `RumPage`, `docker-socket-proxy`) | None |
| **JVM & Pool Diagnostics UI (`/jvm`)** | Listed **Implemented** (Ph 2) | **Partial / Qualified** — Agent & ClickHouse metrics exist, **UI route `/jvm` still renders `UpcomingSectionPage`** | **Inventory drift** (`App.tsx:114-123`) |
| **Multi-Language OTel Onboarding** | Proposed Addition (Ph 6–7) | **Not Implemented** (`ApplicationDtos` only accepts `java`, `browser`) | **Deferred / Overdue** |
| **PostgreSQL, Oracle, MySQL/MariaDB, Redis DBM** | Planned (Ph 7–8) | **Not Implemented** | **Deferred / Overdue** |

---

## 5. Current Architecture Assessment

### A. Backend Architecture
- **Modules:** `apm-shared` (exceptions/DTOs), `apm-storage` (ClickHouse HTTP/JSONEachRow query & insert services), `apm-control-plane` (Spring Security, JPA/Flyway, REST controllers, Alerting/RCA scheduler), `apm-telemetry-ingestion` (contains only `IngestionIsolationConfig` with `telemetryIngestionExecutor`), `apm-server` (Spring Boot `4.2.0` executable packaging).
- **Thread-Pool & Failure Isolation:** Control-plane Tomcat pool (`max: 64`, `min-spare: 8`) is configured separately from `telemetryIngestionExecutor` (`core: 4`, `max: 16`, `queue: 1024`). Alert evaluation runs on Spring `@Scheduled(fixedDelay = 15000)`.
- **Tenant Model:** Single-tenant `AuditService.DEFAULT_TENANT_ID` (`00000000-0000-0000-0000-000000000001`) enforced consistently across control-plane reads and RUM ingest (`403 TENANT_MISMATCH` on non-default tenant).
- **Observation:** `apm-storage` has 7 separate ClickHouse services each creating their own `HttpClient` + 4-thread daemon pool (~28 daemon threads). Consolidating onto a shared `ClickHouseHttpClient` bean is low-risk and reduces resource footprint.

### B. Telemetry Pipeline
- **Flow:** `App + OTel Java Agent` → `Envoy (:4317/:4318, ext_authz -> Control Plane /api/v1/internal/auth/otlp)` → `otel-collector (Tier-1: resource/pulsetrace_identity, memory_limiter 384MiB, spanmetrics DELTA 15s, loadbalancing by traceID)` → `otel-collector-tail-{1,2} (Tier-2: tail_sampling 100% error / 100% >=500ms / 25% baseline)` → `ClickHouse (apm_telemetry, bbolt file_storage 512MiB queue)`.
- **Infra & Logs Flow:** `hostmetrics` (`15s`) + `docker_stats` (via `docker-socket-proxy:2375`) + `filelog` (`storage: file_storage`, Java `multiline`, dual ISO-8601 `time_parser`) → `ClickHouse`.
- **RUM Flow:** `pulseTraceRum.ts` (`web-vitals` + `fetch` `traceparent`) → `POST /api/v1/rum/ingest` (Spring Security `X-APM-API-Key` + `UnauthenticatedIpRateLimitFilter` + `Bucket4jRateLimitFilter`) → `ClickHouseRumService` (`JSONEachRow`).

### C. Infrastructure and Operational Architecture
- **Docker Compose (`infra/docker-compose.yml`):** 8 services (`postgres`, `clickhouse`, `otel-collector-tail-1`, `otel-collector-tail-2`, `docker-socket-proxy`, `otel-collector`, `envoy`, `alertmanager`).
- **Gaps:**
  1. `otel-collector-tail-1` and `otel-collector-tail-2` still use `user: "0:0"` and lack `cap_drop: [ALL]`, `no-new-privileges:true`, `read_only: true`.
  2. `postgres`, `clickhouse`, and `envoy` lack explicit `mem_limit` caps.
  3. No dedicated `docker-compose` self-observability dashboard for Collector queue depth / drop rates.

### D. Frontend Architecture
- **Stack:** React 18, TypeScript, Vite 5, Ant Design 5.22, TanStack Query 5, `uPlot`, `cytoscape`, `react-grid-layout`, `motion`, `web-vitals`.
- **Code Splitting & Bundle:** Feature pages (`TopologyPage`, `TracesPage`, `ErrorsPage`, `DashboardsPage`, `AlertsPage`, `RcaPage`, `InfrastructurePage`, `LogsPage`, `RumPage`) use `React.lazy`, but the main `index-*.js` chunk is `1,430.07 kB` (`464.21 kB` gzip) because `antd` and `motion` have no `manualChunks` split in `vite.config.ts`.
- **Placeholder Gap:** `/jvm` still points to `UpcomingSectionPage`.

---

## 6. Security and Operational Baseline (Phase 8R Constraints)

All Phase 9 designs **must preserve** the 13 Phase 8R invariants:
1. Pre-auth rate limiting stays bounded & IP-based (`UnauthenticatedIpRateLimitFilter`).
2. Post-auth API-key rate limiting stays keyed by `principal.keyId()` (`Bucket4jRateLimitFilter`).
3. `X-Forwarded-For` trusted only from `apm.ratelimit.trusted-proxies`.
4. Collector never mounts `/var/run/docker.sock` directly; Docker API access remains behind `docker-socket-proxy`.
5. `otel-collector` non-root (`10001:10001`), `read_only: true`, `cap_drop: [ALL]`, `no-new-privileges:true` preserved (and extended to tail collectors in Phase 9).
6. Single-tenant `AuditService.DEFAULT_TENANT_ID` consistency preserved until Phase 10 multi-tenancy.
7. RUM `appName` bound server-side to `ApplicationEntity.getServiceName()`; archived/missing apps rejected (`403`).
8. `filelog` `storage: file_storage`, Java multiline parsing, and dual ISO-8601 timestamps preserved.
9. RUM batch caps (`<= 50` events, `<= 256 KiB`), vital upper bounds, PII scrubbing, and non-wildcard CORS preserved.
10. Infrastructure counters use reset-safe non-negative deltas; unavailable metrics (e.g. `processCount`) return `null` (`Unavailable` in UI).
11. RUM retention (`14d` raw / `30d` 1m rollup) and sample-count confidence tags (`< 30` low sample) preserved.
12. **Phase 9 New Security Requirement (Synthetics & DBM):** Synthetic URL targets must enforce the existing SSRF guard (or explicit configurable private-network allowlist for local Docker testing) and database monitoring credentials must be encrypted at rest with AES-256-GCM (reusing `NotificationSecretCrypto`) and never returned unmasked in API responses.

---

## 7. Technical Debt and Outstanding Limitations

| ID | Area | Description | Recommended Action |
|---|---|---|---|
| **TD-01** | Frontend | `/jvm` route still renders `UpcomingSectionPage` despite Phase 2 backend/agent JVM metrics | Implement `JvmDiagnosticsPage` in Phase 9 M1 |
| **TD-02** | Infra Security | `otel-collector-tail-1` & `otel-collector-tail-2` run as `user: "0:0"` without `cap_drop: [ALL]` | Harden both tail collectors to `10001:10001` + `read_only` in Phase 9 M1 |
| **TD-03** | Backend | 7 ClickHouse services instantiate separate `HttpClient` + thread pools | Optional cleanup in `apm-storage` (shared `ClickHouseHttpClient`) |
| **TD-04** | Frontend Perf | `index-*.js` chunk is `1,430.07 kB` (>500 kB Vite warning) | Add `manualChunks` in `vite.config.ts` (`vendor-antd`, `vendor-charts`) |
| **TD-05** | Agent Startup | Java agent adds `+2.54s` Docker startup vs `+1.5s` target in `balanced` profile | Keep documented; agent-inclusive AppCDS remains deferred per Phase 0–3 ADR |

---

## 8. Remaining Feature Inventory Assessment

| Candidate | Inventory Phase | Evaluation & Disposition for Phase 9 |
|---|---|---|
| **JVM & Pool Diagnostics UI (`/jvm`)** | Ph 2 (Incomplete UI) | **IN SCOPE (Phase 9 M1)** — Completes the 4th first-class UI pillar using existing ClickHouse JVM/HikariCP/Tomcat metrics. |
| **Multi-Language OTel Onboarding (Node.js, Python, Go, .NET)** | Ph 6–7 (Proposed) | **IN SCOPE (Phase 9 M1)** — Low-effort, high-value onboarding UI + `ApplicationDtos` language support + OTLP verification. |
| **PostgreSQL Independent DBM + Opt-In PG SQLCommenter** | Ph 7 (Overdue) | **IN SCOPE (Phase 9 M2)** — Uses stock OTel Collector `postgresql` + `sqlquery` receivers (`pg_stat_activity`, `pg_stat_statements`, `pg_locks`) + ClickHouse storage. |
| **MySQL / MariaDB & Redis Independent DBM** | Ph 8 (Overdue) | **IN SCOPE (Phase 9 M2)** — Uses stock OTel Collector `mysql` & `redis` receivers (`performance_schema`, `INFO`, `SLOWLOG`). |
| **Synthetic Monitoring (HTTP/API & Playwright)** | Ph 9 (Planned) | **IN SCOPE (Phase 9 M3)** — High customer value; isolated `apm-synthetic-runner` container + PostgreSQL schedule definitions + ClickHouse `synthetic_runs` + Phase 7 alerting integration. |
| **eBPF Zero-Code Tracing (Grafana Beyla / OTel OBI)** | Ph 9 (Planned) | **DEFER (Phase 9B / Linux Prod)** — Requires `CAP_BPF`, `CAP_PERFMON`, `CAP_SYS_PTRACE`, `CAP_NET_RAW`, `hostPID: true`, and Linux kernel >= 5.17 for context propagation; Docker Desktop macOS (`6.10.14-linuxkit`) only sees Linux VM processes and conflicts with Phase 8R container hardening. |
| **Continuous Profiling (Async-Profiler / JFR + Pyroscope / Parca)** | Ph 9 (Planned) | **DEFER (Phase 10)** — OTel `Profiles` signal is still alpha; requires dedicated Pyroscope/Parca storage engine or complex dictionary-encoded ClickHouse schema + FlameGraph diff UI. |
| **Oracle, SQL Server & MongoDB DBM** | Ph 8 / Ph 9 | **DEFER (Phase 9B / 10)** — Oracle requires Diagnostics Pack license gating and `DBMS_APPLICATION_INFO` driver validation; SQL Server/MongoDB follow once PG/MySQL/Redis DBM framework is established. |
| **SSO (OIDC/SAML), OpenFGA RBAC, Multi-Tenancy, Kafka, OpAMP, AI/LLM** | Ph 10+ / Future | **DEFER (Phase 10+)** — Unchanged from `unified-feature-inventory.md`. |

---

## 9. Competitive Architecture Findings

1. **Database Monitoring (Datadog DBM / SigNoz / OTel Contrib):** Leading platforms separate **agent-side query tracing** (SQL spans) from **out-of-band database telemetry** (`pg_stat_statements`, `pg_stat_activity`, `pg_locks`, `performance_schema`, Redis `INFO`/`SLOWLOG`) collected by a least-privilege monitor (`pg_monitor`). Stock `otel/opentelemetry-collector-contrib:0.167.0` already ships `postgresql`, `mysql`, `redis`, and `sqlquery` receivers—enabling **Direct Reuse / Integrate** without building a custom scraper.
2. **Synthetic Monitoring (Datadog Synthetics / Dynatrace / New Relic):** Executed by **isolated worker processes** (lightweight HTTP prober + headless Chromium/Playwright for multi-step browser journeys) decoupled from the Control Plane so browser memory spikes never affect API availability. Results emit structured metrics/pass-fail events into telemetry storage and feed directly into alerting.
3. **eBPF & Continuous Profiling (Grafana Beyla / OTel OBI / Pyroscope / Parca):** Both rely on Linux kernel eBPF (`>= 5.8` for metrics, `>= 5.17` for HTTP header propagation) and elevated host capabilities (`CAP_BPF`, `CAP_PERFMON`, `CAP_SYS_PTRACE`). Deferring these preserves PulseTrace's non-root Docker security posture while DBM and Synthetics deliver immediate full-stack value.

---

## 10. Architecture Evolution Recommendations

Following `docs/architecture-evolution-policy.md`:
1. **Keep Control Plane + `apm-storage` on Spring Boot 4.2.0 / Java 21:** No throughput trigger (`< 50k spans/s`) justifies Kafka or splitting `apm-control-plane` from `apm-storage` yet.
2. **Introduce an Isolated Synthetic Runner Service (`apm-synthetic-runner`):**
   - **Justification:** Headless Chromium (Playwright) has high burst memory (`256–512 MiB` per browser context) and native OS library dependencies (`libnss3`, fonts). Running Playwright inside the Java Spring Boot `apm-server` JVM would risk OOMing the control plane.
   - **Runtime:** Lightweight Node.js/TypeScript worker container (`mcr.microsoft.com/playwright`) polling due synthetic monitors (or receiving jobs) and writing execution results + optional W3C `traceparent` synthetic traces via existing Envoy OTLP (`:4318`) or internal signed/authenticated ingestion.
3. **Reuse OTel Collector Contrib for DBM:** Configure `postgresql`, `mysql`, `redis`, and `sqlquery` pipelines in a dedicated `otel-collector-dbm` service (or opt-in profile in `otel-collector`) exporting directly to ClickHouse `apm_telemetry`, keeping DBM scrape failures isolated from OTLP trace ingestion.
4. **Harden Tail Collectors (`otel-collector-tail-1`, `otel-collector-tail-2`):** Align with `otel-collector` (`user: "10001:10001"`, `read_only: true`, `cap_drop: [ALL]`, `no-new-privileges:true`).

---

## 11. Recommended Phase 9 Objective

**Objective:** Close PulseTrace's core APM gaps and deliver proactive end-to-end monitoring by implementing **(1) First-Class JVM & Pool Diagnostics UI + Polyglot OTel Onboarding + Tail Collector Hardening**, **(2) Independent Database Monitoring (PostgreSQL, MySQL/MariaDB, Redis) with opt-in PostgreSQL SQLCommenter correlation**, and **(3) Isolated Synthetic Monitoring (HTTP/API & Playwright Browser Checks) integrated with Phase 7 Alerting**.

---

## 12. Phase 9 In-Scope Features

1. **P9-M1 — Platform Hardening, JVM & Pool Diagnostics UI (`/jvm`) & Multi-Language OTel Onboarding:**
   - Replace `UpcomingSectionPage` at `/jvm` with `JvmDiagnosticsPage.tsx` (Heap/Non-Heap, GC pauses/counts, Threads, Process CPU, HikariCP active/idle/pending/timeout, Tomcat busy/current/max threads, service/environment/time-range selectors, `uPlot` charts).
   - Add `ClickHouseJvmQueryService` + `JvmController` (`/api/v1/jvm/**`) querying existing `otel_metrics_gauge` and `otel_metrics_sum`.
   - Extend `ApplicationDtos` `language` allowlist (`java`, `browser`, `nodejs`, `python`, `go`, `dotnet`) and add copy-paste OTel SDK/agent onboarding snippets on `ApplicationDetailPage.tsx`.
   - Harden `otel-collector-tail-1`/`2` (`10001:10001`, `read_only: true`, `cap_drop: [ALL]`) and add Vite `manualChunks` bundle splitting.
2. **P9-M2 — Independent Database Monitoring (PostgreSQL, MySQL/MariaDB, Redis) & PG SQLCommenter:**
   - Control-plane DBM target registry (`db_targets` in PostgreSQL `V5__phase9_dbm_and_synthetics.sql`, AES-256-GCM encrypted credentials, `targetMasked` in DTOs).
   - OTel Collector DBM pipelines (`postgresql`, `mysql`, `redis`, `sqlquery` receivers) writing to ClickHouse (`otel_dbm_metrics_1m`, `otel_dbm_queries`, `otel_dbm_sessions`).
   - Opt-in PostgreSQL SQLCommenter configuration in `pulsetrace-javaagent` (`sqlcommenter.enabled=false` by default) + `queryid` statistical fallback correlation.
   - `DatabasesPage.tsx` (`/databases`) with instance health KPIs, Top Normalized SQL (`calls`, `total_time`, `mean_time`, `rows`), active/blocked sessions & lock chains, Redis `INFO`/`SLOWLOG`, and trace drilldown.
3. **P9-M3 — Synthetic Monitoring (HTTP/API & Playwright Browser Checks):**
   - PostgreSQL `synthetic_monitors` and `synthetic_results` metadata (`V5` migration), plus ClickHouse `synthetic_runs` table (`MergeTree`, 30-day TTL).
   - Isolated `apm-synthetic-runner` (Node.js + Playwright + `fetch` HTTP prober) executing scheduled `HTTP` (status/JSONPath/latency assertions) and `BROWSER` (Playwright navigation, step assertions, Web Vitals/console errors) checks with W3C `traceparent` injection and SSRF protection.
   - `SyntheticsPage.tsx` (`/synthetics`) for monitor CRUD, Run Now, uptime %, P95 response time, step failure diagnostics, and integration with `ClickHouseAlertQueryService` (`SYNTHETIC_FAILURE_RATE`, `SYNTHETIC_P95_LATENCY_MS`).

---

## 13. Explicitly Deferred Features

- **eBPF Zero-Code App & Network Tracing (Grafana Beyla / OTel OBI):** Deferred to Phase 9B/Linux deployment due to kernel/capability requirements (`CAP_BPF`/`CAP_SYS_PTRACE`) incompatible with Phase 8R least-privilege Docker hardening and macOS `linuxkit` limitations.
- **Continuous Profiling (Async-Profiler / JFR + Pyroscope / Parca):** Deferred to Phase 10 until OTel `Profiles` stabilizes or a dedicated Pyroscope/Parca backend is justified.
- **Oracle, SQL Server & MongoDB DBM:** Deferred to follow-up DBM expansion after PG/MySQL/Redis DBM proves the pipeline.
- **SSO (OIDC/SAML), OpenFGA RBAC, Multi-Tenancy, Kafka, OpAMP, AI/LLM:** Remain Phase 10+ / Future.

---

## 14. Proposed Milestones and Implementation Sequence

| Milestone | Objective | Key Deliverables | Exit Criteria |
|---|---|---|---|
| **P9-M1** | Hardening, `/jvm` UI & Polyglot Onboarding | `JvmDiagnosticsPage.tsx`, `JvmController`, `ApplicationDtos` language expansion, hardened `otel-collector-tail-{1,2}`, `vite.config.ts` `manualChunks` | Zero `UpcomingSectionPage` routes; `/jvm` renders live Java agent metrics; tail collectors run non-root; bundle chunk < 500 kB |
| **P9-M2** | Independent DBM (PG, MySQL, Redis) & PG SQLCommenter | `V5` migration (`db_targets`), `005_phase9_dbm_synthetics.sql`, Collector DBM config, `DbmController` + `ClickHouseDbmService`, `DatabasesPage.tsx`, opt-in PG SQLCommenter | Live PG/Redis/MySQL metrics & top queries in `/databases`; credentials encrypted/masked; opt-in SQLCommenter tested |
| **P9-M3** | Synthetic Monitoring & Alert Integration | `V5` (`synthetic_monitors`), `005` (`synthetic_runs`), `apm-synthetic-runner` container, `SyntheticsController`, `SyntheticsPage.tsx`, 2 new Phase 7 alert signals | Scheduled HTTP + Playwright checks execute, store results in ClickHouse, correlate via `traceparent`, and fire Phase 7 alerts on failure |

---

## 15. Storage and Infrastructure Changes

- **PostgreSQL (`V5__phase9_dbm_and_synthetics.sql`):** `db_targets` (encrypted connection secrets, engine `POSTGRESQL`/`MYSQL`/`REDIS`, `target_masked`), `synthetic_monitors` (`HTTP`/`BROWSER`, schedule interval, assertions JSONB, `enabled`).
- **ClickHouse (`005_phase9_dbm_synthetics.sql`):** `otel_dbm_samples` / `otel_dbm_1m` (`AggregatingMergeTree`, 30d TTL, `tenant_id`-leading), `synthetic_runs` (`MergeTree`, 30d TTL, `(tenant_id, monitor_id, timestamp)`).
- **Docker Compose:** Harden `otel-collector-tail-{1,2}` (`10001:10001`); add `mem_limit` to `postgres`, `clickhouse`, `envoy`; add isolated `synthetic-runner` service (`mem_limit: 512m`, non-root Playwright image) and optional `otel-collector-dbm` (`mem_limit: 256m`).

---

## 16. Security and Reliability Considerations

- **Least Privilege:** No weakening of `otel-collector` or `docker-socket-proxy`; tail collectors upgraded to match `10001:10001` + `cap_drop: [ALL]`.
- **Credential Protection:** DBM passwords/DSNs encrypted via `NotificationSecretCrypto` (AES-256-GCM) and never returned in API responses.
- **SSRF & RCE Guardrails:** Synthetic HTTP/Playwright URLs validated against metadata IPs (`169.254.169.254`) and private ranges by default (with explicit dev-only allowlist flag for local `host.docker.internal` testing). Playwright runs in an isolated non-root container with `--disable-dev-shm-usage` and strict per-run timeout (`<= 30s`).
- **Phase 8R Invariants:** All 13 Phase 8R constraints remain untouched.

---

## 17. Testing and Acceptance Criteria

- **Unit & Integration Tests (Backend):** JUnit 5 + Spring Boot `@SpringBootTest` (`pgtest` + live ClickHouse) covering `JvmController`, `DbmController` (secret encryption/masking, `pg_stat_statements`/lock queries), `SyntheticsController` (SSRF rejection, CRUD, run history), and Phase 7 alert evaluation on synthetic failures.
- **Agent Tests:** Verify `sqlcommenter.enabled=false` default vs `true` opt-in on PostgreSQL JDBC spans.
- **Collector & E2E Tests:** Live Docker test scraping `apm-postgres` (`pg_stat_activity`/`pg_stat_statements`) + ephemeral MySQL/Redis containers, plus live `apm-synthetic-runner` HTTP + Playwright check against `http://localhost:5173`.
- **Frontend Tests:** Vitest + React Testing Library for `JvmDiagnosticsPage`, `DatabasesPage`, `SyntheticsPage`, and polyglot onboarding tabs; `npm run build` verifying reduced main chunk size.
- **Security Regression:** Re-run `Phase8RHardeningRegressionTest` + `M3SecurityAndApiKeyTest` + Playwright SSRF/timeout tests.

---

## 18. Risks and Mitigations

| Risk | Impact | Mitigation |
|---|---|---|
| Playwright container memory spikes under concurrent browser checks | OOM kill on `synthetic-runner` | Isolate in dedicated `512m` container; cap concurrency to `2` contexts; enforce `30s` run timeout |
| `pg_stat_statements` extension not preloaded on target PostgreSQL | Empty Top SQL panel | Auto-detect `pg_stat_statements` availability and show clear `Unavailable` / setup guidance (never fabricate zeros) |
| DBM credentials exposure in logs or API responses | Security breach | Reuse AES-256-GCM `NotificationSecretCrypto`; return `targetMasked` only |
| Tail-collector `10001:10001` volume permission mismatch on existing Docker volumes | Startup failure | Document/chown `apm_otel_tail{1,2}_queue_data` volumes cleanly during deployment |

---

## 19. Resource and Performance Considerations

- Local Mac + Docker resources needed: existing 8 containers + `synthetic-runner` (~`250–512 MiB` RAM idle/active) + `otel-collector-dbm` (~`128 MiB` RAM) + temporary MySQL/Redis containers during M2 integration tests.
- Performance baselines to measure during Phase 9: Playwright cold check duration (`ms`), DBM collector CPU/RAM under 15s scrape intervals, and Vite `index-*.js` chunk reduction (`< 500 kB`).

---

## 20. Dependencies and Open Questions

1. **Open Question:** Should `otel-collector-dbm` monitor dynamically registered `db_targets` via generated config / restart or via a lightweight scheduled reload, or should Phase 9 M2 support both static Docker Compose targets (`apm-postgres`) and API-registered targets? *(Recommended: support API-registered `db_targets` polled by a lightweight DBM scrape or Collector file-based target discovery without introducing OpAMP yet.)*
2. **Inventory Reconciliation Note:** `docs/roadmap/unified-feature-inventory.md` should be updated upon Phase 9 authorization to reclassify `JVM & Pool Diagnostics` UI (`/jvm`) as **Partial / Qualified** until P9-M1 completes, and align Phases 9 and 10 assignments. *(Not modified during this planning-only task.)*

---

## 21. Final Recommendation

**Disposition: READY WITH QUALIFICATIONS**

PulseTrace APM's core backend, security posture (post-Phase 8R), two-tier sampling pipeline, ClickHouse rollups, alerting/RCA, infra/logs, and RUM foundations are solid and verified (`33/33` backend tests, `22/22` frontend tests). It is **ready for Phase 9 implementation** with two explicit scope qualifications:
1. Prioritize **P9-M1 (`/jvm` UI + Polyglot Onboarding + Tail Collector Hardening)**, **P9-M2 (PostgreSQL/MySQL/Redis DBM + Opt-In PG SQLCommenter)**, and **P9-M3 (Isolated Synthetic Monitoring)** to close overdue core APM gaps before introducing kernel-level eBPF or alpha profiling signals.
2. Explicitly defer **eBPF/Beyla**, **Continuous Profiling**, and **Oracle/SQL Server/MongoDB DBM** to Phase 9B/10+.

---

## 22. Evidence and References

- **Policy & Inventory:** `docs/architecture-evolution-policy.md`, `docs/roadmap/unified-feature-inventory.md`
- **Phase Reports & Audits:** `docs/roadmap/phase-0/phase-0-report.md` through `docs/roadmap/phase-8R/phase-8R-report.md`, `docs/roadmap/phase-8-hardening-audit/phase-8-hardening-audit-report.md`, `docs/roadmap/consolidated-audit/consolidated-audit-report.md`
- **Codebase & Config Inspected:** `backend/apm-server/src/main/resources/application.yml`, `backend/apm-telemetry-ingestion/src/main/java/com/apm/platform/ingestion/IngestionIsolationConfig.java`, `infra/docker-compose.yml`, `infra/otel-collector/otel-collector.yaml`, `infra/otel-collector/otel-collector-tail.yaml`, `infra/clickhouse/migrations/001`–`004`, `backend/apm-control-plane/src/main/resources/db/migration/V1`–`V4`, `frontend/src/App.tsx`, `frontend/package.json`
- **Runtime Inspection:** `docker run --rm alpine:3.20 uname -a` (`6.10.14-linuxkit x86_64`), `git status -s` (`67` entries on `main` @ `b780b9d`)
- **External References:** OpenTelemetry eBPF Instrumentation (OBI) / Grafana Beyla kernel & capability requirements (Linux `>= 5.8` metrics, `>= 5.17` HTTP header context propagation, `CAP_BPF`/`CAP_PERFMON`/`CAP_SYS_PTRACE`); OpenTelemetry `Profiles` signal (alpha) & Pyroscope/Parca OTLP workflows.
