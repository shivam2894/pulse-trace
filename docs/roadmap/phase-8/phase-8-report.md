# PulseTrace APM — Phase 8 Implementation Report
## Infrastructure Observability, Log Management & Browser Real User Monitoring (RUM)

**Repository:** `/Users/shivam/Desktop/APM_Tool`  
**Branch / Base Commit:** `main` @ `b780b9d` (uncommitted working-tree implementation)  
**Date:** 2026-12-16  
**Status:** Implemented & Verified (Backend 29/29 tests passing; Frontend 22/22 tests passing + Vite production build; Live E2E verified against Docker Compose ClickHouse, PostgreSQL, and OTel Collector)

---

## 1. Executive Summary

Phase 8 extends PulseTrace APM from distributed tracing, JVM/service RED metrics, topology, dashboards, alerting, and causal RCA into a full-stack observability platform covering:
1. **Phase 8A — Host & Container Infrastructure Monitoring:** OTel Collector `hostmetrics` and `docker_stats` receivers streaming into ClickHouse 1-minute rollup tables (`otel_infra_host_1m`, `otel_infra_container_1m`), correlated with application services in `/infrastructure`.
2. **Phase 8B — Log Ingestion, Storage, Search & Trace Correlation:** OTLP logs + `filelog` JSON receiver (`/var/log/pulsetrace/*.log`) stored in ClickHouse `otel_logs` with `otel_logs_volume_1m` severity rollups, paginated Log Explorer (`/logs`), and bidirectional trace-log drilldown (`View Logs for Trace` in `TracesPage`).
3. **Phase 8C — Browser Real User Monitoring (RUM) & Core Web Vitals:** Lightweight `pulseTraceRum.ts` SDK built on Google `web-vitals` (`LCP`, `INP`, `CLS`, `FCP`, `TTFB`), JS error capture, PII scrubbing, W3C `traceparent` `fetch` propagation, API-key + Bucket4j rate-limited ingestion (`POST /api/v1/rum/ingest`), ClickHouse `rum_events` / `rum_vitals_1m`, and `RumPage` (`/rum`).
4. **Phase 8E — Alerting & RCA Integration:** 9 new Phase 8 allowlisted alert signals (`HOST_CPU_UTILIZATION_PCT`, `HOST_MEMORY_USAGE_PCT`, `CONTAINER_CPU_UTILIZATION_PCT`, `CONTAINER_MEMORY_USAGE_PCT`, `LOG_ERROR_RATE_PER_MIN`, `RUM_LCP_P75_MS`, `RUM_INP_P75_MS`, `RUM_CLS_P75`, `RUM_JS_ERROR_RATE_PCT`) wired into `ClickHouseAlertQueryService`.

---

## 2. Authoritative Scope & Architectural Decisions

- **Authoritative Source:** `docs/roadmap/unified-feature-inventory.md` Section B (`Host & Container Infrastructure`, `Log Ingestion & Trace Correlation`, `Browser RUM & Core Web Vitals`).
- **Docker Compose over Kubernetes:** `infra/docker-compose.yml` runs a local Docker Compose stack, so `docker_stats` (`unix:///var/run/docker.sock`) was implemented instead of Kubernetes `kubeletstats`.
- **ClickHouse Unified Telemetry Storage:** All Phase 8 metrics, logs, and RUM events reuse `apm_telemetry` in ClickHouse with tenant-leading sorting keys (`tenant_id, ...`) and 1-minute `AggregatingMergeTree` / `SummingMergeTree` materialized views rather than introducing Elasticsearch or Loki.
- **Standalone Browser RUM SDK (`pulseTraceRum.ts`):** Uses `web-vitals` + native `PerformanceNavigationTiming` + `fetch` `traceparent` wrapper (~4 KB) instead of heavy `@opentelemetry/sdk-trace-web` bundles, keeping the frontend bundle lean while preserving full W3C trace correlation.

---

## 3. ClickHouse Schema & Migrations

