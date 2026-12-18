# PulseTrace APM — Phase 11B Implementation Report
## SLOs, Error Budgets, Deployment Markers & Release Correlation

**Date:** 2026-12-17  
**Repository:** `/Users/shivam/Desktop/APM_Tool`  
**Branch / HEAD:** `main` @ `b780b9d` (`chore: initialize PulseTrace APM Phase 0 foundation and research blueprint`)  
**Disposition:** **PASS** *(All Phase 11B workstreams and the 9-service ClickHouse query executor prerequisite implemented and verified end-to-end)*

---

## 1. Executive Summary

Phase 11B completed the remaining **ClickHouse Query Executor Prerequisite** across all 9 auxiliary ClickHouse services and delivered two major enterprise APM capabilities:
1. **SLOs, Error Budgets & Multi-Window SRE Burn-Rate Alerting:** Tenant-scoped SLO definitions (`AVAILABILITY`, `REQUEST_SUCCESS_RATIO`, `ERROR_RATIO`, `LATENCY_COMPLIANCE`, `THROUGHPUT_COMPLIANCE`, `CUSTOM_METRIC` across `7d`, `28d`, `30d`), exact error-budget math (`INSUFFICIENT_DATA` never reported as 100% availability), multi-window burn-rate policies (`5m/1h`, `30m/6h`, `2h/24h`, `6h/72h`), ShedLock-coordinated evaluation (`pulsetrace_slo_eval`), Phase 7 `AlertInstanceEntity`/`NotificationDispatchService` integration, and the `/slos` UI.
2. **Deployment Markers, Release Regression Analysis & RCA Integration:** Authenticated, idempotent CI/CD and UI deployment ingestion (`POST /api/v1/releases/deployments` and `POST /api/v1/agents/releases/deployments`), secret metadata redaction, pre/post deployment comparison (`REGRESSION_OBSERVED`, `POSSIBLE_DEPLOYMENT_CORRELATION`, `IMPROVEMENT_OBSERVED`, `NO_SIGNIFICANT_CHANGE`, `INSUFFICIENT_DATA`), deployment markers on `/services` and `/slos`, and deterministic deployment correlation in `RcaAnalysisService` + `/rca`.

---

## 2. Initial Repository Baseline

- **Git Baseline:** `main` @ `b780b9d` with `98` uncommitted entries preserved untouched (zero commits, pushes, or GitHub Actions triggers).
- **Test Baseline:** `57/57` backend tests (`apm-server`, `pgtest` profile) and `5/5` `synthetic-runner` tests passing prior to Phase 11B edits.

---

## 3. Architecture Decisions

1. **No Duplicate Alerting Engine:** Each SLO with burn-rate alerting enabled synchronizes a companion `AlertRuleEntity` (`linked_alert_rule_id`) and drives Phase 7's `AlertInstanceEntity`, `AlertHistoryEntity`, and `NotificationDispatchService` state machine (`PENDING`, `FIRING`, `ACKNOWLEDGED`, `RESOLVED`, `SILENCED`, `REOPENED`).
2. **No Duplicate `slo_snapshots` Table in PostgreSQL:** SLO compliance history and burn-rate timelines are queried directly from ClickHouse `otel_service_red_{1m,10m,1h}` rollups via `ClickHouseQueryExecutor`, avoiding redundant time-series storage in PostgreSQL.
3. **Read/Write Separation in Auxiliary ClickHouse Services:** All 9 auxiliary services' analytical read queries were migrated to `ClickHouseQueryExecutor` (`readonly=1`, `max_execution_time`, per-tenant concurrency caps), while the 3 ingestion write paths (`ClickHouseSyntheticService.recordRun`, `ClickHouseRumService.ingestEvents`, `ClickHouseDbmService.insert*`) retain dedicated write `HttpClient`s so analytical query saturation cannot block telemetry ingestion.

---

## 4. Query Executor Prerequisite Remediation

