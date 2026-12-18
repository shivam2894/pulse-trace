# PulseTrace APM — Phase 10B Qualification Closure Report

**Date:** 2026-12-16  
**Repository:** `/Users/shivam/Desktop/APM_Tool`  
**Branch / HEAD:** `main` @ `b780b9d` (`chore: initialize PulseTrace APM Phase 0 foundation and research blueprint`)  
**Disposition:** **PASS WITH QUALIFICATIONS** *(Core OIDC, k6 ingestion, Docker network isolation, tenant isolation, and ShedLock verified; two documented environmental/deployment qualifications remain)*

---

## 1. Executive Summary

This closure exercise audited, remediated, and verified the five outstanding qualifications from Phase 10B:
1. **Qualification A (Live OIDC Integration — CLOSED):** Verified end-to-end Authorization Code + PKCE (`S256`), `state`/`nonce`/JWKS validation, `iss + sub` mapping, JIT `VIEWER` role cap, zero token leakage, tampered-state rejection, disabled-user session invalidation (`401 SESSION_INVALIDATED`), and logout against a live disposable `ghcr.io/navikt/mock-oauth2-server:2.1.10` container.
2. **Qualification B (k6 Ingestion Capacity & Rate-Limit Fix — CLOSED with Root-Cause Remediation):** Identified and fixed a Spring Boot global servlet filter double-registration bug in `SecurityConfig.java` where `UnauthenticatedIpRateLimitFilter` (`240 rpm`) was auto-registered on `/*` and throttled `/api/v1/internal/auth/otlp/**`. After disabling global auto-registration via `FilterRegistrationBean`, staged `k6` runs achieved **14,416 spans/s** (`100%` `200 OK`, `p95=19.08ms`) at Stage 1, **23,552 spans/s** (`85.92%` `200 OK`, `388` `429`s) at Stage 2, and **11,478 spans/s** (`33.35%` `200 OK`, `2,308` `429`s) at Stage 3 (`internal-auth-rpm=6000`), with **498,650** spans accepted by Collector (`0` refused) and **124,600** traces persisted in ClickHouse (`25.0%` matching `tail_sampling`).
3. **Qualification C (Synthetic Browser Network-Level SSRF Isolation — PARTIAL / DOCUMENTED):** Isolated `apm-synthetic-runner` onto a dedicated `synthetic_egress` Docker bridge network (`envoy` dual-homed), blocking container-network reachability to `apm-postgres`, `apm-clickhouse`, `apm-alertmanager`, and `apm-otel-collector` (`BLOCKED:ENOTFOUND`) while preserving `envoy:4318` and public HTTP/browser checks. Full RFC1918/metadata OS-level egress firewalling for Chromium requires host/Kubernetes `NetworkPolicy` or an egress proxy in production.
4. **Qualification D (Tenant Isolation Coverage — CLOSED):** Verified cross-tenant isolation across Applications, DBM targets, Synthetic monitors, Alert rules, Dashboards, Audit logs, ClickHouse traces/logs/JVM metrics, async `CompletableFuture` boundaries, and exception cleanup (`Phase10BIdentityAndTenantTest` + `Phase10BClosureIsolationAndShedLockTest`).
5. **Qualification E (Background Execution & ShedLock — CLOSED):** Audited all `@Scheduled` tasks (`DbmTargetService`, `AlertRuleAndLifecycleService`, `SyntheticMonitorService`) and verified mutual exclusion, concurrent independent jobs, failure unlock/expiry, and exception-safe `TenantContext` cleanup.

---

## 2. Initial Repository and Runtime Baseline

- **Git Baseline:** `main` @ `b780b9d`, `91` `git status --short` entries preserved untouched (zero `git reset`, `git clean`, commits, pushes, or CI triggers).
- **Runtime Baseline:** All 10 Docker Compose infrastructure services running; `apm-server` tested both as packaged JAR (`apm-server-0.1.0-SNAPSHOT.jar`) and via Spring Boot `MockMvc` (`pgtest` profile).

---

## 3. Original Qualification vs. Current Status

| Qualification | Phase 10B Status | Closure Status | Key Evidence |
|---|---|---|---|
| **A. Live OIDC Integration** | Unverified live | **CLOSED** | Live `mock-oauth2-server:2.1.10` PKCE + negative checks passed |
| **B. k6 Ingestion Capacity** | Throttled at `205` reqs | **CLOSED** | `FilterRegistrationBean` fix; `14.4k`–`23.5k spans/s` measured |
| **C. Synthetic Network Isolation** | App/Playwright only | **MITIGATED (Qualified)** | Dedicated `synthetic_egress` network; K8s `NetworkPolicy` needed for OS-level Chromium egress |
| **D. Tenant Isolation Coverage** | Core paths tested | **CLOSED** | Full matrix + `Phase10BClosureIsolationAndShedLockTest` |
| **E. ShedLock & Background Safety** | Basic 2-provider test | **CLOSED** | All 3 `@Scheduled` jobs + failure/exception tests verified |

