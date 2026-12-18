# PulseTrace APM — Phase 8 Security & Operational Hardening Audit Report

**Repository:** `/Users/shivam/Desktop/APM_Tool`  
**Branch:** `main`  
**Verified HEAD:** `b780b9d` (with uncommitted Phase 5–8 and UI Excellence working-tree changes preserved)  
**Audit Date:** 2026-12-16  
**Execution Mode:** Strictly Read-Only Audit (zero code, config, schema, or container mutations)  
**Final Disposition:** **NOT READY** (2 Critical, 3 High, 2 Medium, 1 Low, 1 Informational findings; mandatory remediations listed in Section 13)

---

## 1. Executive Summary

This audit evaluates the security, tenant isolation, data accuracy, and operational resilience of **Phase 8** (Host & Container Infrastructure Monitoring, Log Management & Trace Correlation, and Browser Real User Monitoring) before beginning Phase 9.

Phase 8 delivers a cohesive ClickHouse-backed observability pipeline with strong foundations in **parameterized ClickHouse HTTP queries**, **Envoy `ext_authz` OTLP header stripping/injection**, **mergeable `quantileState(0.75)` Core Web Vitals rollups**, and **client/server W3C trace correlation**. However, read-only inspection of the live codebase and running containers identified **two Critical** and **three High** findings that should be resolved before Phase 9 or any non-local deployment:

1. **[F-01 / CRITICAL]** `Bucket4jRateLimitFilter` executes **before** `ApiKeyAuthenticationFilter` and stores an **unbounded** `ConcurrentHashMap<String, Bucket>` keyed by the first 11 characters of `X-APM-API-Key`, enabling unauthenticated heap exhaustion (OOM DoS) and pre-auth rate-limit collision against legitimate keys.
2. **[F-02 / CRITICAL]** `apm-otel-collector` runs as `root` (`0:0`) with no dropped Linux capabilities and mounts `/var/run/docker.sock:/var/run/docker.sock:ro`. On a Unix domain socket, `:ro` does **not** prevent `connect()` or state-changing Docker Engine API calls (`POST /containers/create`, `exec`), granting effective host/VM root control if the Collector is compromised.
3. **[F-03 / HIGH]** `resource/infra_defaults` (`pulsetrace.tenant.id = 00000000-0000-0000-0000-000000000001`) and hardcoded `AuditService.DEFAULT_TENANT_ID` in `InfraController`, `LogController`, and `RumController` create a single-tenant read boundary while `RumController.ingest` writes under `principal.tenantId()`.
4. **[F-04 / HIGH]** `ClickHouseRumService.ingestEvents` trusts client-supplied `batch.appName()` instead of resolving the authoritative application name from `principal.applicationId()`.
5. **[F-05 / HIGH]** `filelog` receiver in `otel-collector.yaml` uses `start_at: beginning` **without** `storage: file_storage`, causing duplicate log ingestion on every Collector restart, and lacks multiline Java stack-trace parsing.

---

## 2. Repository and Working-Tree State

Verified via read-only `git` commands in `/Users/shivam/Desktop/APM_Tool`:
- **Branch / HEAD:** `main` @ `b780b9d`
- **Tracked Modifications:** 14 files modified (`+675/-95` lines across `README.md`, `backend/**/pom.xml`, `ApmServerApplication.java`, `application.yml`, `Phase0FoundationTest.java`, `contracts/openapi/control-plane-v1.yaml`, `docs/roadmap/phase-0/phase-0-report.md`, `docs/roadmap/unified-feature-inventory.md`, `infra/.env.example`, `infra/docker-compose.yml`, `research/apm-platform-research/final-research-report.md`).
- **Untracked Phase 5–8 & UI Files:** Preserved completely intact (`infra/clickhouse/migrations/004_phase8_infra_logs_rum.sql`, `infra/otel-collector/otel-collector.yaml`, `backend/apm-storage/**/Phase8*`, `backend/apm-control-plane/**/InfraController.java`, `LogController.java`, `RumController.java`, `frontend/src/rum/pulseTraceRum.ts`, `InfrastructurePage.tsx`, `LogsPage.tsx`, `RumPage.tsx`, `docs/roadmap/phase-8/phase-8-report.md`).

---

## 3. Scope and Methodology

