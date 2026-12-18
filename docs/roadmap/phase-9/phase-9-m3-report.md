# PulseTrace APM — Phase 9 Milestone 3 (P9-M3) Report
## Isolated Synthetic Monitoring & Alerting Integration

**Date:** 2026-12-16  
**Branch / Base Commit:** `main` @ `b780b9d`  
**Disposition:** **PASS — Phase 9 Complete**

---

## 1. Objective & Scope

P9-M3 implemented **Isolated Synthetic Monitoring** (HTTP/API and Playwright Chromium browser checks) in a dedicated, non-root, resource-bounded container (`apm-synthetic-runner`), backed by PostgreSQL metadata (`V6__phase9_synthetics.sql`), ClickHouse telemetry (`006_phase9_synthetics.sql`), defense-in-depth SSRF protection, Phase 7 alerting integration (`SYNTHETIC_FAILURE_RATE`, `SYNTHETIC_P95_LATENCY_MS`), and the `/synthetics` UI (`SyntheticsPage.tsx`).

---

## 2. Architecture Decisions & Isolation

- **Isolated `apm-synthetic-runner` (`synthetic-runner/`):**
  - Runs Node.js + Playwright Chromium (`mcr.microsoft.com/playwright:v1.50.0-noble`) in a separate Docker service (`user: pwuser`, `read_only: true`, `tmpfs: [/tmp]`, `cap_drop: [ALL]`, `no-new-privileges:true`, `mem_limit: 512m`), completely isolated from the Spring Boot Control Plane JVM and with zero PostgreSQL or Docker socket access.
  - Communicates over an authenticated internal HTTP endpoint (`POST /execute`, `X-PulseTrace-Runner-Token`) with bounded concurrency (`MAX_CONCURRENCY=2`), strict per-run timeout (`<= 30s`), and graceful `SIGTERM` shutdown.
- **Controlled Scheduling:** `SyntheticMonitorService` uses a bounded 2-thread executor, non-overlapping `running_since` locking with `120s` stale-lock recovery, and bounded 1-retry dispatch.

---

## 3. Implemented Components & Schemas

