# PulseTrace APM — Phase 8R Completion Report
## Security Remediation & Operational Reliability

**Date:** 2026-12-16  
**Branch:** `main`  
**Base Commit:** `b780b9d` (all Phase 5–8 & UI Excellence uncommitted changes preserved)  
**Audit Baseline:** `docs/roadmap/phase-8-hardening-audit/phase-8-hardening-audit-report.md`  
**Disposition:** **PASS — Phase 8R Complete; Ready for Phase 9**

---

## 1. Executive Summary

Phase 8R remediated all eight findings (**F-01** through **F-08**, including both release-blocking CRITICAL findings) identified in the Phase 8 hardening audit without disturbing existing Phase 5–8 or UI Excellence work. All backend Maven modules compile and pass (`33/33` tests in `apm-server`), all frontend Vitest suites and the production Vite build pass (`7/7` files, `22/22` tests), and live Docker verification confirmed both the hardened non-root OpenTelemetry Collector (`10001:10001`, `docker-socket-proxy`) and persistent `filelog` multiline/checkpoint/rotation behavior.

---

## 2. Finding-by-Finding Remediation Matrix

| Finding | Severity | Remediation Summary | Verification Evidence | Status |
|---|---|---|---|---|
| **F-01** | CRITICAL | Split rate limiting into Layer A (`UnauthenticatedIpRateLimitFilter`, bounded Caffeine IP cache, trusted-proxy-only `X-Forwarded-For`) before `ApiKeyAuthenticationFilter`, and Layer B (`Bucket4jRateLimitFilter`, bounded `Cache<UUID, Bucket>` keyed by `principal.keyId()`) after authentication. | `Phase8RHardeningRegressionTest` (`f01_*`), `M3SecurityAndApiKeyTest` (`agentEndpointRejectsMissingKeyAndEnforcesRateLimit`) | **RESOLVED** |
| **F-02** | CRITICAL | Removed `/var/run/docker.sock` mount and `user: "0:0"` from `apm-otel-collector`; introduced `docker-socket-proxy` (`tecnativa/docker-socket-proxy:0.3.0`) with `CONTAINERS=1`, `INFO=1`, `PING=1`, `VERSION=1` and all mutations `0`; hardened Collector (`user: "10001:10001"`, `read_only: true`, `cap_drop: [ALL]`, `no-new-privileges:true`). | Live Docker `inspect` + `curlimages/curl:8.11.0` allow/deny test (`GET /containers/json -> 200`, `GET /info -> 200`, all `POST`/`DELETE` mutations `-> 403`) | **RESOLVED** |
| **F-03** | HIGH | Standardized single-tenant identity enforcement across `RumController`, `InfraController`, `LogController`, and `AuditService.DEFAULT_TENANT_ID`; `RumController.ingest` explicitly rejects non-default tenant principals (`403 TENANT_MISMATCH`). | `RumController.java`, `Phase8InfraLogsRumIntegrationTest`, `Phase8RHardeningRegressionTest` | **RESOLVED** |
| **F-04** | HIGH | Bound RUM `appName` to `ApplicationEntity.getServiceName()` via `ApplicationRepository.findByIdAndTenantId(principal.applicationId(), principal.tenantId())`; rejected missing/archived apps (`403 APPLICATION_INACTIVE_OR_MISSING`); ignored client `batch.appName()`. | `Phase8RHardeningRegressionTest` (`f04_and_f06_*`), `Phase8InfraLogsRumIntegrationTest` | **RESOLVED** |
| **F-05** | HIGH | Added `storage: file_storage` persistent checkpoints, Java exception `multiline.line_start_pattern`, and dual ISO-8601 `time_parser` operators (milliseconds + seconds with `on_error: send`) to `filelog` in `otel-collector.yaml`. | Live Docker test against `apm_telemetry.otel_logs`: multiline grouping, `docker restart apm-otel-collector` zero-duplicate checkpointing, append + truncate/rotate | **RESOLVED** |
| **F-06** | MEDIUM | Enforced `MAX_BATCH_EVENTS = 50`, `MAX_BATCH_BYTES = 262_144`, strict non-negative upper bounds (`LCP/INP/FCP/TTFB/domLoadMs <= 300_000`, `CLS <= 100`), strengthened PII scrubbing (email, JWT, bearer, secret/token key-values), and explicit non-wildcard CORS allowlist (`apm.cors.allowed-origins`). | `Phase8RHardeningRegressionTest` (`f04_and_f06_*`) | **RESOLVED** |
| **F-07** | MEDIUM | Replaced raw cumulative `max()` counter queries with per-minute non-negative delta aggregation (`computeNonNegativeCounterDeltas`, reset-safe) for `system.disk.io`, `system.network.io`, `system.network.errors`, and container `rx_bytes`/`tx_bytes`/`dropped`; changed `HostSummaryDto.processCount` to nullable `Long` returning `null` when absent; added Docker Desktop Linux VM scope banner & tag in `InfrastructurePage.tsx`. | `Phase8RHardeningRegressionTest` (`f07_*`), `Phase8Pages.test.tsx` (`Unavailable` & `Host Telemetry Scope`) | **RESOLVED** |
| **F-08** | LOW | Verified live ClickHouse TTLs (`rum_events` = 14 days, `rum_vitals_1m` = 30 days) and added sample-count confidence tags (`Low sample (n < 30)`, `Moderate (30-99)`, `Stable (>= 100)`) and retention banner on `RumPage.tsx`. | Live `system.tables` query + `Phase8Pages.test.tsx` (`Low sample (n=12 < 30)`, `Stable (n=400)`) | **RESOLVED** |