Every claim in this report is categorized by evidence basis:
- **Verified through source inspection:** Direct reading of `otel-collector.yaml`, `docker-compose.yml`, `envoy.yaml`, `004_phase8_infra_logs_rum.sql`, `SecurityConfig.java`, `Bucket4jRateLimitFilter.java`, `ApiKeyAuthenticationFilter.java`, `InfraController.java`, `LogController.java`, `RumController.java`, `ClickHouseInfraQueryService.java`, `ClickHouseLogQueryService.java`, `ClickHouseRumService.java`, `ClickHouseAlertQueryService.java`, `pulseTraceRum.ts`, `RumPage.tsx`, and `InfrastructurePage.tsx`.
- **Verified through read-only runtime inspection:** `docker inspect apm-otel-collector` and read-only `clickhouse-client` queries against `apm_telemetry`.
- **Supported by existing test evidence:** Prior Phase 8 backend (`29/29`) and frontend (`22/22`) test runs recorded in `phase-8-report.md`.
- **Inferred / Not experimentally verified:** Exploitation scenarios (e.g., OOM DoS on `Bucket4jRateLimitFilter`, Docker socket `POST` calls) were not executed to preserve the strictly non-destructive, read-only audit boundary.

---

## 4. Audit A — Tenant Identity and Isolation Findings

### 4.1 Collector Tenant Defaults (`otel-collector.yaml` & `envoy.yaml`)
- **Verified (Source):** `envoy.yaml` (lines 40–66, 101–127) strips incoming `x-pulsetrace-tenant-id`, `x-pulsetrace-application-id`, and `x-pulsetrace-environment-id` via Lua on both `4317` (gRPC) and `4318` (HTTP) and enforces `ext_authz` (`failure_mode_allow: false`) against `/api/v1/internal/auth/otlp`. `resource/pulsetrace_identity` uses `action: upsert` from `metadata.x-pulsetrace-*`, so OTLP traces, metrics, and logs arriving via Envoy cannot spoof tenant identity.
- **Finding F-03 (HIGH) — Collector Infrastructure/Filelog Default Tenant & Single-Tenant Read Hardcoding:**
  - `otel-collector.yaml` lines 92–99 (`resource/infra_defaults`) uses `action: insert` to set `pulsetrace.tenant.id = "00000000-0000-0000-0000-000000000001"` on `metrics/infra` (`hostmetrics`, `docker_stats`) and `logs/filelog` (`filelog`).
  - `004_phase8_infra_logs_rum.sql` lines 24, 39, 74, 92, 125 also fall back to `'00000000-0000-0000-0000-000000000001'` whenever `ResourceAttributes['pulsetrace.tenant.id']` is empty.
  - Meanwhile, `InfraController.java` (lines 26–58), `LogController.java` (lines 37–69), and `RumController.java` (lines 44–64) hardcode `AuditService.DEFAULT_TENANT_ID`, whereas `RumController.ingest` (line 34) writes using `principal.tenantId()`.
  - **Impact:** In single-tenant local deployments this works, but in any multi-tenant setup: (a) non-default tenants' RUM events are invisible to `/api/v1/rum/*` reads, and (b) all host, container, and filelog telemetry is visible exclusively to `00000000-0000-0000-0000-000000000001`.

### 4.2 Backend Tenant Enforcement & SQL Parameterization
- **Verified (Source):** All ClickHouse queries in `ClickHouseInfraQueryService`, `ClickHouseLogQueryService`, and `ClickHouseRumService` use ClickHouse HTTP named query parameters (`{tenantId:String}`, `{search:String}`, `{traceId:String}`, etc.) rather than string concatenation of user input. Every query includes `tenant_id = {tenantId:String}` (or `toUUID({tenantId:String})` / `if(empty(ResourceAttributes['pulsetrace.tenant.id']), ..., ...) = {tenantId:String}`).
- **Verified (Source):** `ClickHouseLogQueryService.getLogsForTrace` validates `traceId` with `^[a-fA-F0-9]{32}$`, scopes by `tenantId`, and enforces `LIMIT <= 200`.

---

## 5. Audit B — Docker Socket Security Findings

