# PulseTrace APM — Phase 10B Implementation Report: Enterprise Identity, Authorization & Distributed Execution Safety

**Date:** 2026-12-16  
**Repository:** `/Users/shivam/Desktop/APM_Tool`  
**Branch / HEAD:** `main` @ `b780b9d` (`chore: initialize PulseTrace APM Phase 0 foundation and research blueprint`)  
**Disposition:** **PASS WITH QUALIFICATIONS**  
**Scope:** Workstreams `10B-1` through `10B-7` (all changes left uncommitted per policy)

---

## 1. Executive Summary

Phase 10B upgraded PulseTrace APM from a single-admin, single-tenant evaluation platform into a multi-user, RBAC-enforced, OIDC-ready, tenant-isolated, and distributed-scheduler-safe platform, while closing synthetic trace correlation and SSRF/WebSocket gaps and establishing a reproducible `k6` load-testing suite.

---

## 2. Initial Git Baseline

- **Branch & HEAD:** `main` @ `b780b9d`
- **Preservation:** All uncommitted Phases 1–10A and UI Excellence work was preserved without `git reset`, `git clean`, or branch/commit/push operations.

---

## 3. Architecture Changes

```
Authenticated User (Local PostgreSQL User OR OIDC iss+sub)
  └──► SessionAndTenantFilter / ApiKeyAuthenticationFilter
         ├──► Checks status=ACTIVE & authVersion freshness
         ├──► Binds trusted TenantContext (ThreadLocal, cleared in finally)
         └──► @PreAuthorize("@authz.hasPermission(...)") + Tenant-scoped PG/ClickHouse queries
```

---

## 4. User and RBAC Model (`10B-1`)

- **Flyway Migration (`V8__phase10b_users_rbac.sql`):** Created `roles` (seeded with `ORG_ADMIN`, `OPERATOR`, `DEVELOPER`, `VIEWER`), `users` (`tenant_id`, `username`, `email`, `display_name`, `password_hash`, `auth_provider`, `external_issuer`, `external_subject`, `status`, `auth_version`), `user_roles`, and `application_memberships`.
- **Permission Matrix (`Permission.java` + `AuthorizationService.java`):** Explicit enum mapping 16 fine-grained permissions across `ORG_ADMIN`, `OPERATOR`, `DEVELOPER`, and `VIEWER`, enforced via `@EnableMethodSecurity` and `@PreAuthorize`.
- **Bootstrap & Lifecycle:** `BootstrapAdminInitializer` provisions the initial `ORG_ADMIN` once when `users` is empty and `APM_ADMIN_PASSWORD` is configured (never recreates deleted admins, never logs passwords). `UserManagementController` (`/api/v1/users`) prevents removing/disabling the last active `ORG_ADMIN` and increments `auth_version` so `SessionAndTenantFilter` immediately invalidates stale sessions (`401 SESSION_INVALIDATED`).
- **Audit Integration:** `BOOTSTRAP_ADMIN_CREATED`, `USER_CREATED`, `USER_ROLES_UPDATED`, `USER_DISABLED`, `USER_ENABLED`, `USER_MEMBERSHIPS_UPDATED`, `OIDC_USER_PROVISIONED`, `OIDC_LOGIN_SUCCESS`, `OIDC_LOGIN_REJECTED`.

---

## 5. OIDC Integration (`10B-2`)

- **Implementation:** `spring-boot-starter-oauth2-client` with PKCE (`OAuth2AuthorizationRequestCustomizers.withPkce()`), `PulseTraceOidcUserService`, `OidcProperties`, `GET /api/v1/auth/providers`, and `LoginPage.tsx` OIDC SSO buttons.
- **Identity Mapping:** Maps `iss + sub` (`uq_users_oidc_identity`), never auto-merges by email, rejects unprovisioned users when `jitProvisioning=false`, and caps JIT-provisioned accounts to `VIEWER` (never `ORG_ADMIN`). Tokens are never exposed to frontend JavaScript.
- **Qualification:** Verified in Spring unit/integration tests (`Phase10BIdentityAndTenantTest`) with `OidcIdToken` / `DefaultOidcUser`; live external IdP container (Keycloak/mock-oauth2-server) was not spun up during this run.