---

## 4. Findings, Root Causes & 5. Remediation Implemented

- **Root Cause (Qualification B):** In `SecurityConfig.java`, `unauthenticatedIpRateLimitFilter` (`240 rpm`) and `bucket4jRateLimitFilter` (`120 rpm`) were `@Bean`s of `OncePerRequestFilter`, causing Spring Boot to auto-register them globally on `/*` in addition to `agentSecurityFilterChain`. This throttled `/api/v1/internal/auth/otlp/**` from Envoy's single IP at `240 rpm`.
  - **Remediation:** Added `FilterRegistrationBean` beans with `setEnabled(false)` for both filters in `SecurityConfig.java`.
- **Remediation (Qualification C):** Added `synthetic_egress` Docker network in `infra/docker-compose.yml` (`synthetic-runner` attached only to `synthetic_egress`; `envoy` attached to `default` and `synthetic_egress`); updated `infra/scripts/diagnose-platform.sh` to probe internal Collector `:13133` / `:8888` via ephemeral `alpine:3.20` on `infra_default`.
- **Remediation (Qualifications D & E):** Added `Phase10BClosureIsolationAndShedLockTest.java` covering cross-tenant DBM/Synthetics/Alerts/Dashboards, async `CompletableFuture` tenant propagation/cleanup on exception, and ShedLock failure unlock.

---

## 6. OIDC Live Integration Evidence (`mock-oauth2-server:2.1.10`)

Executed against live `apm-server` + `ghcr.io/navikt/mock-oauth2-server:2.1.10` (`http://127.0.0.1:18089/default`):
- `GET /api/v1/auth/providers` advertised `mock` (`OIDC_PROVIDERS_OK`).
- `GET /oauth2/authorization/mock` issued `302` with `code_challenge_method=S256`, `state`, and `nonce` (`PKCE_CHALLENGE_OK`).
- Tampered `state` on `/login/oauth2/code/mock` redirected to `authError=oidc_failed` (`INVALID_STATE_REJECTED_OK`).
- Valid Authorization Code + PKCE callback exchanged tokens, validated JWKS/`iss`/`aud`/`nonce`, provisioned `live-oidc-257a746f` with `roles=["VIEWER"]` despite `default-role=ORG_ADMIN`, and exposed zero tokens in `/api/v1/auth/me` (`LIVE_OIDC_SESSION_OK`).
- Admin disabling user immediately invalidated the active OIDC session with `401` (`DISABLED_USER_SESSION_INVALIDATED_OK`), and `POST /api/v1/auth/logout` invalidated the admin session (`LOGOUT_INVALIDATION_OK`).

---

## 7. k6 Methodology and Measured Results

Executed via `grafana/k6:0.55.0` against live `apm-server` + `apm-envoy` + `apm-otel-collector` + `apm-otel-collector-tail-{1,2}` + `apm-clickhouse` using 3 authorized API keys (`k6-otlp-bench-{1,2,3}`):

| Stage | Offered Load | Accepted (`200 OK`) | Rate-Limited (`429`) | p50 Latency | p95 Latency | p99 Latency |
|---|---|---|---|---|---|---|
| **Stage 1** (`25` spans/req, `10` VUs) | `5,772` reqs (`144,300` spans) | **5,772 (`14,416 spans/s`)** | `0` (`0%`) | `10.7ms` | `19.08ms` | `32.85ms` |
| **Stage 2** (`100` spans/req, `20` VUs) | `2,756` reqs (`275,600` spans) | **2,368 (`23,552 spans/s`)** | `388` (`14.07%`) | `21.76ms` | `60.17ms` | `103.54ms` |
| **Stage 3** (`100` spans/req, `40` VUs) | `3,463` reqs (`346,300` spans) | **1,155 (`11,478 spans/s`)** | `2,308` (`66.64%`) | `28.85ms` | `117.19ms` | `174.97ms` |

- **Limiting Factor:** `internal-auth-rpm=6000` (`100 req/s` + burst) in `SecurityConfig.internalOtlpAuthFilterChain` throttled single-IP Envoy `ext_authz` calls above `~100 req/s` with `429`, while `apm-clickhouse` reached `1.808 GiB / 2 GiB` (`90.39%`, `24.15%` CPU) under ingestion + merges.
- **Data Completeness:** `otelcol_receiver_accepted_spans=498,650`, `otelcol_exporter_sent_spans=498,650`, `otelcol_receiver_refused_spans=0`; ClickHouse `otel_traces` increased from `1,006` to `125,606` (`+124,600` spans = `25.0%` matching `tail_sampling` baseline).