### Finding F-02 (CRITICAL) — Read-Only Docker Socket Mount (`:ro`) + Root Collector (`0:0`)
- **Affected Files:** `infra/docker-compose.yml` (lines 72–86), `infra/otel-collector/otel-collector.yaml` (lines 46–54).
- **Verified (Runtime `docker inspect apm-otel-collector`):**
  - `Binds`: `[".../infra/logs:/var/log/pulsetrace:ro", ".../otel-collector.yaml:/etc/otelcol-contrib/config.yaml:ro", "infra_apm_otel_queue_data:/var/lib/otelcol/file_storage:rw", "/run/host-services/docker.proxy.sock:/var/run/docker.sock:ro"]`
  - `User=0:0`, `CapDrop=null`, `CapAdd=null`, `SecurityOpt=null`, `Privileged=false`, `ReadonlyRootfs=false`.
- **Technical Explanation:** Mounting `/var/run/docker.sock` with `:ro` only prevents filesystem-level unlinking/renaming of the socket node inside the container. It does **not** restrict `connect()` or HTTP `POST`/`PUT`/`DELETE` calls over the Unix domain socket. Although `docker_stats` only performs read-only `GET /containers/json` and `GET /containers/{id}/stats` calls, any RCE or config compromise in `apm-otel-collector` (running as `root`) yields unrestricted Docker Engine API access (creating privileged containers, mounting host `/` into a container, etc.).
- **macOS vs Linux Context:** On macOS Docker Desktop, `/run/host-services/docker.proxy.sock` exposes the Docker Desktop Linux VM daemon (with shared macOS host bind-mount paths). On a Linux production host, it grants immediate root-equivalent control over the host.
- **Recommended Remediation:** Place a `tecnativa/docker-socket-proxy` (or equivalent) sidecar between `apm-otel-collector` and `/var/run/docker.sock` permitting **only** `CONTAINERS=1` (`GET` stats/list) and `INFO=1`, drop `user: "0:0"` where possible, add `cap_drop: ["ALL"]`, `security_opt: ["no-new-privileges:true"]`, and `read_only: true` on the Collector container.
- **Mandatory before Phase 9?** **Yes** for any shared/production deployment; acceptable only in isolated single-user local dev if documented.

---

## 6. Audit C — Browser RUM Ingestion Security Findings

### 6.1 Authentication & Application Scoping
- **Verified (Source):** `SecurityConfig.java` (lines 88–100) places `/api/v1/rum/ingest` on `agentSecurityFilterChain`, requiring `ROLE_AGENT` authenticated via `ApiKeyAuthenticationFilter` (`X-APM-API-Key`). Revoked/expired keys are rejected with `401 INVALID_API_KEY`.
- **Finding F-04 (HIGH) — Client-Supplied `appName` Spoofing in `POST /api/v1/rum/ingest`:**
  - `RumController.java` (line 34) passes `principal.applicationId()` and `request` to `ClickHouseRumService.ingestEvents`, which writes `bound(batch.appName(), 120, "pulsetrace-web")` (line 59) to `rum_events.app_name` without verifying it against the `Application` owned by `principal.applicationId()`.
  - **Impact:** Any client holding a valid browser API key for App A can inject fake Core Web Vitals or JS errors under App B's `appName` within the same tenant.
  - **Remediation:** Resolve `appName` server-side from `ApplicationRepository` using `principal.applicationId()` (or enforce `batch.appName().equals(app.getServiceName())`).

### 6.2 Rate Limiting & Payload Validation
- **Finding F-01 (CRITICAL) — Pre-Authentication Rate-Limit Bucket Exhaustion & Heap DoS (`Bucket4jRateLimitFilter.java`):**
  - `SecurityConfig.java` (lines 98–99) registers `Bucket4jRateLimitFilter` **before** `ApiKeyAuthenticationFilter`.
  - `Bucket4jRateLimitFilter.java` (lines 39–49) derives `bucketKey = keyHeader.substring(0, 11)` for any `X-APM-API-Key` of length `>= 11` and inserts into an **unbounded, non-evicting** `ConcurrentHashMap<String, Bucket> buckets`.
  - **Impact:**
    1. **Unauthenticated OOM DoS:** An attacker can send requests with randomized 11-char `X-APM-API-Key` headers (failing auth downstream with `401`), allocating an unbounded number of `Bucket` objects in JVM heap.
    2. **Pre-Auth Quota Exhaustion:** PulseTrace API keys share a deterministic 11-char prefix (`pt_<8hex>`). Knowing only the prefix (exposed in browser JS bundles or logs), an attacker can send `120` invalid requests/minute to exhaust the legitimate key's bucket and block real telemetry.
  - **Remediation:** Authenticate the API key first (or rate-limit unauthenticated/invalid requests by IP using a bounded Caffeine/LRU cache with TTL), and key authenticated buckets by `principal.apiKeyId()` (or `tenantId` + `applicationId`).
  - **Mandatory before Phase 9?** **Yes.**