---

## 3. F-01 — Pre-Authentication Rate-Limit Bucket Exhaustion & Heap DoS

- **Root Cause:** `Bucket4jRateLimitFilter` previously ran before `ApiKeyAuthenticationFilter` and allocated unbounded `ConcurrentHashMap<String, Bucket>` entries keyed by the first 11 characters of client-supplied `X-APM-API-Key` headers.
- **Remediation:**
  - Added [`UnauthenticatedIpRateLimitFilter.java`](file:///Users/shivam/Desktop/APM_Tool/backend/apm-control-plane/src/main/java/com/apm/platform/controlplane/security/UnauthenticatedIpRateLimitFilter.java) using a bounded Caffeine `Cache<String, Bucket>` (`maximumSize`, `expireAfterAccess`), strict IP literal validation, and `X-Forwarded-For` parsing honored **only** when `remoteAddr` is in `apm.ratelimit.trusted-proxies`. Exceeding the IP limit returns `429 IP_RATE_LIMIT_EXCEEDED`.
  - Refactored [`Bucket4jRateLimitFilter.java`](file:///Users/shivam/Desktop/APM_Tool/backend/apm-control-plane/src/main/java/com/apm/platform/controlplane/security/Bucket4jRateLimitFilter.java) to execute **after** `ApiKeyAuthenticationFilter` and key a bounded Caffeine `Cache<UUID, Bucket>` strictly on `principal.keyId()`. Unauthenticated requests never allocate post-auth buckets.
  - Updated [`SecurityConfig.java`](file:///Users/shivam/Desktop/APM_Tool/backend/apm-control-plane/src/main/java/com/apm/platform/controlplane/security/SecurityConfig.java) filter ordering: `UnauthenticatedIpRateLimitFilter` -> `ApiKeyAuthenticationFilter` -> `Bucket4jRateLimitFilter`.
- **Verification:** `Phase8RHardeningRegressionTest` verified 0 post-auth bucket allocations during random-header floods, bounded Caffeine eviction at `maximumSize`, TTL expiration via fake `Ticker`, untrusted `X-Forwarded-For` rejection, and `keyId()` isolation across keys sharing a prefix. `M3SecurityAndApiKeyTest` was updated to test rate limiting with a valid registered API key (`429 RATE_LIMIT_EXCEEDED` on the 51st request).

---

## 4. F-02 — Root Collector & Docker Socket Proxy Hardening

- **Remediation:**
  - Updated [`docker-compose.yml`](file:///Users/shivam/Desktop/APM_Tool/infra/docker-compose.yml):
    - Added `docker-socket-proxy` (`tecnativa/docker-socket-proxy:0.3.0`) with `CONTAINERS=1`, `INFO=1`, `PING=1`, `VERSION=1` and all mutation/exec/network/volume/secret flags set to `0`, `cap_drop: [ALL]`, `no-new-privileges:true`, `tmpfs: [/run, /tmp, /var/lib/haproxy]`.
    - Removed `/var/run/docker.sock` and `user: "0:0"` from `otel-collector`; configured `user: "10001:10001"`, `read_only: true`, `tmpfs: [/tmp]`, `cap_drop: [ALL]`, `no-new-privileges:true`.
  - Updated [`otel-collector.yaml`](file:///Users/shivam/Desktop/APM_Tool/infra/otel-collector/otel-collector.yaml): `docker_stats.endpoint: tcp://docker-socket-proxy:2375`.
- **Live Docker Verification:**
  - `docker inspect apm-otel-collector`: `User=10001:10001`, `CapDrop=[ALL]`, `SecurityOpt=[no-new-privileges:true]`, `ReadonlyRootfs=true`, zero `/var/run/docker.sock` mount.
  - `curlimages/curl:8.11.0` on `infra_default` network against `http://docker-socket-proxy:2375`:
    - `GET /containers/json -> 200`
    - `GET /info -> 200`
    - `POST /containers/create -> 403`
    - `POST /containers/apm-clickhouse/exec -> 403`
    - `POST /containers/apm-clickhouse/stop -> 403`
    - `DELETE /volumes/test -> 403`
    - `POST /networks/create -> 403`

---

## 5. F-03 & F-04 — Tenant Identity Consistency & RUM App Identity Binding

- **F-03:** PulseTrace operates in a documented single-tenant deployment model (`AuditService.DEFAULT_TENANT_ID = 00000000-0000-0000-0000-000000000001`) across `InfraController`, `LogController`, and `RumController` read endpoints. [`RumController.java`](file:///Users/shivam/Desktop/APM_Tool/backend/apm-control-plane/src/main/java/com/apm/platform/controlplane/api/RumController.java) now enforces `AuditService.DEFAULT_TENANT_ID.equals(principal.tenantId())` on ingestion (`403 TENANT_MISMATCH` otherwise).
- **F-04:** `RumController.ingest` now resolves the authoritative `ApplicationEntity` from `ApplicationRepository.findByIdAndTenantId(principal.applicationId(), principal.tenantId())`, rejects missing or non-`ACTIVE` (archived) applications with `403 APPLICATION_INACTIVE_OR_MISSING`, and passes `app.getServiceName()` to [`ClickHouseRumService.java`](file:///Users/shivam/Desktop/APM_Tool/backend/apm-storage/src/main/java/com/apm/platform/storage/clickhouse/ClickHouseRumService.java), ignoring any client-supplied `batch.appName()`.

---

## 6. F-05 — Persistent `filelog` Checkpoints, Multiline Parsing & Timestamp Precision

- **Remediation:** Updated `filelog` in [`otel-collector.yaml`](file:///Users/shivam/Desktop/APM_Tool/infra/otel-collector/otel-collector.yaml) with:
  - `storage: file_storage` (persisted in bbolt volume owned by `10001:10001`).
  - `multiline.line_start_pattern: '^(\d{4}-\d{2}-\d{2}[T ]\d{2}:\d{2}:\d{2}|\s*\{)'` to group Java exception stack frames with their originating log line while keeping independent exceptions separate.
  - Separate `time_parser` operators for millisecond (`%Y-%m-%dT%H:%M:%S.%LZ`) and second (`%Y-%m-%dT%H:%M:%SZ`) ISO-8601 timestamps with `on_error: send`.
- **Live Verification:** Tested against `apm_telemetry.otel_logs` with second-precision, millisecond-precision, multiline Java exceptions (`phase8r-exc1`, `phase8r-exc2`), `docker restart apm-otel-collector` (count remained unchanged at `10`, confirming zero duplicate re-ingestion), append (`10 -> 11`), and truncate/rotate (`11 -> 12`), followed by fixture cleanup.

---

## 7. F-06 — RUM Payload Limits, Validation, PII Scrubbing & CORS

- **Remediation:**
  - Enforced `MAX_BATCH_EVENTS = 50`, `MAX_BATCH_BYTES = 262_144` (256 KiB), and strict bounds (`0 <= val <= 300_000` for `LCP`/`INP`/`FCP`/`TTFB`/`domLoadMs`, `0 <= CLS <= 100`) in [`ClickHouseRumService.java`](file:///Users/shivam/Desktop/APM_Tool/backend/apm-storage/src/main/java/com/apm/platform/storage/clickhouse/ClickHouseRumService.java).
  - Strengthened `scrubSensitiveText` to redact Bearer tokens, JWTs (`eyJ...`), email addresses, and sensitive key-value/query parameters (`password`, `passwd`, `pwd`, `secret`, `token`, `api_key`, `access_token`, `authorization`, `session_id`).
  - Configured explicit non-wildcard CORS allowlist via `apm.cors.allowed-origins` in [`SecurityConfig.java`](file:///Users/shivam/Desktop/APM_Tool/backend/apm-control-plane/src/main/java/com/apm/platform/controlplane/security/SecurityConfig.java).

---

## 8. F-07 & F-08 — Infrastructure Counter Aggregation, Host Scope & RUM Retention/Sample Indicators

- **F-07:**
  - Added reset-safe `computeNonNegativeCounterDeltas` and `computeNonNegativeCounterDeltaTotal` in [`ClickHouseInfraQueryService.java`](file:///Users/shivam/Desktop/APM_Tool/backend/apm-storage/src/main/java/com/apm/platform/storage/clickhouse/ClickHouseInfraQueryService.java) for `system.disk.io`, `system.network.io`, `system.network.errors`, and container `rx_bytes`/`tx_bytes`/`dropped`.
  - Changed `HostSummaryDto.processCount` to nullable `Long` in [`Phase8Dtos.java`](file:///Users/shivam/Desktop/APM_Tool/backend/apm-storage/src/main/java/com/apm/platform/storage/clickhouse/Phase8Dtos.java) and `client.ts`, returning `null` when `system.processes.count` has zero samples and rendering `<Tag>Unavailable</Tag>` in [`InfrastructurePage.tsx`](file:///Users/shivam/Desktop/APM_Tool/frontend/src/pages/InfrastructurePage.tsx).
  - Added Docker Desktop Linux VM host scope alert and `Docker Desktop Linux VM` host tag in `InfrastructurePage.tsx`, and clarified `Disk / Net I/O (Window Delta)`.
- **F-08:**
  - Verified live ClickHouse `system.tables` TTLs: `apm_telemetry.rum_events` = `TTL toDateTime(timestamp) + toIntervalDay(14)` (14 days); `apm_telemetry.rum_vitals_1m` = `TTL bucket_1m + toIntervalDay(30)` (30 days).
  - Added retention header note and per-vital sample-count confidence tags (`Low sample (n < 30)`, `Moderate (30–99)`, `Stable (>= 100)`) in [`RumPage.tsx`](file:///Users/shivam/Desktop/APM_Tool/frontend/src/pages/RumPage.tsx).

---

## 9. Automated Test & Build Verification

- **Backend (`JAVA_HOME=$(/usr/libexec/java_home -v 21) POSTGRES_PORT=5433 mvn test package` with `infra/.env`):**
  - `apm-shared`, `apm-storage`, `apm-control-plane`, `apm-telemetry-ingestion`, `apm-server`: **BUILD SUCCESS**
  - `apm-server` Surefire suite: **`Tests run: 33, Failures: 0, Errors: 0, Skipped: 0`** (includes 4 regression tests in `Phase8RHardeningRegressionTest` and updated `M3SecurityAndApiKeyTest` & `Phase8InfraLogsRumIntegrationTest`).
- **Frontend (`npx vitest run --no-file-parallelism --testTimeout=15000 && npm run build`):**
  - Vitest: **`Test Files 7 passed (7), Tests 22 passed (22)`** (including updated F-07 and F-08 assertions in `Phase8Pages.test.tsx`).
  - Production build (`tsc -b && vite build`): **PASSED** (`dist/` generated cleanly in `8.73s`).

---

## 10. Phase 9 Readiness Decision

All 8 audit findings (F-01 through F-08) are resolved and verified with automated regression tests and live Docker/ClickHouse evidence. Existing Phase 5–8 and UI Excellence work remains intact, and no Git commits or pushes were performed. **Phase 8R is COMPLETE and PulseTrace APM is READY for Phase 9.**
