# PulseTrace APM — Phase 4 Implementation Report

**Phase:** Phase 4 — Error Investigation, Service Inventory Enhancements & Application-Only AppCDS Guidance  
**Disposition:** **PASS WITH QUALIFICATIONS**  
**Date:** 2026-12-16  

---

## 1. Executive Summary

Phase 4 (`M1`–`M4`) has been implemented, tested, and verified end-to-end against live ClickHouse telemetry, PostgreSQL control-plane metadata, and Chrome UI rendering:

- **M1 — Error Grouping & Culprit Investigation:** Deterministic message normalization, Java 9+ module-aware stack-trace parsing, culprit identification (`IDENTIFIED` / `INFERRED` / `UNAVAILABLE`), SHA-256 fingerprinting, tenant-isolated ClickHouse query APIs (`/api/v1/telemetry/errors`, `/api/v1/telemetry/errors/{fingerprint}`), and the `/errors` UI with collapsible library frames and trace drill-down.
- **M2 — Service Inventory Enhancements:** Exact 24-hour-preceding-window Day-before comparisons (request count, avg latency, P95 latency, error rate, throughput) and `uPlot` time-series charts (Request Throughput with optional Day-before overlay, Latency Trends, Failed Request Rate) backed by `/api/v1/telemetry/services?compareDayBefore=true` and `/api/v1/telemetry/services/timeseries`.
- **M3 — Optional Application-Only AppCDS Guidance:** Published in `docs/guides/application-only-appcds.md` without altering default agent packaging or recommending `-XX:+AllowArchivingWithJavaAgent`.
- **M4 — Phase 3 Collector Cold-Start Qualification Assessment:** Empirically tested `otel/opentelemetry-collector-contrib:0.167.0` with `create_schema: false` vs `create_schema: true`; retained `create_schema: true` + Compose `depends_on: clickhouse: condition: service_healthy` and documented the operational startup-order qualification.

---

## 2. Initial Repository and Architecture Assessment

- Inspected `docs/roadmap/phase-3/phase-3-report.md`, `docs/roadmap/unified-feature-inventory.md`, `ClickHouseTelemetryQueryService.java`, `TelemetryDtos.java`, `TelemetryQueryController.java`, `ServicesPage.tsx`, `TracesPage.tsx`, `infra/otel-collector/otel-collector.yaml`, and `infra/docker-compose.yml`.
- Verified live ClickHouse `otel_traces` schema stores OTel exception telemetry in `Events.Name = ['exception']` and `Events.Attributes` (`exception.type`, `exception.message`, `exception.stacktrace`), as well as `StatusCode = 'Error'` spans without exception events.
- Preserved the isolated `apm-ch-query` 8-thread `HttpClient` pool in `apm-storage`, parameterized `{tenantId:String}` ClickHouse queries, Envoy `ext_authz` edge authentication, and Phase 3/Phase 5 Collector boundaries.

---

## 3. Milestone-by-Milestone Implementation Details

- **M1 (Error Grouping & Culprit Investigation):** Created `ErrorGroupingHelper.java`, extended `TelemetryDtos.java`, `ClickHouseTelemetryQueryService.java`, and `TelemetryQueryController.java`, and implemented `frontend/src/pages/ErrorsPage.tsx` wired to `/errors` in `frontend/src/App.tsx`.
- **M2 (Service Inventory Enhancements):** Extended `ClickHouseTelemetryQueryService.listServices(...)` with `compareDayBefore` and added `getServiceTimeSeries(...)` (`24` buckets over the clamped window), installed `uplot`, created `UPlotTimeSeriesChart.tsx`, and enhanced `frontend/src/pages/ServicesPage.tsx`.
- **M3 (Optional Application-Only AppCDS Guidance):** Created `docs/guides/application-only-appcds.md`.
- **M4 (Collector Cold-Start Qualification):** Tested stock `otel/opentelemetry-collector-contrib:0.167.0` inline YAML with `create_schema: false` against an unreachable ClickHouse host to evaluate decoupling schema creation from Collector startup.

---

## 4. Files Created, Modified, and Removed

### Created
- `backend/apm-storage/src/main/java/com/apm/platform/storage/clickhouse/ErrorGroupingHelper.java`
- `backend/apm-server/src/test/java/com/apm/platform/server/ErrorGroupingAndComparisonTest.java`
- `backend/apm-server/src/test/java/com/apm/platform/server/Phase4ErrorsAndComparisonIntegrationTest.java`
- `frontend/src/components/UPlotTimeSeriesChart.tsx`
- `frontend/src/pages/ErrorsPage.tsx`
- `frontend/src/__tests__/Phase4Pages.test.tsx`
- `docs/guides/application-only-appcds.md`
- `docs/roadmap/phase-4/phase-4-report.md`