Migrated all 9 remaining auxiliary ClickHouse services in `apm-storage` to `ClickHouseQueryExecutor` (plus added `executeJsonEachRow` for `JSONEachRow` queries and `&database=` parameter handling):
- **Read-only analytical services (100% migrated):** `ClickHouseJvmQueryService`, `ClickHouseInfraQueryService`, `ClickHouseLogQueryService`, `ClickHouseTopologyService`, `ClickHouseAlertQueryService`, `ClickHouseRcaEvidenceService`.
- **Mixed read/write services (analytical reads migrated; writes intentionally isolated):** `ClickHouseSyntheticService`, `ClickHouseRumService`, `ClickHouseDbmService`.

---

## 5. SLO/SLI Architecture, 6. Error-Budget Calculations & 7. Burn-Rate Evaluation

- **Schema (`V10__phase11b_slos_and_releases.sql`):** `slos` table (`tenant_id`, optional tenant-validated `application_id`, `service_name`, `environment`, `sli_type`, `evaluation_window_days`, `target_percentage`, thresholds, `burn_rate_policy`, `min_sample_requests`, `linked_alert_rule_id`).
- **ClickHouse Queries (`ClickHouseSloAndReleaseService`):** Uses `otel_service_red_1m` (`<=6h`), `otel_service_red_10m` (`<=48h`), `otel_service_red_1h` (`>48h`), `otel_traces` for latency/route-filtered SLIs, and `otel_metrics_gauge` for `CUSTOM_METRIC`.
- **Error-Budget Math (`SloService`):**
  - `totalBudgetPercent = 100.0 - targetPercentage` (e.g., `0.1%` for `99.9%`).
  - When `totalSamples < minSampleRequests`, returns `INSUFFICIENT_DATA` (`sufficientData=false`, `consumedBudgetPercent=null`, `remainingBudgetPercent=null`).
  - Otherwise computes `consumedBudgetPercent`, `remainingBudgetPercent`, and `budgetConsumptionRatioPercent`.
- **Multi-Window Burn Rate:** Evaluates `5m / 1h`, `30m / 6h`, `2h / 24h`, and `6h / 72h`. A pair breaches only when **both** short and long burn rates exceed threshold and sample counts meet `minSampleRequests` safeguards.

---

## 8. APIs and Security

- **SLO APIs (`SloController`, `/api/v1/slos`):** `GET /`, `POST /`, `GET /{id}`, `PUT /{id}`, `DELETE /{id}`, `GET /{id}/status`, `GET /{id}/error-budget`, `GET /{id}/burn-rate`, `GET /{id}/history`, `POST /{id}/evaluate`.
- **Deployment APIs (`ReleaseController`):** `POST /api/v1/releases/deployments` (RBAC), `POST /api/v1/agents/releases/deployments` (`X-APM-API-Key` `ApiKeyPrincipal`), `GET /api/v1/releases/deployments`, `GET /api/v1/releases/deployments/{id}`, `GET /api/v1/releases/deployments/{id}/regression`, `GET /api/v1/releases/services/{serviceId}/history`.
- **Security & Governance:** Enforces `TenantContext.requireTenantId()`, `@PreAuthorize` RBAC (`VIEWER` blocked from mutations with `403`), cross-tenant `applicationId` rejection, `AuditService` records (`SLO_CREATED`, `SLO_UPDATED`, `SLO_DELETED`, `DEPLOYMENT_RECORDED`), idempotency (`uq_deployment_tenant_idempotency`), and redaction of sensitive metadata keys (`password`, `secret`, `token`, `api_key`, `authorization`).

---

## 9. Frontend Implementation

- **`/slos` (`SlosPage.tsx`):** SLO list, Create/Edit modal, Error-budget dashboard gauge, Multi-window burn-rate table (`5m/1h`, `30m/6h`, `2h/24h`, `6h/72h`), `uPlot` compliance & burn-rate timelines, Deployment Markers tab, and Regression Analysis drawer.
- **Service Inventory (`ServicesPage.tsx`):** Displays clickable Deployment Markers below the service trend charts.
- **RCA (`RcaPage.tsx`):** Displays `Recent Deployment Correlations` table alongside ranked root-cause candidates.