File: `infra/clickhouse/migrations/004_phase8_infra_logs_rum.sql` (applied to live `apm-clickhouse`):
- **Host Rollups:** `otel_infra_host_1m` (`AggregatingMergeTree`) + `otel_infra_host_1m_gauge_mv` + `otel_infra_host_1m_sum_mv` keyed by `(tenant_id, host_name, metric_name, bucket)`.
- **Container Rollups:** `otel_infra_container_1m` (`AggregatingMergeTree`) + `otel_infra_container_1m_gauge_mv` + `otel_infra_container_1m_sum_mv` keyed by `(tenant_id, host_name, container_name, container_id, image_name, metric_name, bucket)`.
- **Log Volume Rollups:** `otel_logs_volume_1m` (`SummingMergeTree`) + `otel_logs_volume_1m_mv` aggregating per-minute `trace_count`, `debug_count`, `info_count`, `warn_count`, `error_count`, `fatal_count` per `(tenant_id, service_name, environment, bucket)`.
- **RUM Storage:** `rum_events` (`MergeTree`, 30-day TTL, ordered by `(tenant_id, app_name, environment, event_type, timestamp)`) and `rum_vitals_1m` (`AggregatingMergeTree`) + `rum_vitals_1m_mv` storing p75/avg quantiles, `good_count`, `poor_count`, `page_views`, and `js_errors`.

---

## 4. Telemetry Ingestion Pipeline (`OTel Collector` & `Docker Compose`)

- `infra/otel-collector/otel-collector.yaml`:
  - Added `hostmetrics` receiver (`15s` collection interval: `cpu`, `memory`, `load`, `disk`, `filesystem`, `network`, `paging`, `processes`).
  - Added `docker_stats` receiver (`unix:///var/run/docker.sock`, `15s` interval).
  - Added `filelog` receiver tailing `/var/log/pulsetrace/*.log` with `json_parser`, `trace_parser` (`trace_id`, `span_id`), and `severity_parser`.
  - Added `resource/infra_defaults` processor ensuring `pulsetrace.tenant.id` defaults to `00000000-0000-0000-0000-000000000001` for host/container/filelog pipelines.
  - Wired `metrics/infra` and `logs/filelog` pipelines to the ClickHouse exporter.
- `infra/docker-compose.yml`:
  - Mounted `/var/run/docker.sock:/var/run/docker.sock:ro` and `./logs:/var/log/pulsetrace:ro` into `apm-otel-collector`.

---

## 5. Backend Storage Services (`apm-storage`)

Package: `backend/apm-storage/src/main/java/com/apm/platform/storage/clickhouse/`
- `Phase8Dtos.java`: Immutable Java 21 `record` DTOs for Infra (`HostSummaryDto`, `InfraMetricPointDto`, `ContainerSummaryDto`, `InfraServiceLinkDto`, `InfraTopologyDto`), Logs (`LogRecordDto`, `LogSearchResponseDto`, `LogHistogramBucketDto`), and RUM (`RumIngestEventDto`, `RumIngestBatchRequestDto`, `RumVitalSummaryDto`, `RumTimeseriesPointDto`, `RumBreakdownDto`, `RumOverviewDto`, `RumRoutePerformanceDto`, `RumErrorSummaryDto`).
- `ClickHouseInfraQueryService.java`: Parameterized ClickHouse HTTP queries for host summaries, host time-series metrics, container summaries, container time-series metrics, and host↔container↔service topology correlation.
- `ClickHouseLogQueryService.java`: Paginated full-text + attribute + severity + service + environment + host + trace/span search (`LIMIT`/`OFFSET` + `totalCount`), per-minute severity histogram, and `getLogsByTrace(tenantId, traceId, limit)`.
- `ClickHouseRumService.java`: Validates event types (`web_vital`, `page_load`, `js_error`, `api_request`), validates Core Web Vitals (`LCP`, `INP`, `CLS`, `FCP`, `TTFB`), scrubs PII (emails, Bearer tokens, JWTs, query params), inserts NDJSON into `rum_events`, and queries overview/routes/JS errors.
- `ClickHouseAlertQueryService.java`: Added 9 Phase 8 alert signals across Host, Container, Log, and RUM tables.

---

## 6. Control Plane APIs & Security (`apm-control-plane`)

- `InfraController.java` (`/api/v1/infra/**`):
  - `GET /api/v1/infra/hosts`
  - `GET /api/v1/infra/hosts/{hostName}/metrics`
  - `GET /api/v1/infra/containers`
  - `GET /api/v1/infra/containers/{containerName}/metrics`
  - `GET /api/v1/infra/topology`
- `LogController.java` (`/api/v1/logs/**`):
  - `GET /api/v1/logs` (paginated search)
  - `GET /api/v1/logs/histogram`
  - `GET /api/v1/logs/by-trace/{traceId}`
- `RumController.java` (`/api/v1/rum/**`):
  - `POST /api/v1/rum/ingest` (authenticated via `X-APM-API-Key` in `SecurityConfig.agentSecurityFilterChain`, rate-limited by `Bucket4jRateLimitFilter`)
  - `GET /api/v1/rum/overview`
  - `GET /api/v1/rum/routes`
  - `GET /api/v1/rum/errors`