### Modified
- `backend/apm-storage/src/main/java/com/apm/platform/storage/clickhouse/TelemetryDtos.java`
- `backend/apm-storage/src/main/java/com/apm/platform/storage/clickhouse/ClickHouseTelemetryQueryService.java`
- `backend/apm-control-plane/src/main/java/com/apm/platform/controlplane/api/TelemetryQueryController.java`
- `frontend/package.json` & `frontend/package-lock.json` (added `uplot`)
- `frontend/src/api/client.ts`
- `frontend/src/pages/ServicesPage.tsx`
- `frontend/src/App.tsx`
- `frontend/src/__tests__/TelemetryPages.test.tsx`
- `docs/roadmap/unified-feature-inventory.md`

### Removed
- None.

---

## 5. Architecture and Dependency Decisions

- **New Dependency (`uplot`):** Added `uplot` to `frontend/package.json` as planned in `unified-feature-inventory.md` for lightweight, canvas-based time-series rendering with Day-before overlay support. No other backend or frontend dependencies were added.
- **No New Database Migrations:** All Phase 4 analytics reuse the existing ClickHouse `otel_traces` table with bounded time ranges (`<= 7d`) and bounded row limits (`LIMIT 500` error spans, `LIMIT 100` groups/services).

---

## 6. Error Grouping and Fingerprinting Design

Implemented in `ErrorGroupingHelper`:
- **Normalization (`normalizeMessage`):** Replaces UUIDs (`<uuid>`), ISO timestamps (`<timestamp>`), 16+ char hex/pointer IDs (`<hex>`), IPv4 addresses (`<ip>`), and standalone integers (`<num>`), collapsing whitespace and bounding length to 240 characters.
- **Deterministic Fingerprint (`computeFingerprint`):** Computes the 16-hex-character SHA-256 prefix of `serviceName | environment | exceptionType | normalizedMessage | culprit`.
- **Missing Attributes:** When `Events.Name` lacks `'exception'`, falls back safely to `HTTP <status>` or `SpanError` for `exceptionType` and `StatusMessage` or `SpanName` for message, with `culpritStatus = UNAVAILABLE`.

---

## 7. Culprit Identification Approach and Limitations

- Parses Java stack frames including Java 9+ module prefixes (`at java.base/java.lang.Thread.run(...)`) and Spring CGLIB/proxy classes.
- Framework/library prefixes (`java.`, `javax.`, `jakarta.`, `sun.`, `jdk.`, `com.sun.`, `org.springframework.`, `org.apache.`, `org.hibernate.`, `org.eclipse.`, `io.netty.`, `io.opentelemetry.`, `io.micrometer.`, `com.zaxxer.`, `ch.qos.logback.`, `com.fasterxml.`, `reactor.`, `kotlin.`, `scala.`) are classified as `libraryFrame = true` and collapsed by default in `ErrorsPage.tsx`.
- **Honest Status Classification:**
  - `IDENTIFIED`: First non-library application frame found.
  - `INFERRED`: Stack trace present, but contains only library/framework frames (top frame shown as inferred).
  - `UNAVAILABLE`: No stack trace frames present in telemetry (`culprit = null`).

---

## 8. Day-Before Comparison Calculations

- For any clamped `[from, to]` window, `listServices(..., compareDayBefore=true)` queries `[from - 24h, to - 24h]` with identical `tenantId`, `environment`, and `search` filters.
- `buildServiceComparison(...)` computes percentage deltas for request count, avg latency, and P95 latency, and percentage-point deltas for failed rate.
- When `previousRequestCount <= 0` (or prior-day latency is `0`), `available = false` (or individual null deltas) is returned without division by zero, and the UI displays `"No prior-day data"`.

---

## 9. Time-Series Implementation

- `getServiceTimeSeries(...)` aggregates ClickHouse `otel_traces` (`SpanKind = 'Server'`) into `24` uniform buckets (`min 5s` bucket size) for `requestCount`, `errorCount`, `errorRate`, `avgLatencyMs`, and `p95LatencyMs`, plus optional `dayBeforePoints` shifted by `+24h` for overlay alignment.
- `UPlotTimeSeriesChart.tsx` wraps `uPlot` with `ResizeObserver`, empty-state handling, and a 2D canvas capability check so Vitest `jsdom` runs cleanly without canvas polyfills while live Chrome renders full `<canvas>` charts.

---

## 10. AppCDS Guidance and Validation

- Documented in `docs/guides/application-only-appcds.md`:
  - Archive generation with `java -XX:ArchiveClassesAtExit=/app/app-cds.jsa -Dspring.context.exit=onRefresh -jar ...` (**without `-javaagent`**).
  - Runtime launch with `-XX:SharedArchiveFile=/app/app-cds.jsa -javaagent:/app/pulsetrace-javaagent.jar`.
  - Validation via `-Xlog:cds=info` / `-Xshare:on`.
  - Explicit prohibition of `-XX:+AllowArchivingWithJavaAgent` in production.