- **Finding F-06 (MEDIUM) — Missing Request Size Cap, CORS Policy, Numeric Upper Bounds & Server-Side Email/JWT Scrubbing:**
  - `ClickHouseRumService.java` enforces `MAX_BATCH_EVENTS = 50`, bounds strings (`route` 256, `url_path` 512, `error_message` 1024, `error_stack` 4096), and checks `val >= 0` & finite, but:
    1. No explicit `Content-Length` / Jackson payload size limit is set on `/api/v1/rum/ingest`.
    2. `sanitizeDouble` does not cap extreme `vitalValue` outliers (e.g., `1e15`), which can skew `avgMerge` (though `quantileMerge(0.75)` is outlier-resistant).
    3. `scrubSensitiveText` (line 359) only strips `bearer ...`, `password=...`, `token=...`—it does **not** strip emails or JWTs like `pulseTraceRum.ts` does, so direct API callers or error messages containing emails/JWTs persist unredacted in ClickHouse.
    4. `SecurityConfig.java` defines no `.cors(...)` configuration, limiting `pulseTraceRum.ts` to same-origin deployments unless fronted by a reverse proxy.

### 6.3 W3C Trace Propagation (`pulseTraceRum.ts`)
- **Verified (Source):** `pulseTraceRum.ts` (lines 67–74, 211–236) generates valid W3C `traceparent` (`00-<32hex>-<16hex>-01`), only injects on same-origin or explicitly configured `propagateTraceOrigins`, skips `endpoint` (`/api/v1/rum/ingest`), and preserves caller-supplied `traceparent` headers.

---

## 7. Audit D — Log Pipeline Reliability and Security Findings

### Finding F-05 (HIGH) — `filelog` Missing Persistent Checkpoint Storage & Multiline Stack-Trace Handling
- **Affected File:** `infra/otel-collector/otel-collector.yaml` (lines 55–79).
- **Verified (Source):**
  - `filelog` specifies `start_at: beginning` without `storage: file_storage` (unlike `clickhouse` exporter at line 152).
  - **Impact:** On every `apm-otel-collector` restart, `filelog` has no persisted file offsets and re-ingests `/var/log/pulsetrace/*.log` from the beginning, creating duplicate rows in `otel_logs` and inflating `otel_logs_volume_1m`.
  - **Timestamp & Multiline Gaps:** `json_parser.timestamp.layout` is `'%Y-%m-%dT%H:%M:%S.%LZ'`, which fails on second-precision ISO timestamps (verified during Phase 8 live E2E where `%Y-%m-%dT%H:%M:%SZ` fell back via `on_error: send` to Collector observed time). No `multiline` operator is configured for plain-text Java stack traces.
- **Verified (Backpressure):** `clickhouse` exporter uses `sending_queue` backed by `file_storage` (`max_size: 512 MiB`, `queue_size: 1000`, `block_on_overflow: false`) and `memory_limiter` (`limit_mib: 384`, `spike_limit_mib: 96`), protecting Collector memory during ClickHouse outages (though queue overflow drops batches when `block_on_overflow: false`).

---

## 8. Audit E — RUM Measurement Accuracy and ClickHouse Aggregation