- `ApplicationDtos.java`: Extended `language` validation pattern to permit `browser`.

---

## 7. Frontend Implementation (`frontend`)

- `frontend/src/api/client.ts`: Added TypeScript interfaces and `apiClient` methods (`getInfraHosts`, `getInfraHostMetrics`, `getInfraContainers`, `getInfraContainerMetrics`, `getInfraTopology`, `searchLogs`, `getLogHistogram`, `getLogsByTrace`, `getRumOverview`, `getRumRoutes`, `getRumErrors`).
- `frontend/src/rum/pulseTraceRum.ts`: Browser RUM SDK using `web-vitals` (`onLCP`, `onINP`, `onCLS`, `onFCP`, `onTTFB`), `PerformanceNavigationTiming`, `window.onerror`/`unhandledrejection`, W3C `traceparent` injection on same-origin / allowlisted `fetch()`, PII scrubbing (`scrubPii`, `sanitizePath`), and batched `keepalive` delivery to `/api/v1/rum/ingest`.
- `frontend/src/pages/InfrastructurePage.tsx`: `/infrastructure` page with Host, Container, and Topology tabs, KPI `MetricCard`s, search/host filters, and `uPlot` drilldown drawers.
- `frontend/src/pages/LogsPage.tsx`: `/logs` Log Explorer with severity/service/trace/host/text filters, severity volume `uPlot` histogram, paginated table, structured detail drawer, and `"View Trace"` drilldown.
- `frontend/src/pages/RumPage.tsx`: `/rum` Browser RUM page with Core Web Vitals p75 cards, `uPlot` LCP/INP & Page View/Error charts, route performance table, browser/device breakdowns, and JS error trace links.
- `frontend/src/pages/TracesPage.tsx`: Added `"View Logs for Trace"` button and correlated logs drawer inside trace detail view.
- `frontend/src/App.tsx` & `frontend/src/components/AppShell.tsx`: Added lazy routes and sidebar navigation entries for Infrastructure, Log Explorer, and Browser RUM.

---

## 8. Backend & Frontend Automated Test Results

- **Backend (`mvn -B test package` with Java 21, `POSTGRES_PORT=5433`, `CLICKHOUSE_PASSWORD=apm_ch_local_dev_password`):**
  - **29/29 tests passed, 0 failures, 0 errors (`BUILD SUCCESS`)**, including `Phase8InfraLogsRumIntegrationTest` covering live ClickHouse `hostmetrics`/`docker_stats`, log search + histogram + trace correlation + tenant isolation, RUM API key auth + PII scrubbing + overview/routes/errors, and Phase 8 alert signal evaluation.
- **Frontend (`npx vitest run --no-file-parallelism` & `npm run build`):**
  - **7/7 test files passed (22/22 tests passed)**, including `src/__tests__/Phase8Pages.test.tsx` (6 tests covering `InfrastructurePage`, `LogsPage` pagination & drawer, `RumPage`, `TracesPage` `"View Logs for Trace"` drawer, and `pulseTraceRum` SDK).
  - `tsc -b && vite build` succeeded cleanly (`✓ built in 7.96s`).

---

## 9. Live End-to-End Verification

Executed against live Docker Compose services (`apm-postgres:5433`, `apm-clickhouse:8123`, `apm-otel-collector`, `apm-alertmanager:9093`) and `apm-server-0.1.0-SNAPSHOT.jar` on port `18080`:
- **Host & Container Metrics:** `GET /api/v1/infra/hosts` returned live `pulsetrace-local-host` (`cpuUtilizationPct: 12.5`, `memoryUtilizationPct: 17.47`, `containerCount: 7`); `GET /api/v1/infra/containers` returned all 7 running containers.
- **Filelog & Trace Correlation:** Appended structured JSON log with `trace_id: 88888888888888888888888888888888` to `infra/logs/sample.log`; verified ingestion via `GET /api/v1/logs?search=Phase8`, `GET /api/v1/logs/histogram`, and `GET /api/v1/logs/by-trace/88888888888888888888888888888888`.
- **Browser RUM Ingest & Queries:** Registered `browser` application, generated `X-APM-API-Key`, ingested `web_vital` (`LCP: 1820.5`) and `js_error` events via `POST /api/v1/rum/ingest` (`{"accepted":2}`), and verified `GET /api/v1/rum/overview`, `GET /api/v1/rum/routes`, and `GET /api/v1/rum/errors`.
- **Server Resource Footprint:** `apm-server` JVM RSS was ~595 MB (`609324` KB, `0.9%` host memory) under E2E verification, then shut down cleanly.