---

## 8. Synthetic Runner Network Isolation Assessment

- **Container-Network Layer:** `apm-synthetic-runner` is attached only to `synthetic_egress` (not `default`). Verified from inside the container: `apm-postgres`, `apm-clickhouse`, `apm-alertmanager`, and `apm-otel-collector` all fail with `BLOCKED:ENOTFOUND`, while `envoy` (`ENVOY_OK:200`) and public HTTPS (`https://example.com/` -> `PASS`, `73.06ms`) succeed.
- **Application & Browser Layer:** `ssrf.mjs` (`validateTargetUrl`, `pinnedHttpRequest`, `validateWebSocketUrl`) + Playwright `page.route('**/*')` + `page.routeWebSocket('**/*')` block `169.254.169.254` and `[::ffff:127.0.0.1]:8080`.
- **Remaining Limitation:** Unprivileged `cap_drop: [ALL]` + `no-new-privileges: true` prevents `iptables` inside the container; full OS-level RFC1918/metadata egress blocking for Chromium requires Kubernetes `NetworkPolicy` or an external egress proxy in production.

---

## 9. Tenant Isolation Coverage Matrix

| Subsystem | Enforcement Mechanism | Verification Evidence |
|---|---|---|
| **Applications / Envs / API Keys** | `TenantContext.requireTenantId()` + `findByIdAndTenantId` | `Phase10BIdentityAndTenantTest` |
| **DBM / Synthetics / Alerts / Dashboards** | `TenantContext.requireTenantId()` + `findByIdAndTenantId` | `Phase10BClosureIsolationAndShedLockTest` |
| **Audit Events** | `AuditService.query` (`tenantId` JPA spec) | `Phase10BIdentityAndTenantTest` |
| **ClickHouse Traces / Logs / JVM** | Strict `ResourceAttributes['pulsetrace.tenant.id'] = {tenantId:String}` | `Phase3OtlpAuthAndClickHouseTest`, `Phase10BIdentityAndTenantTest` |
| **Agent / RUM Ingestion** | `ApiKeyAuthenticationFilter` binds `ApiKeyPrincipal.tenantId()` | `Phase8InfraLogsRumIntegrationTest`, `Phase8RHardeningRegressionTest` |
| **Async & Scheduled Jobs** | `TenantContext.runWithTenant(...)` (`try/finally` clear) | `Phase10BClosureIsolationAndShedLockTest` |
| **Intentionally Global Resources** | `/actuator/health`, `/api/v1/auth/providers`, `/api/v1/alerts/internal/alertmanager-sink` | `Phase10ASelfObservabilityTest`, `Phase10AInternalSecurityTest` |

---

## 10. Background Execution and ShedLock Verification

- Verified all `@Scheduled` jobs (`DbmTargetService.scheduledScrapeAll`, `AlertRuleAndLifecycleService.scheduledEvaluationLoop`, `SyntheticMonitorService.scheduledRunDueMonitors`) carry `@SchedulerLock(lockAtMostFor="PT45S", lockAtLeastFor="PT5S")` and bind/clear `TenantContext.runWithTenant(...)`.
- `Phase10BShedLockTest` + `Phase10BClosureIsolationAndShedLockTest` verified 2-instance mutual exclusion, concurrent independent jobs, crash expiry, and immediate unlock on failed job exceptions.

---

## 11. Test and Regression Results

- **Backend (`mvn test`, Java 21 + `pgtest`):** **54/54 tests passed, 0 failures, 0 errors, 0 skipped** (`BUILD SUCCESS`).
- **Synthetic Runner (`npm test`):** **5/5 tests passed**.
- **Platform Diagnostics (`diagnose-platform.sh`):** All 10 Compose services + 4 Collector `:8888/metrics` endpoints healthy.
- **Frontend:** No frontend source files modified during closure; Phase 10B baseline (`12/12` files, `31/31` tests, `vite build` passed) remains current.

---

## 12. Remaining Risks, 13. Final Readiness & 14. Next Steps

- **Remaining Qualifications:** (1) OS-level Chromium RFC1918/metadata egress firewalling requires Kubernetes `NetworkPolicy` or dedicated egress proxy in production; (2) ClickHouse reached `1.808 GiB / 2 GiB` (`90.39%`) under sustained `k6` burst (`2g` dev limit).
- **Final Disposition:** **PASS WITH QUALIFICATIONS** — ready for production-hardened staging deployment with `NetworkPolicy` and increased ClickHouse memory allocation.
- **Next Steps:** Await explicit authorization before Phase 11.