- **Verified Correctness (Source):** `004_phase8_infra_logs_rum.sql` (lines 176–202) and `ClickHouseRumService.java` (lines 131–138) use **`quantileState(0.75)(vital_value)`** in `rum_vitals_1m_mv` and **`quantileMerge(0.75)(p75_state)`** at query time. This is mathematically mergeable across minute buckets and avoids the average-of-percentiles anti-pattern.
- **Finding F-08 (LOW) — `rum_events` vs `rum_vitals_1m` TTL Drift & `pulseTraceRum.ts` Reporting Nuances:**
  - `004_phase8_infra_logs_rum.sql` sets `TTL toDateTime(timestamp) + INTERVAL 14 DAY` on `rum_events` (line 164) and `INTERVAL 30 DAY` on `rum_vitals_1m` (line 184), whereas `phase-8-report.md` Section 3 inaccurately described `rum_events` as having a 30-day TTL.
  - `RumPage.tsx` displays `sampleCount` on each vital card, but does not flag low sample sizes (e.g., `< 30` samples) as statistically noisy.
  - `pulseTraceRum.ts` wraps `fetch` only (not `XMLHttpRequest`) and flushes on `visibilitychange === 'hidden'` and `flushIntervalMs` (default `5000ms`) with `keepalive: true`.

---

## 9. Audit F — Infrastructure Monitoring Accuracy Findings

### Finding F-07 (MEDIUM) — Cumulative Counter Aggregation & Containerized Host Representation
- **Affected Files:** `infra/clickhouse/migrations/004_phase8_infra_logs_rum.sql` (lines 36–49, 89–105), `ClickHouseInfraQueryService.java` (lines 64–67, 168–170).
- **Verified (Source + Runtime):**
  1. `otel_infra_host_sum_1m_mv` and `otel_infra_container_sum_1m_mv` ingest cumulative sum metrics (`system.disk.io`, `system.network.io`, `container.network.io.usage.rx_bytes`) into `avgState(Value)` / `max(Value)`, and `ClickHouseInfraQueryService` queries `maxIf(max_val, ...)` — returning cumulative totals since host/container boot rather than per-minute deltas or byte/sec rates.
  2. On macOS Docker Desktop, `apm-otel-collector` runs inside the Docker Desktop Linux VM (`pulsetrace-local-host`, verified in ClickHouse: `875` rows). `system.cpu.utilization` and `system.memory.utilization` measure the **Linux VM**, not macOS hardware, and `processCount` returns `0` when `system.processes.count` is absent rather than indicating metric unavailability (`null`).

---

## 10. Audit G — Operational Resilience Findings

- **Single Points of Failure:** `apm-otel-collector` is a single instance (`mem_limit: 512m`) handling OTLP ingress, `hostmetrics`, `docker_stats`, and `filelog`. Persistent `file_storage` (`512 MiB` max) protects ClickHouse exports across outages up to `queue_size: 1000` batches.
- **Live Resource State (Verified Read-Only):** ClickHouse holds `875` host rollup rows, `13` log rows, and `8` RUM rows with healthy container operation.

---

## 11. Cross-Phase Compatibility Findings

- **Informational (F-09):** Verified source compatibility with Phase 3 (OTLP Envoy `ext_authz` intact), Phase 5 (`otel_traces` / `otel_metrics_*` untouched), Phase 6 (`TopologyController` / `Dashboards` untouched), Phase 7 (`ClickHouseAlertQueryService` extended cleanly with 9 Phase 8 signals using `quantileMerge(0.75)(p75_state)` for RUM vitals), and UI Excellence (`PageHeader`, `MetricCard`, `UPlotTimeSeriesChart`, `ThemeProvider`).

---

## 12. Risk Register