---

## 11. Collector Cold-Start Investigation and Final Disposition

- **Observed Behavior (`otel/opentelemetry-collector-contrib:0.167.0`):**
  - With `create_schema: true` (current config), `clickhouseexporter.Start()` synchronously executes `create database` and **fails fatally** if ClickHouse is unreachable at Collector startup.
  - With `create_schema: false` (tested against `tcp://nonexistent-clickhouse:9000`), `clickhouseexporter@v0.167.0/exporter_traces.go:66` logs `error schema detection failed ("get table columns: ... no such host")` **non-fatally** and starts the Collector pipeline (`Everything is ready. Begin running and processing data.`).
- **Assessment & Final Decision:** Switching to `create_schema: false` avoids the fatal `Start()`, but (a) shifts schema DDL ownership away from `clickhouseexporter` and (b) skips `get table columns` schema detection during `Start()` if ClickHouse is down, risking column-mapping mismatches on recovery. Therefore, PulseTrace **retains `create_schema: true`** with `depends_on: clickhouse: condition: service_healthy` in `infra/docker-compose.yml` and retains the documented operational startup-order requirement (ClickHouse must be healthy before Collector cold-start).

---

## 12. Backend and Frontend Test Results

- **Backend (`cd backend && mvn test package`):** `BUILD SUCCESS` — **19/19 tests passed** (0 failures, 0 errors, 0 skipped), including:
  - `ErrorGroupingAndComparisonTest` (4 unit tests)
  - `Phase4ErrorsAndComparisonIntegrationTest` (1 E2E ClickHouse + MockMvc integration test)
  - All Phase 0–3 tests (`Phase0FoundationTest`, `M1`–`M4`, `SpringBoot4MigrationSmokeTest`, `Phase3OtlpAuthAndClickHouseTest`).
- **Frontend (`cd frontend && npm test && npm run build`):**
  - Vitest: **3 test files, 8/8 tests passed** (`AppConsole.test.tsx`, `TelemetryPages.test.tsx`, `Phase4Pages.test.tsx`), 0 unhandled errors.
  - Production build (`tsc -b && vite build`): **0 TypeScript errors**, built in 6.01s.

---

## 13. Live Integration and Chrome Verification

Verified live at `http://localhost:5173` against `apm-server` (`:8080`) and Dockerized ClickHouse (`:8123`):
- **Service Inventory (`/services`):** Verified Day-before deltas (`+100.0% vs 24h ago`, `+136.0% vs 24h ago`, `+100.0 pts vs 24h ago`) on services with 24h-ago data, `"No prior-day data"` on services without prior-day traffic, and all 3 `uPlot` charts rendering `<canvas>` elements (`477x190` CSS px / `954x380` backing store).
- **Error Investigation (`/errors`):** Verified 3 ClickHouse error groups rendered, clicked into `java.lang.IllegalStateException` (`WorkloadController.appError`), verified `Identified App Frame` culprit highlight, confirmed `51` collapsed library frames expanded on toggling `Show library frames`, and clicked `e46a4b6c4c090268…` to navigate directly to `/traces?traceId=e46a4b6c4c0902684f935082adf158e7`.
- **Network/Console:** Zero post-login HTTP errors (all API calls returned `200`).

---

## 14. Performance Measurements

Measured against local `apm-server` (`8080`) -> ClickHouse (`8123`):
- `GET /api/v1/telemetry/services?compareDayBefore=true`: `0.098s` (`HTTP 200`)
- `GET /api/v1/telemetry/services/timeseries?compareDayBefore=true`: `0.032s` (`HTTP 200`)
- `GET /api/v1/telemetry/errors?limit=20`: `0.023s` (`HTTP 200`)
- `GET /api/v1/telemetry/errors/{fingerprint}`: `0.029s` (`HTTP 200`)

---

## 15. Known Limitations and Qualifications

1. **Collector Cold-Start Dependency on ClickHouse:** Retained qualification from Phase 3 (`create_schema: true` requires ClickHouse to be healthy before `apm-otel-collector` starts; post-startup ClickHouse outages recover via `file_storage`).
2. **Error Grouping Bounded Window Scan:** `loadErrorGroups` aggregates up to `500` most recent error spans in the selected window per query; high-volume production deployments will benefit from Phase 5 ClickHouse rollups/materialized views.
3. **In-Memory Error Status:** Error groups currently represent active ClickHouse telemetry (`OPEN`); persistent resolve/ignore workflow state is not yet stored in PostgreSQL.

---

## 16. Final Disposition

**PASS WITH QUALIFICATIONS** — All Phase 4 milestones (`M1`–`M4`) are implemented, tested, and verified live with no Phase 5+ scope creep and no unauthorized Git/CI/deployment actions.