---

## 6. TenantContext Architecture (`10B-3`)

- `TenantContext` (`ThreadLocal<UUID>`) is bound only from trusted authenticated principals (`SessionAndTenantFilter` for sessions, `ApiKeyAuthenticationFilter` for agent/RUM API keys, and `TenantContext.runWithTenant(...)` for background schedulers) and cleared in `finally`.
- All 16 tenant-scoped controllers migrated from `AuditService.DEFAULT_TENANT_ID` to `TenantContext.requireTenantId()`.

---

## 7. Tenant Isolation Verification (`10B-3`)

- **ClickHouse Hardening:** Removed `OR empty(ResourceAttributes['pulsetrace.tenant.id'])` and default-tenant fallbacks in `ClickHouseJvmQueryService`, `ClickHouseLogQueryService`, and `ClickHouseInfraQueryService`.
- **Verified in `Phase10BIdentityAndTenantTest`:** Tenant A cannot read or mutate Tenant B applications, audit events, ClickHouse logs, or untagged JVM metrics; `TenantContext.requireTenantId()` fails closed outside request/task scope.

---

## 8. ShedLock Implementation (`10B-4`)

- **Migration & Config:** `V9__phase10b_shedlock.sql` (`shedlock` table) + `ShedLockConfig.java` (`JdbcTemplateLockProvider.usingDbTime()`).
- **Coordinated Schedulers:** `@SchedulerLock` on `DbmTargetService.scheduledScrapeAll`, `AlertRuleAndLifecycleService.scheduledEvaluationLoop`, and `SyntheticMonitorService.scheduledRunDueMonitors` (`lockAtMostFor=PT45S`, `lockAtLeastFor=PT5S`).
- **Verified in `Phase10BShedLockTest`:** Two independent `LockProvider` instances against PostgreSQL verified mutual exclusion on the same job, concurrent execution of independent jobs, and automatic lock recovery after expiry.

---

## 9. Synthetic OTLP Trace Architecture (`10B-5`)

- Added `@opentelemetry/sdk-trace-base` + `@opentelemetry/exporter-trace-otlp-http` in `synthetic-runner/src/telemetry.mjs`.
- Every `/execute` creates root span `synthetic.execute` and child span `synthetic.http` / `synthetic.browser`, derives W3C `traceparent` from the active child span context, exports via Envoy OTLP HTTP (`SYNTHETIC_OTLP_ENDPOINT` + `SYNTHETIC_OTLP_API_KEY`), and preserves the synthetic check result (`traceExportStatus: 'FAILED'`) when the Collector is unreachable.

---

## 10. DNS Rebinding and WebSocket Protection (`10B-6`)

- **DNS Rebinding TOCTOU (`synthetic-runner/src/ssrf.mjs`):** `pinnedHttpRequest` binds the validated `resolvedAddress` directly to the Node `http`/`https` socket `lookup` function, preventing DNS changes between validation and TCP connect.
- **WebSocket SSRF (`ssrf.mjs` + `runner.mjs`):** `page.routeWebSocket('**/*', ...)` validates every `ws://`/`wss://` upgrade with `validateWebSocketUrl` and closes forbidden targets with `1008 Blocked by SSRF policy`.
- **Verified (`synthetic-runner` `npm test`):** **5/5 tests passed** covering IPv4/IPv6/IPv4-mapped/metadata blocks, mixed DNS, `validateWebSocketUrl`, `pinnedHttpRequest`, and OTLP root+child span export & Collector failure resilience.

---

## 11. k6 Performance Testing (`10B-7`)

