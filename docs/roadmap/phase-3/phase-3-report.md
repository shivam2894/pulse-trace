# PulseTrace APM — Phase 3 Implementation Report

**Phase:** Phase 3 — OTLP Ingestion Gateway, ClickHouse Integration & Service/Trace Investigation UI  
**Disposition:** **PASS WITH QUALIFICATIONS**  
**Date:** 2026-12-16  

---

## 1. Executive Summary

Phase 3 (`M1`–`M5`) has been implemented and verified end-to-end while strictly preserving all five closed architecture decisions:

1. **Production Sampling:** Phase 3 dynamic parent-based head sampling (`PulseTraceDynamicSampler`, default `0.25` prod / `1.0` dev) preserved; Phase 5 tail sampling not introduced prematurely.
2. **Collector Authentication:** Envoy edge proxy (`envoyproxy/envoy:v1.31-latest`) with `ext_authz` calling the Control Plane internal endpoint (`/api/v1/internal/auth/otlp` with a 30-second Caffeine cache), in front of stock `otel/opentelemetry-collector-contrib:0.167.0` (no custom `ocb` Collector build).
3. **Java AppCDS:** Agent-inclusive AppCDS remains deferred; application-only AppCDS guidance remains Phase 4.
4. **SQLCommenter:** Opt-in PostgreSQL SQLCommenter / Oracle `DBMS_APPLICATION_INFO` session context remain Phase 8.
5. **Collector Phase Boundary:** Phase 3 implements the stateless OTLP ingestion gateway with `file_storage` (`bbolt`) persistent queue; Phase 5 trace-ID-affine load balancing, tail sampling, `spanmetrics`, and ClickHouse rollups are deferred.

---

## 2. Implemented Milestones & Artifacts

### M1 — Authenticated OTLP Ingestion Gateway
- **Control Plane Internal Auth:**
  - `backend/apm-control-plane/src/main/java/com/apm/platform/controlplane/service/ApiKeyService.java`: Added 30-second `Caffeine` cache (`otlpAuthCache`, `maxSize=10000`) for `authenticateCachedForOtlp(rawKey)` with immediate cache eviction on `revoke()`.
  - `backend/apm-control-plane/src/main/java/com/apm/platform/controlplane/api/InternalOtlpAuthController.java`: Exposes `/api/v1/internal/auth/otlp` and `/**`, returning `200 OK` with `X-PulseTrace-Tenant-Id`, `X-PulseTrace-Application-Id`, and `X-PulseTrace-Environment-Id`, or `401 Unauthorized`.
  - `backend/apm-control-plane/src/main/java/com/apm/platform/controlplane/security/SecurityConfig.java`: Added `@Order(0)` `internalOtlpAuthFilterChain` permitting `/api/v1/internal/auth/otlp/**`.
- **Envoy Edge Proxy (`infra/envoy/envoy.yaml`):**
  - Listeners on `:4317` (HTTP/2 gRPC) and `:4318` (HTTP).
  - Lua HTTP filter strips any client-supplied `x-pulsetrace-*` headers before `ext_authz` runs (`failure_mode_allow: false`).
  - `ext_authz` forwards `x-apm-api-key` to Control Plane (`:8080`), injects authoritative `X-PulseTrace-*` headers on `200`, and strips `x-apm-api-key` before forwarding upstream to OTel Collector.
  - Admin endpoint on `:9901` (`LIVE`).
- **Stock OpenTelemetry Collector Contrib (`infra/otel-collector/otel-collector.yaml` & `infra/docker-compose.yml`):**
  - `health_check` on `:13133`.
  - `file_storage` (`bbolt`) at `/var/lib/otelcol/file_storage` backed by dedicated Docker volume `apm_otel_queue_data` (`mem_limit: 512m`, `max_size: 536870912`, `compaction.on_start: true`, `compaction.on_rebound: true`).
  - `otlp` receivers (`14317` gRPC, `14318` HTTP) with `include_metadata: true`.
  - `resource/pulsetrace_identity` processor promotes `metadata.x-pulsetrace-tenant-id`, `metadata.x-pulsetrace-application-id`, and `metadata.x-pulsetrace-environment-id` to `pulsetrace.tenant.id`, `pulsetrace.application.id`, and `pulsetrace.environment.id` **before** `memory_limiter` and `batch`.
  - `clickhouse` exporter (`create_schema: true`, `sending_queue.queue_size: 1000`, `block_on_overflow: false`, `retry_on_failure.max_elapsed_time: 120s`).

### M2 — ClickHouse Telemetry Integration
- Verified automatic schema creation in `apm_telemetry`: `otel_traces`, `otel_logs`, `otel_metrics_gauge`, `otel_metrics_sum`, `otel_metrics_histogram`, `otel_metrics_summary`, `otel_metrics_exponential_histogram`, `otel_traces_trace_id_ts`, `otel_traces_trace_id_ts_mv`.
- Verified traces, metrics, and logs ingestion through Envoy -> OTel Collector -> ClickHouse with `ResourceAttributes['pulsetrace.tenant.id'] = 00000000-0000-0000-0000-000000000001`.
- Verified `file_storage` (`bbolt`) compaction logs (`filestorage@v0.167.0/client.go:310 finished compaction`) and ClickHouse outage recovery: stopping `apm-clickhouse`, ingesting a trace (`HTTP 200`), and restarting `apm-clickhouse` flushed the queued span into `otel_traces` within 2 seconds.