| ID | Severity | Component | Summary | Mandatory Before Phase 9 |
|---|---|---|---|---|
| **F-01** | **CRITICAL** | `Bucket4jRateLimitFilter.java`, `SecurityConfig.java` | Pre-auth rate limit keyed by 11-char prefix in unbounded `ConcurrentHashMap` (OOM DoS + prefix quota collision) | **Yes** |
| **F-02** | **CRITICAL** | `infra/docker-compose.yml` (`otel-collector`) | `/var/run/docker.sock:ro` + `user: "0:0"` still permits full Docker Engine API mutations | **Yes** (prod/shared); proxy recommended |
| **F-03** | **HIGH** | `otel-collector.yaml`, `InfraController`, `LogController`, `RumController` | Hardcoded `DEFAULT_TENANT_ID` on reads & `resource/infra_defaults` vs `principal.tenantId()` on RUM ingest | **Yes** (for multi-tenancy) |
| **F-04** | **HIGH** | `RumController.java`, `ClickHouseRumService.java` | Client-supplied `batch.appName()` not verified against `principal.applicationId()` | **Yes** |
| **F-05** | **HIGH** | `infra/otel-collector/otel-collector.yaml` (`filelog`) | Missing `storage: file_storage` causes duplicate log ingestion on restart; no multiline Java stack parser | **Yes** |
| **F-06** | **MEDIUM** | `RumController.java`, `ClickHouseRumService.java`, `SecurityConfig.java` | Missing request size cap, CORS config, numeric vital upper bounds, and server-side email/JWT scrubbing | No (recommended) |
| **F-07** | **MEDIUM** | `004_phase8_infra_logs_rum.sql`, `ClickHouseInfraQueryService.java` | Cumulative disk/net counters shown as `max` instead of rate/delta; VM metrics presented as host; `processCount=0` | No (recommended) |
| **F-08** | **LOW** | `004_phase8_infra_logs_rum.sql`, `pulseTraceRum.ts`, `RumPage.tsx` | `rum_events` 14d vs `rum_vitals_1m` 30d TTL doc drift; no XHR instrumentation; no low-sample indicator | No |
| **F-09** | **INFO** | Cross-phase integration | Phases 3, 5, 6, 7, and UI design system compatibility verified | N/A |

---

## 13. Mandatory Remediation Items (Before Phase 9)

1. **Fix F-01 (`Bucket4jRateLimitFilter`):** Move per-key rate limiting **after** `ApiKeyAuthenticationFilter` (keyed by `principal.apiKeyId()`), and add a bounded-size/TTL IP limiter (e.g., Caffeine) for unauthenticated/invalid requests.
2. **Fix F-02 (Docker Socket Least Privilege):** Introduce a read-only Docker socket proxy (`CONTAINERS=1`, `INFO=1`, all mutations disabled), run `apm-otel-collector` as non-root with `cap_drop: ["ALL"]` and `no-new-privileges:true`.
3. **Fix F-04 (RUM `appName` Binding):** Resolve `appName` from `ApplicationRepository` via `principal.applicationId()` in `RumController.ingest`.
4. **Fix F-05 (`filelog` Checkpointing):** Add `storage: file_storage` to `filelog` in `otel-collector.yaml`, widen timestamp parsing to accept both second- and millisecond-precision ISO-8601 timestamps, and add a `multiline` operator for Java stack traces.
5. **Fix F-03 (Tenant Read Scoping):** Resolve `tenantId` from the authenticated user/session context (once multi-tenant user auth lands) rather than `AuditService.DEFAULT_TENANT_ID`, and document/gate host-level infra visibility for multi-tenant deployments.

---

## 14. Recommended Improvements

- Add server-side email & JWT regex scrubbing in `ClickHouseRumService.scrubSensitiveText`, cap `vitalValue` upper bounds, and configure explicit `spring.servlet.multipart` / Jackson max payload size for `/api/v1/rum/ingest`.
- Compute `rate()` / `non_negative_derivative` for cumulative `system.disk.io`, `system.network.io`, and `container.network.io.*` metrics, surface `processCount` as `null` when unavailable, and label Docker Desktop Linux VM host metrics clearly in `InfrastructurePage.tsx`.
- Add explicit CORS origin allowlisting when deploying Browser RUM for cross-origin frontend apps.

---

## 15. Deferred Investigations

- Controlled failure-injection experiments (killing ClickHouse mid-batch, rotating log files under load, and sending 10,000+ randomized invalid `X-APM-API-Key` headers) require an isolated disposable test environment and were intentionally omitted under the read-only audit rules.

---

## 16. Phase 9 Readiness Recommendation

- **Recommendation:** Remediate **F-01, F-02, F-04, F-05** (and **F-03** if multi-tenant reads are planned) in a short hardening pass prior to starting Phase 9 (Synthetic Monitoring, eBPF/Beyla, Continuous Profiling).

---

## 17. Final Audit Disposition

**Disposition: NOT READY**

Two Critical findings (**F-01** pre-auth rate-limit heap DoS & prefix collision; **F-02** root Collector with unrestricted Docker socket access) and three High findings (**F-03** single-tenant read hardcoding vs multi-tenant RUM write; **F-04** RUM `appName` spoofing; **F-05** `filelog` duplicate ingestion on restart) must be addressed before Phase 9.