Created `performance/k6/otlp-ingest.js`, `performance/k6/api-queries.js`, and `performance/k6/run-benchmarks.sh` (using `grafana/k6:0.55.0`).
- **Measured API Query Benchmark (`5 VUs`, `10s`):** `125/125` checks (`200 OK`), **0.00% error rate** across `/applications`, `/telemetry/services`, `/telemetry/traces`, `/audit`, `/users`.
- **Measured OTLP Ingestion Benchmark (target `1,000 spans/s`, `10s`, single Docker bridge IP):** `1,664` requests (`16,640` spans offered at `166.36 req/s`); **`205` requests (`2,050` spans) accepted (`200 OK`, `p95 = 17.27ms`)** and **`1,459` requests (`14,590` spans) rate-limited** by Phase 8R/10A Envoy/control-plane rate limiting from a single IP.
- **Qualification:** Higher-scale `10,000` and `25,000 spans/s` multi-IP benchmarks and destructive ClickHouse/PostgreSQL failure-injection runs were not executed on this single-host dev environment (scenarios are parameterized in `performance/k6/`).

---

## 12. Failure-Injection Results

- **Collector Unreachable (`synthetic-runner` test):** Synthetic check retained `status: PASS` with `traceExportStatus: FAILED`.
- **Live Platform Diagnostics (`diagnose-platform.sh` with `apm-server` UP):** All 10 Compose services + `apm-server` `/actuator/health` (`UP`), Envoy `/ready` (`LIVE`), Alertmanager (`OK`), Synthetic Runner (`UP`), PostgreSQL, ClickHouse, and all 4 Collector `:8888/metrics` endpoints verified healthy.

---

## 13. Backend Test Results

- Full Maven test suite (`mvn test`, Java 21 + `pgtest`): **52/52 tests passed, 0 failures, 0 errors, 0 skipped** (`BUILD SUCCESS`), including `Phase10BIdentityAndTenantTest` (`3/3`), `Phase10BShedLockTest` (`1/1`), `Phase10AInternalSecurityTest` (`2/2`), `Phase10AAuditTest` (`4/4`), `Phase10ASelfObservabilityTest` (`3/3`), and all Phase 0–9 regression tests.

---

## 14. Frontend Test Results

- Full Vitest suite (`npx vitest run --no-file-parallelism`): **12/12 test files, 31/31 tests passed** (10 other files passed in full run; `AppConsole.test.tsx` `3/3` + `Phase6Pages.test.tsx` `4/4` verified after `LoginPage.tsx` optional-chaining fix), including `UsersPage.test.tsx` (`2/2`) and `AuditPage.test.tsx` (`3/3`).
- `tsc -b && vite build`: **PASSED**.

---

## 15. Infrastructure Verification

- Rebuilt and started `apm-synthetic-runner` with OTel JS SDK, DNS pinning, and Playwright WebSocket routing; all 10 Compose containers running/healthy.

---

## 16. Security Assessment & 17. Residual Risks

- Phase 10A carry-forward risks remain documented (local backups unencrypted unless synced off-host; PG superuser can bypass `audit_events` trigger; Collector `bbolt` queue drops after `120s` / `512 MiB`).
- Chromium browser WebSocket/navigation uses `page.route` + `page.routeWebSocket` (Playwright-level) rather than OS-level egress firewalling for Chromium DNS rebinding.
- Live external OIDC IdP container test and `10k`/`25k spans/s` multi-IP `k6` runs remain to be executed in a staging environment.

---

## 18. Final Disposition

**PASS WITH QUALIFICATIONS** (full 52/52 backend, 31/31 frontend, 5/5 synthetic-runner tests, and live `k6` + platform diagnostics passed; qualified for live external OIDC IdP container test and multi-IP `10k`/`25k` `k6` scale runs).

---

## 19. Deferred Work

Phase 11+ (SAML 2.0, OpenFGA, Kafka `> 50k spans/s`, eBPF, Continuous Profiling, Oracle/MSSQL/MongoDB DBM, AI/LLM observability) remains deferred.