- **PostgreSQL Flyway Migration ([`V6__phase9_synthetics.sql`](file:///Users/shivam/Desktop/APM_Tool/backend/apm-control-plane/src/main/resources/db/migration/V6__phase9_synthetics.sql)):** `synthetic_monitors` table (`id`, `tenant_id`, `name`, `monitor_type`, `target_url`, `http_method`, `headers_encrypted`, `request_body`, `schedule_interval_sec`, `timeout_ms`, `assertions_json jsonb`, `enabled`, `running_since`, `next_run_at`, `last_run_at`, `last_status`, `last_latency_ms`, `last_error`).
- **ClickHouse Migration ([`006_phase9_synthetics.sql`](file:///Users/shivam/Desktop/APM_Tool/infra/clickhouse/migrations/006_phase9_synthetics.sql)):** `apm_telemetry.synthetic_runs` (`MergeTree`, `ORDER BY (tenant_id, monitor_id, timestamp)`, `TTL 30 DAY`).
- **Synthetic Runner (`synthetic-runner/`):** [`package.json`](file:///Users/shivam/Desktop/APM_Tool/synthetic-runner/package.json), [`Dockerfile`](file:///Users/shivam/Desktop/APM_Tool/synthetic-runner/Dockerfile), [`ssrf.mjs`](file:///Users/shivam/Desktop/APM_Tool/synthetic-runner/src/ssrf.mjs), [`runner.mjs`](file:///Users/shivam/Desktop/APM_Tool/synthetic-runner/src/runner.mjs), [`ssrf.test.mjs`](file:///Users/shivam/Desktop/APM_Tool/synthetic-runner/test/ssrf.test.mjs).
- **Backend (`apm-storage` + `apm-control-plane`):**
  - [`SyntheticDtos.java`](file:///Users/shivam/Desktop/APM_Tool/backend/apm-storage/src/main/java/com/apm/platform/storage/clickhouse/SyntheticDtos.java), [`ClickHouseSyntheticService.java`](file:///Users/shivam/Desktop/APM_Tool/backend/apm-storage/src/main/java/com/apm/platform/storage/clickhouse/ClickHouseSyntheticService.java)
  - [`ClickHouseAlertQueryService.java`](file:///Users/shivam/Desktop/APM_Tool/backend/apm-storage/src/main/java/com/apm/platform/storage/clickhouse/ClickHouseAlertQueryService.java): added `SYNTHETIC_FAILURE_RATE` and `SYNTHETIC_P95_LATENCY_MS` using `parseDateTime64BestEffort(..., 3)`
  - [`SyntheticMonitorEntity.java`](file:///Users/shivam/Desktop/APM_Tool/backend/apm-control-plane/src/main/java/com/apm/platform/controlplane/domain/SyntheticMonitorEntity.java), [`SyntheticMonitorRepository.java`](file:///Users/shivam/Desktop/APM_Tool/backend/apm-control-plane/src/main/java/com/apm/platform/controlplane/repository/SyntheticMonitorRepository.java), [`SyntheticControlDtos.java`](file:///Users/shivam/Desktop/APM_Tool/backend/apm-control-plane/src/main/java/com/apm/platform/controlplane/api/dto/SyntheticControlDtos.java), [`SyntheticUrlValidator.java`](file:///Users/shivam/Desktop/APM_Tool/backend/apm-control-plane/src/main/java/com/apm/platform/controlplane/service/SyntheticUrlValidator.java), [`SyntheticMonitorService.java`](file:///Users/shivam/Desktop/APM_Tool/backend/apm-control-plane/src/main/java/com/apm/platform/controlplane/service/SyntheticMonitorService.java), [`SyntheticsController.java`](file:///Users/shivam/Desktop/APM_Tool/backend/apm-control-plane/src/main/java/com/apm/platform/controlplane/api/SyntheticsController.java)
- **Frontend:** [`SyntheticsPage.tsx`](file:///Users/shivam/Desktop/APM_Tool/frontend/src/pages/SyntheticsPage.tsx) (`/synthetics`), wired in [`client.ts`](file:///Users/shivam/Desktop/APM_Tool/frontend/src/api/client.ts), [`App.tsx`](file:///Users/shivam/Desktop/APM_Tool/frontend/src/App.tsx), and [`AppShell.tsx`](file:///Users/shivam/Desktop/APM_Tool/frontend/src/components/AppShell.tsx).

---

## 4. Security & SSRF Defense-in-Depth

- **Control-Plane & Runner Dual Validation:** `SyntheticUrlValidator` (Java) and `ssrf.mjs` (Node.js) both reject non-HTTP(S) schemes, embedded credentials, loopback (`127.0.0.0/8`, `::1`), link-local / cloud metadata (`169.254.169.254`, `fe80::/10`, `metadata.google.internal`), RFC1918 private ranges, IPv6 ULA (`fc00::/7`), IPv4-mapped IPv6 (`::ffff:127.0.0.1`), and mixed public/private DNS resolutions.
- **Redirect & Browser Subresource Protection:** HTTP checks use `redirect: 'manual'` (max 5 hops) re-validating every `Location` target; Playwright browser checks intercept every request via `page.route('**/*', ...)` to validate top-level navigation, redirects, fetch/XHR, frames, and subresources.
- **Encrypted Headers:** Custom monitor headers are encrypted at rest with AES-256-GCM (`NotificationSecretCrypto`) and never returned in API responses.
- **Explicit Dev Allowlist:** `SYNTHETIC_DEV_ALLOWLIST` permits only exact `host:port` entries (never wildcard private-network bypasses).

---

## 5. Automated Tests & Live Verification Evidence

- **Synthetic Runner SSRF Unit Tests (`node --test test/ssrf.test.mjs`):** `1/1` suite passed (`153.8ms`).
- **Backend (`mvn test package` with Java 21, `POSTGRES_PORT=5433`, `infra/.env`):**
  - **`Tests run: 39, Failures: 0, Errors: 0, Skipped: 0`** (`BUILD SUCCESS`), including [`Phase9M3SyntheticsTest.java`](file:///Users/shivam/Desktop/APM_Tool/backend/apm-server/src/test/java/com/apm/platform/server/Phase9M3SyntheticsTest.java) (SSRF rejection, encrypted headers, `synthetic_runs` persistence, Phase 7 `SYNTHETIC_FAILURE_RATE` alert `FIRING`).
- **Frontend (`npx vitest run --no-file-parallelism --testTimeout=15000 && npm run build`):**
  - **`Test Files 10 passed (10), Tests 26 passed (26)`** (including [`Phase9M3Pages.test.tsx`](file:///Users/shivam/Desktop/APM_Tool/frontend/src/__tests__/Phase9M3Pages.test.tsx)).
  - Production build (`tsc -b && vite build`) succeeded in `11.63s` (`SyntheticsPage` chunk `6.95 kB` / `2.62 kB` gzip; main `index` chunk `107.47 kB` / `35.22 kB` gzip).
- **Live Docker Verification (`apm-synthetic-runner`):**
  - `docker inspect`: `User=pwuser CapDrop=[ALL] SecurityOpt=[no-new-privileges:true] ReadonlyRootfs=true Mem=536870912`.
  - `/health`: `{"status":"UP","activeRuns":0,"maxConcurrency":2}`.
  - Live `HTTP` check (`https://example.com`): `status=PASS`, `httpStatus=200`, `latencyMs=119.18`.
  - Live `BROWSER` check (`https://httpbin.org/html`, `expectedSelector="h1"`, `expectedText="Herman Melville"`): `status=PASS`, `httpStatus=200`, `latencyMs=749.34`.
  - Live `BROWSER` SSRF check (`http://169.254.169.254/latest/meta-data`): `status=FAIL`, `failureCategory=SSRF_OR_NETWORK` (`Forbidden IP address: 169.254.169.254`).

---

## 6. Final Phase 9 Disposition

- **P9-M1:** PASS ([`phase-9-m1-report.md`](file:///Users/shivam/Desktop/APM_Tool/docs/roadmap/phase-9/phase-9-m1-report.md))
- **P9-M2:** PASS ([`phase-9-m2-report.md`](file:///Users/shivam/Desktop/APM_Tool/docs/roadmap/phase-9/phase-9-m2-report.md))
- **P9-M3:** PASS ([`phase-9-m3-report.md`](file:///Users/shivam/Desktop/APM_Tool/docs/roadmap/phase-9/phase-9-m3-report.md))
- **Unified Feature Inventory:** Reconciled in [`unified-feature-inventory.md`](file:///Users/shivam/Desktop/APM_Tool/docs/roadmap/unified-feature-inventory.md)
- **Overall Disposition:** **`PASS — Phase 9 Complete`**