### M3 — Service Inventory UI (`frontend/src/pages/ServicesPage.tsx`)
- Replaced `/services` placeholder in `frontend/src/App.tsx`.
- Displays KPI summary cards (Monitored Services, Total Requests, Overall Failed Rate, Peak P95 Latency), environment filter, service search, time-range selector (`15m`, `1h`, `6h`, `24h`, `7d`), SVG throughput sparklines, avg/P95 latency, failed rate tags, loading/error/empty states, and click-through navigation to `/traces?service=...&environment=...`.

### M4 — Trace Investigation UI (`frontend/src/pages/TracesPage.tsx`)
- Replaced `/traces` placeholder in `frontend/src/App.tsx`.
- Trace search/filter bar (`service`, `environment`, `status`, `minDurationMs`, `search`, time range).
- Trace detail view with synchronized **Flame Graph** + **Span Timeline Waterfall** sharing `selectedSpanId` state, service-colored spans, error highlighting, and a **Span Details** panel categorizing HTTP attributes, Database/SQL attributes, Events & Exceptions, and PulseTrace Identity attributes.

### M5 — Backend ClickHouse Query APIs
- `backend/apm-storage/src/main/java/com/apm/platform/storage/clickhouse/ClickHouseProperties.java`
- `backend/apm-storage/src/main/java/com/apm/platform/storage/clickhouse/TelemetryDtos.java`
- `backend/apm-storage/src/main/java/com/apm/platform/storage/clickhouse/ClickHouseTelemetryQueryService.java`: Dedicated 8-thread `apm-ch-query` `HttpClient` (isolated from Control Plane JPA/HTTP pools), parameterized `{tenantId:String}` ClickHouse queries, clamped max 7-day time window, bounded pagination (`<= 100`).
- `backend/apm-control-plane/src/main/java/com/apm/platform/controlplane/api/TelemetryQueryController.java`: Admin-protected endpoints `GET /api/v1/telemetry/services`, `GET /api/v1/telemetry/traces`, and `GET /api/v1/telemetry/traces/{traceId}` enforcing `AuditService.DEFAULT_TENANT_ID`.

---

## 3. Verification Evidence

### Automated Tests & Builds
- **Backend (`cd backend && mvn test package`):** `BUILD SUCCESS` — **14/14 tests passed** (0 failures, 0 errors, 0 skipped), including `Phase3OtlpAuthAndClickHouseTest`.
- **Frontend (`cd frontend && npm test && npm run build`):**
  - Vitest: **2 test files, 6/6 tests passed** (`AppConsole.test.tsx` + `TelemetryPages.test.tsx`).
  - Production build (`tsc -b && vite build`): **0 TypeScript errors**, built in 5.97s.

### Live Gateway, ClickHouse & Query Benchmarks
- **Auth & Anti-Spoofing (`:4318/v1/traces`):** Missing key -> `401`, Invalid key -> `401`, Valid key + spoofed `X-PulseTrace-Tenant-Id` -> `200` (spoofed header stripped; authoritative tenant ID persisted).
- **Java Agent E2E (`pulsetrace-javaagent.jar` -> Envoy `:4317` -> Collector -> ClickHouse):**
  - ClickHouse row counts observed: `otel_traces = 15`, `otel_metrics_histogram = 26`, `otel_metrics_sum = 128`, `otel_metrics_gauge = 18`, `otel_logs = 1`.
- **Backend Query API Latency (local ClickHouse):**
  - `GET /api/v1/telemetry/services`: `0.104s` (`HTTP 200`)
  - `GET /api/v1/telemetry/traces?limit=5`: `0.022s` (`HTTP 200`)
  - `GET /api/v1/telemetry/traces/{traceId}`: `0.024s` (`HTTP 200`)

### Live Chrome UI Verification (`http://localhost:5173`)
- Verified admin login (`POST /api/v1/auth/login` -> `200`), Service Inventory (`/services`) rendering 3 services (`apm-sample-app`, `pq-test-svc`, `t1-svc-6f52c6`) with SVG sparklines and RED metrics, drill-down to Trace Investigation (`/traces?service=apm-sample-app&environment=prod`) listing 9 traces, and Trace Detail (`9930c040f9d7ac9f280660f9a9880483`) showing synchronized Flame Graph + Waterfall + Span Details updating on span click with SQL (`db.statement`) and HTTP attributes. Zero post-login API errors or JS runtime errors.

---

## 4. Known Qualifications & Limitations

1. **Collector Cold-Start Dependency on ClickHouse:** Because `clickhouseexporter` is configured with `create_schema: true`, if `apm-otel-collector` is started while `apm-clickhouse` is completely unreachable, `clickhouseexporter.Start()` fails (`create database: no such host`). Once running, temporary ClickHouse outages within `max_elapsed_time: 120s` buffer in `file_storage` and recover automatically.
2. **Service Inventory Day-Before Comparison:** As planned in `unified-feature-inventory.md`, the `Day-before` comparison toggle and `uPlot` time-series charts remain Phase 4 enhancements.
3. **Logs UI:** `otel_logs` ingestion and tenant attribution are verified in ClickHouse; a dedicated Logs Explorer UI is outside Phase 3 scope.