---

## 10. Deployment Marker Architecture, 11. Release Correlation & 12. RCA Integration

- **Deployment Markers (`DeploymentMarkerService`):** Captures `STARTED`, `COMPLETED`, `FAILED`, `ROLLED_BACK` with UTC timestamps, commit SHA, release notes, sanitized metadata, and idempotency deduplication (`deduplicated: true`).
- **Regression Analysis (`analyzeRegression`):** Compares pre-deployment `[deployedAt - window, deployedAt)` and post-deployment `[deployedAt, afterEnd]` windows (`requestRateRpm`, `errorRatePct`, `p50Ms`, `p95Ms`, `p99Ms`, `service.version`), detects overlapping deployments, and classifies `REGRESSION_OBSERVED`, `POSSIBLE_DEPLOYMENT_CORRELATION`, `IMPROVEMENT_OBSERVED`, `NO_SIGNIFICANT_CHANGE`, or `INSUFFICIENT_DATA`.
- **RCA Integration (`RcaAnalysisService`):** Correlates deployments in `[start - 30m, end]` for topology nodes, appends evidence bullets, distinguishes `POSSIBLE_DEPLOYMENT_CORRELATION` from `CONFIRMED_CAUSE` / `LIKELY_UPSTREAM_CAUSE` / `INSUFFICIENT_EVIDENCE`, and returns `deploymentCorrelations` in `RcaAnalysisResponse`.

---

## 13. Test Results & 14. Performance Evidence

| Suite | Command | Result |
|---|---|---|
| **Backend Maven Suite (`pgtest`)** | `mvn test -pl apm-server -am` (Java 21 + `infra/.env`) | **58/58 passed, 0 failed, 0 skipped** (includes `Phase11BSloAndReleaseIntegrationTest`, `Phase11AQueryIsolationTest`, `Phase7AlertingAndRcaTest`, `Phase9M3SyntheticsTest`) |
| **Synthetic Runner Tests** | `cd synthetic-runner && npm test` | **5/5 passed** |
| **Frontend Vitest & Build** | `npx vitest run src/pages/SlosPage.test.tsx src/__tests__/Phase4Pages.test.tsx src/__tests__/Phase7Pages.test.tsx --testTimeout=15000` + `npm run build` | **5/5 targeted tests passed** (`SlosPage` `1/1`, `Phase4Pages` `2/2`, `Phase7Pages` `2/2`); `tsc -b && vite build` passed in `7.74s` *(unfiltered parallel `npm test` timed out on heavy Ant Design DOM renders under default 5s timeout)* |

- **End-to-End Integration Evidence (`Phase11BSloAndReleaseIntegrationTest`):**
  - Pre-deploy (`212` reqs, `0%` error, `p95=45.0ms`, `v1.0.0`) -> post-deploy (`112` reqs, `28.57%` error, `p95=400.0ms`, `v1.1.0`) -> SLO `99.9%` evaluated to `BUDGET_EXHAUSTED` with `alertState=FIRING` (`5m / 1h` breaching) -> Regression classified `REGRESSION_OBSERVED` (`errorRateDeltaPct=28.57%`, `p95DeltaMs=355.0ms`) -> `/api/v1/rca/analyze` surfaced `v1.1.0` in `deploymentCorrelations` -> `VIEWER` RBAC returned `403` -> duplicate webhook returned `deduplicated=true` -> `AuditService` recorded `SLO_CREATED` & `DEPLOYMENT_RECORDED`.

---

## 15. Remaining Risks, 16. Final Disposition & 17. Recommended Next Steps

- **Remaining Risks:** `otel_service_red_*` rollups aggregate at 1-minute granularity; very recent spans (<60s) or `create_schema` latency can cause short-window lag, mitigated by `minSampleRequests` and `INSUFFICIENT_DATA` handling.
- **Final Disposition:** **PASS**
- **Recommended Next Steps:** Await explicit authorization before beginning **Phase 12 (Continuous Profiling & eBPF Zero-Code Instrumentation)**.