---

## 10. Security & Tenant Isolation Verification

- Every ClickHouse query in `ClickHouseInfraQueryService`, `ClickHouseLogQueryService`, and `ClickHouseRumService` enforces `tenant_id = '<tenantUuid>'` and uses strict identifier/string escaping and bounded time ranges (`MAX_RANGE = 7d`).
- `POST /api/v1/rum/ingest` is authenticated exclusively via `X-APM-API-Key` (`ROLE_AGENT`) and protected by `Bucket4jRateLimitFilter`.
- PII scrubbing runs both client-side (`pulseTraceRum.ts`) and server-side (`ClickHouseRumService.java`) for emails, Bearer tokens, JWTs, and URL query strings.

---

## 11. Files Added & Modified

- **Infra:** `infra/clickhouse/migrations/004_phase8_infra_logs_rum.sql`, `infra/otel-collector/otel-collector.yaml`, `infra/docker-compose.yml`
- **Backend (`apm-storage`):** `Phase8Dtos.java`, `ClickHouseInfraQueryService.java`, `ClickHouseLogQueryService.java`, `ClickHouseRumService.java`, `ClickHouseAlertQueryService.java`
- **Backend (`apm-control-plane`):** `InfraController.java`, `LogController.java`, `RumController.java`, `SecurityConfig.java`, `ApplicationDtos.java`
- **Backend (`apm-server` tests):** `Phase8InfraLogsRumIntegrationTest.java`
- **Frontend:** `package.json`, `src/api/client.ts`, `src/rum/pulseTraceRum.ts`, `src/pages/InfrastructurePage.tsx`, `src/pages/LogsPage.tsx`, `src/pages/RumPage.tsx`, `src/pages/TracesPage.tsx`, `src/App.tsx`, `src/components/AppShell.tsx`, `src/__tests__/Phase8Pages.test.tsx`
- **Docs:** `docs/roadmap/unified-feature-inventory.md`, `docs/roadmap/phase-8/phase-8-report.md`

---

## 12. Alerting & RCA Integration (Phase 8E)

`ClickHouseAlertQueryService` evaluates 9 new Phase 8 signals (`HOST_CPU_UTILIZATION_PCT`, `HOST_MEMORY_USAGE_PCT`, `CONTAINER_CPU_UTILIZATION_PCT`, `CONTAINER_MEMORY_USAGE_PCT`, `LOG_ERROR_RATE_PER_MIN`, `RUM_LCP_P75_MS`, `RUM_INP_P75_MS`, `RUM_CLS_P75`, `RUM_JS_ERROR_RATE_PCT`) alongside existing RED/JVM/DB signals so Alertmanager rules can fire on host saturation, log error spikes, and Core Web Vitals regressions.

---

## 13. Known Limitations

- `processCount` in `HostSummaryDto` reports `0` when host `system.processes.count` is unavailable from macOS Docker Desktop Linux VM `hostmetrics` in containerized mode.
- `InfrastructurePage` service-to-container linking relies on `service.name` / `container.id` resource attributes emitted by instrumented workloads.

---

## 14. Operational Runbook Notes

- To tail additional application log files, mount them into `apm-otel-collector` under `/var/log/pulsetrace/*.log` in JSON format with optional `trace_id`, `span_id`, `level`, and `service` keys.
- To enable Browser RUM in any web app, initialize `initPulseTraceRum({ appName, environment, apiKey })` with a `browser`-language application API key.

---

## 15. Deferred Scope (Independent DBM — Inventory Section C)

The following Phase 8 items from `docs/roadmap/unified-feature-inventory.md` Section C are explicitly deferred because `infra/docker-compose.yml` does not provision Oracle Database, MySQL/MariaDB, or Redis target instances:
- **Oracle Database Independent DBM** & **`DBMS_APPLICATION_INFO` App-to-DB Correlation**
- **MySQL / MariaDB & Redis Independent DBM** (`mysql` and `redis` OTel Collector receivers)

These can be enabled in a follow-up increment once target database containers/instances and credentials are added to the deployment topology.

---

## 16. Next Steps (Phase 9)

- Synthetic Monitoring (scheduled Playwright / HTTP checks)
- eBPF Zero-Code App & Network Tracing (Grafana Beyla / OBI)
- Continuous Profiling (Async-Profiler / JFR + Parca Agent)
