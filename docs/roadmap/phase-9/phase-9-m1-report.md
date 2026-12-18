# PulseTrace APM — Phase 9 Milestone 1 (P9-M1) Report
## Platform Hardening, First-Class JVM Diagnostics UI & Polyglot OTel Onboarding

**Date:** 2026-12-16  
**Branch / Base Commit:** `main` @ `b780b9d`  
**Disposition:** **PASS — P9-M1 Exit Criteria Met; Proceeding to P9-M2**

---

## 1. Objective & Scope

P9-M1 completed PulseTrace's fourth first-class observability pillar (**JVM & Pool Diagnostics** at `/jvm`), delivered copy-paste-ready **Polyglot OpenTelemetry Onboarding** (`Java`, `Node.js`, `Python`, `Go`, `.NET`, `Browser RUM`), hardened both Tier-2 tail Collectors (`otel-collector-tail-1`, `otel-collector-tail-2`), and optimized the frontend production bundle via Vite `manualChunks`.

---

## 2. Architecture Decisions & Implemented Components

### 2.1 First-Class JVM & Pool Diagnostics (`/jvm`)
- **Backend (`apm-storage` + `apm-control-plane`):**
  - Created [`JvmDtos.java`](file:///Users/shivam/Desktop/APM_Tool/backend/apm-storage/src/main/java/com/apm/platform/storage/clickhouse/JvmDtos.java) and [`ClickHouseJvmQueryService.java`](file:///Users/shivam/Desktop/APM_Tool/backend/apm-storage/src/main/java/com/apm/platform/storage/clickhouse/ClickHouseJvmQueryService.java) querying `otel_metrics_sum`, `otel_metrics_gauge`, and `otel_metrics_histogram` with `AuditService.DEFAULT_TENANT_ID` tenant isolation and `<= 7d` window clamping.
  - Unavailable metrics (e.g., HikariCP when no pool telemetry is present) return `null` rather than fabricated zeros.
  - Created [`JvmController.java`](file:///Users/shivam/Desktop/APM_Tool/backend/apm-control-plane/src/main/java/com/apm/platform/controlplane/api/JvmController.java) exposing `GET /api/v1/jvm/services` and `GET /api/v1/jvm/overview`.
- **Frontend:**
  - Added JVM DTOs and API methods in [`client.ts`](file:///Users/shivam/Desktop/APM_Tool/frontend/src/api/client.ts).
  - Created [`JvmDiagnosticsPage.tsx`](file:///Users/shivam/Desktop/APM_Tool/frontend/src/pages/JvmDiagnosticsPage.tsx) covering **JVM Memory**, **Garbage Collection**, **Threads & Process CPU**, **HikariCP Connection Pool**, and **Tomcat Thread Pool** with service/environment/time-range selectors and `uPlot` charts.
  - Replaced `UpcomingSectionPage` at `/jvm` in [`App.tsx`](file:///Users/shivam/Desktop/APM_Tool/frontend/src/App.tsx) with lazy-loaded `JvmDiagnosticsPage`.

### 2.2 Polyglot OpenTelemetry Onboarding
- Created [`PolyglotOnboardingPanel.tsx`](file:///Users/shivam/Desktop/APM_Tool/frontend/src/components/PolyglotOnboardingPanel.tsx) and integrated it as the **OTel Onboarding** tab in [`ApplicationDetailPage.tsx`](file:///Users/shivam/Desktop/APM_Tool/frontend/src/pages/ApplicationDetailPage.tsx).
- Provides copyable SDK/auto-instrumentation commands and environment-variable configurations (`OTEL_SERVICE_NAME`, `OTEL_RESOURCE_ATTRIBUTES`, `OTEL_EXPORTER_OTLP_ENDPOINT`, `OTEL_EXPORTER_OTLP_HEADERS=x-apm-api-key=<YOUR_API_KEY>`) for `java`, `nodejs`, `python`, `go`, `.NET`, and `browser` without ever embedding real API keys.
- Added `Browser (RUM)` option to the registration modal in [`ApplicationsPage.tsx`](file:///Users/shivam/Desktop/APM_Tool/frontend/src/pages/ApplicationsPage.tsx) (matching existing `ApplicationDtos` validation).

### 2.3 Tail Collector Hardening
- Updated `otel-collector-tail-1` and `otel-collector-tail-2` in [`docker-compose.yml`](file:///Users/shivam/Desktop/APM_Tool/infra/docker-compose.yml) to match `otel-collector`: `user: "10001:10001"`, `read_only: true`, `tmpfs: [/tmp]`, `cap_drop: [ALL]`, `security_opt: [no-new-privileges:true]`, with persistent `file_storage` volumes owned by `10001:10001`.

### 2.4 Frontend Bundle Optimization
- Configured `build.rollupOptions.output.manualChunks` in [`vite.config.ts`](file:///Users/shivam/Desktop/APM_Tool/frontend/vite.config.ts) (`vendor-react`, `vendor-antd`, `vendor-viz`).
- **Measured Result:** Main entry chunk reduced from **`1,430.07 kB` (`464.21 kB` gzip)** to **`104.98 kB` (`34.78 kB` gzip)** (`-92.7%`, well below the `500 kB` target). `JvmDiagnosticsPage` lazy chunk is `9.07 kB` (`2.79 kB` gzip).

---

## 3. Database / Schema Changes
- None required for P9-M1 (`V1`–`V4` and `001`–`004` unchanged).

---

## 4. Security Considerations
- All 13 Phase 8R invariants preserved.
- Both tail Collectors now run non-root (`10001:10001`) with `read_only: true`, `cap_drop: [ALL]`, and `no-new-privileges:true`.
- Polyglot onboarding snippets use `<YOUR_API_KEY>` placeholders and never log or hardcode credentials.

---

## 5. Automated Tests & Live Verification Evidence

- **Backend (`mvn test package` with Java 21, `POSTGRES_PORT=5433`, `infra/.env`):**
  - **`Tests run: 35, Failures: 0, Errors: 0, Skipped: 0`** (`BUILD SUCCESS` across all 6 modules), including [`Phase9M1JvmAndPolyglotTest.java`](file:///Users/shivam/Desktop/APM_Tool/backend/apm-server/src/test/java/com/apm/platform/server/Phase9M1JvmAndPolyglotTest.java) and all Phase 8R security regression tests.
- **Frontend (`npx vitest run --no-file-parallelism --testTimeout=15000 && npm run build`):**
  - **`Test Files 8 passed (8), Tests 24 passed (24)`**, including [`Phase9M1Pages.test.tsx`](file:///Users/shivam/Desktop/APM_Tool/frontend/src/__tests__/Phase9M1Pages.test.tsx).
  - Production build (`tsc -b && vite build`) succeeded in `8.56s`.
- **Live Docker & E2E Verification:**
  - `docker inspect` confirmed `apm-otel-collector-tail-1` & `apm-otel-collector-tail-2`: `User=10001:10001 CapDrop=[ALL] SecurityOpt=[no-new-privileges:true] ReadonlyRootfs=true`, with clean `file_storage` compaction and queue recovery.
  - **Live Node.js OTLP E2E:** Registered `polyglot-node-e2e` (`language=nodejs`), generated API key, sent an OTLP HTTP/JSON trace (`telemetry.sdk.language=nodejs`) via Envoy `:4318/v1/traces` -> Tier-1 `otel-collector` -> hardened Tier-2 tail Collectors -> ClickHouse `otel_traces` (`HTTP 200`, verified stored row `4dffb690860d31067917f5cccd02764b` with `sdk_lang=nodejs` and `app_id=97f03d64-33a3-462b-8fff-3c0beb091ec8`, then cleaned up).
  - **Live JVM API Check:** `GET /api/v1/jvm/services` returned `[{"serviceName":"apm-sample-app","environments":["prod"]}]`; `GET /api/v1/jvm/overview` returned `sampleCount: 126`, `memoryUtilizationPct: 22.8`, `gcPauseCount: 93`, `gcPauseAvgMs: 4.33`, `liveThreads: 36`, `processCpuUtilizationPct: 5.49`, and `hikariActiveConnections: null`.

---

## 6. Known Limitations & Deferred Items
- `JvmDiagnosticsPage` uses existing `otel_metrics_*` raw tables; 1m JVM rollups are not required at current ingestion volume.
- P9-M2 (Independent DBM) and P9-M3 (Synthetic Monitoring) proceed next.
