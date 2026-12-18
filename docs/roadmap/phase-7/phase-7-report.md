# PulseTrace APM — Phase 7 Completion Report

**Phase:** Phase 7 — Intelligent Alerting, Dynamic Baselines & Causal Root-Cause Analysis  
**Status:** **PASS**  
**Date:** 2026-12-16  
**Repository:** `/Users/shivam/Desktop/APM_Tool` (all changes left uncommitted in working tree per Phase 7 instructions)

---

## 1. Executive Summary

Phase 7 extends PulseTrace from visualization and manual investigation into proactive detection and explainable root-cause diagnosis:

1. **Phase 7A — Threshold Alerting:** Configurable alert rules over 11 allowlisted RED, JVM, HikariCP pool, and Database telemetry signals (`REQUEST_RATE`, `ERROR_RATE`, `P95_LATENCY_MS`, `P99_LATENCY_MS`, `JVM_HEAP_UTILIZATION_PCT`, `JVM_GC_PAUSE_AVG_MS`, `JVM_THREAD_COUNT`, `HIKARI_POOL_USAGE_PCT`, `HIKARI_PENDING_THREADS`, `DB_P95_LATENCY_MS`, `DB_ERROR_RATE_PCT`), supporting `GT`/`GTE`/`LT`/`LTE`/`EQ`/`NEQ`, configurable evaluation windows, consecutive-breach noise reduction, and zero arbitrary ClickHouse SQL.
2. **Phase 7B — Dynamic Baseline Alerting:** Interpretable statistical baseline evaluation (`EWMA`, `Z_SCORE`, and `SEASONAL_HOURLY` with automatic fallback when `< minDataPoints` matching-hour buckets exist), strict warm-up suppression (`WARMING_UP` when sample count `< minDataPoints`, never fabricating confidence), missing-data safety (`NO_DATA`), and transparent exposure of `observedValue`, `expectedBaseline`, `deviation` (σ), `detectionMethod`, and sample-size-derived `confidence` (`LOW`/`MEDIUM`/`HIGH`).
3. **Alert Lifecycle & Notification Integrations:** Transactional PostgreSQL state machine (`PENDING`, `FIRING`, `ACKNOWLEDGED`, `RESOLVED`, `SILENCED`, `REOPENED`) with immutable `alert_history`, cooldown deduplication, per-channel hourly rate limiting, retry with backoff, AES-256-GCM encrypted & masked credentials, SSRF destination validation, and **Prometheus Alertmanager (`v0.28.1`)**, **Webhook**, **Slack**, **PagerDuty**, and **Email** channels.
4. **Phase 7C — Causal Root-Cause Analysis (RCA):** Deterministic, explainable graph-based RCA engine combining Phase 6 service topology (`otel_service_edges_1m`), per-node 1-minute onset timestamps (`otel_service_red_1m` + `otel_service_edges_1m`), HikariCP pending connections, trace/error evidence (`otel_traces`, `otel_error_counts_1m`), and active firing alerts to differentiate upstream/leaf causes from downstream symptoms (`CONFIRMED_CAUSE`, `LIKELY_UPSTREAM_CAUSE`, `OBSERVED_CORRELATION`).

---

## 2. Architecture Reassessment

- **Control Plane vs. Telemetry Storage:** Alert rules, alert instances, alert history, notification channels, and delivery logs reside in PostgreSQL (`V4__phase7_alerting_and_rca.sql`) for ACID state transitions and tenant-isolated secret storage. All metric/baseline/RCA queries execute against ClickHouse using parameterized HTTP queries over existing allowlisted tables.
- **Background Evaluation Isolation:** `AlertRuleAndLifecycleService` runs a `@Scheduled(fixedDelay = 15000)` background evaluator (`@EnableScheduling` on `ApmServerApplication`) and exposes `POST /api/v1/alerts/rules/{id}/evaluate` and `POST /api/v1/alerts/evaluate-all` for deterministic on-demand evaluation.
- **Prometheus Alertmanager Integration:** Added `prom/alertmanager:v0.28.1` (`infra/docker-compose.yml`, `infra/alertmanager/alertmanager.yml`) on `127.0.0.1:9093`, integrated via Alertmanager v2 API (`POST /api/v2/alerts`).

---

## 3. Database & Infrastructure Changes

- **PostgreSQL Flyway Migration (`V4__phase7_alerting_and_rca.sql`):**
  - `notification_channels` (AES-256-GCM `config_encrypted`, `target_masked`, `rate_limit_per_hour`)
  - `alert_rules` (`THRESHOLD` / `BASELINE`, `consecutive_breaches`, `baseline_method`, `baseline_sensitivity`, `baseline_window_hours`, `min_data_points`, `cooldown_seconds`, `notification_channel_ids JSONB`)
  - `alert_instances` (deduplicated by `(tenant_id, rule_id, fingerprint)`, states `PENDING`/`FIRING`/`ACKNOWLEDGED`/`RESOLVED`/`SILENCED`, `reopen_count`)
  - `alert_history` (immutable state-transition audit log)
  - `notification_deliveries` (`SENT`/`FAILED`/`RATE_LIMITED`/`SUPPRESSED`, `attempt_count`, `http_status`)
- **Docker Compose (`infra/docker-compose.yml` + `infra/alertmanager/alertmanager.yml`):**
  - Added `apm-alertmanager` (`prom/alertmanager:v0.28.1`) on `127.0.0.1:9093`.

---

## 4. Backend Implementation Summary

- **`apm-storage`:**
  - `AlertStorageDtos.java`
  - `ClickHouseAlertQueryService.java` (11 allowlisted signals across `otel_service_red_1m`, `otel_traces`, `otel_metrics_sum`, `otel_metrics_histogram`, `otel_service_edges_1m`, converting `p95_state` nanoseconds to milliseconds)
  - `ClickHouseRcaEvidenceService.java` (per-node onset detection, baseline/peak P95 and error deltas, HikariCP pending connections, trace IDs, and `otel_error_counts_1m` `exception_type` evidence)
- **`apm-control-plane`:**
  - Entities & Repositories: `NotificationChannelEntity/Repository`, `AlertRuleEntity/Repository`, `AlertInstanceEntity/Repository`, `AlertHistoryEntity/Repository`, `NotificationDeliveryEntity/Repository`
  - Services: `BaselineMath.java`, `NotificationSecretCrypto.java`, `NotificationDispatchService.java`, `AlertRuleAndLifecycleService.java`, `RcaAnalysisService.java`
  - Controller & DTOs: `AlertingAndRcaController.java`, `AlertingDtos.java`

---

## 5. Frontend Implementation Summary

- **API Client (`frontend/src/api/client.ts`):** Added Phase 7 types and methods for rules, instances, history, baseline preview, notification channels/deliveries, and RCA analysis.
- **Alerting & Baselines (`frontend/src/pages/AlertsPage.tsx`):** KPI summary cards, Alert Instances lifecycle table (`Ack`, `Resolve`, `Silence`, `RCA` drilldown), Alert Rules CRUD + `Evaluate` / `Evaluate All`, Baseline Explorer (`uPlot` chart + warm-up/confidence status), Alert History, and Notification Channels (`targetMasked` only, `Test`, delivery log).
- **Causal Root-Cause Analysis (`frontend/src/pages/RcaPage.tsx`):** Service/environment/time-range controls, Causal Chain banner, KPI cards, Ranked Root-Cause Candidates table with `CONFIRMED_CAUSE`/`LIKELY_UPSTREAM_CAUSE`/`OBSERVED_CORRELATION` tags, latency/error deltas, evidence bullets, and trace drilldown links (`/traces?traceId=...`).
- **Navigation & Routing:** Wired `/alerts` (`Alerting`) and `/rca` (`Root-Cause Analysis`) in `AppShell.tsx` and `App.tsx`.

---

## 6. Verification Evidence

### 6.1 Backend Maven Suite (`mvn test package`)
- Command: `POSTGRES_PORT=5433 mvn test package` against live PostgreSQL (`5433`) and ClickHouse (`8123`).
- Result: **26/26 tests passed, 0 failures, 0 errors, BUILD SUCCESS**, including `Phase7AlertingAndRcaTest`:
  - `baselineMathRespectsWarmupAndDetectsEwmaAnomaly`: verified `WARMING_UP` suppression (`confidence=null`, `breached=false`) and `EWMA` anomaly detection (`MEDIUM` confidence, `deviationSigma > 3.0`).
  - `thresholdAlertLifecycleWebhookDeliveryDeduplicationAndTenantIsolation`: verified SSRF rejection (`169.254.169.254` -> `400`), secret masking, `PENDING` -> `FIRING` after 2 consecutive breaches, HTTP retry (`500` -> `200`), cooldown deduplication, `Acknowledge` -> `Resolve`, and tenant isolation.
  - `rcaIdentifiesUpstreamDatabaseCauseWithTemporalPrecedenceAndTraceEvidence`: verified multi-hop ClickHouse telemetry (`gw -> api -> pgdb`) ranks `pgdb` #1 (`CONFIRMED_CAUSE` / `LIKELY_UPSTREAM_CAUSE`) with temporal precedence and causal chain summary.

### 6.2 Frontend Unit/Integration Tests & Build
- Command: `cd frontend && npx vitest run --no-file-parallelism && npm run build`
- Result: **6 test files passed, 16/16 tests passed** (including `Phase7Pages.test.tsx`), and `tsc -b && vite build` succeeded with 0 errors (`built in 8.39s`).

### 6.3 Live API & Prometheus Alertmanager E2E (`http://127.0.0.1:8080` + `127.0.0.1:9093`)
- `GET /api/v1/alerts/signals`: `200 OK` in `10.2 ms` (`11` signals).
- `POST /api/v1/notifications/channels` (`ALERTMANAGER`): `201 Created` in `247.2 ms` (`targetMasked: http://127.0.0.1:9093`).
- `POST /api/v1/notifications/channels/{id}/test`: `200 OK` in `120.2 ms` (`SENT`, HTTP `200`).
- `GET http://127.0.0.1:9093/api/v2/alerts`: verified `PulseTraceTestAlert` active in Prometheus Alertmanager.
- `POST /api/v1/alerts/rules/{id}/evaluate`: `200 OK` in `132.1 ms` (`FIRING`, `observed=820.0 ms`).
- `GET /api/v1/alerts/baseline-preview?signal=P95_LATENCY_MS&method=EWMA`: `200 OK` in `68.0 ms` (`29` buckets, `LOW` confidence).
- `GET /api/v1/rca/analyze?service=orders-gateway`: `200 OK` in `265.8 ms` (`3` nodes analyzed).

### 6.4 Live Chrome E2E Verification (`http://127.0.0.1:5173/`)
- **Desktop (`1440×900`) & Mobile (`390×844`):** **PASS** with **0 uncaught JavaScript errors**.
- Verified `/alerts` (create threshold rule, evaluate to `FIRING` in `19 ms`, `Ack`, `Resolve`, Baseline Explorer `uPlot` canvas, Alertmanager channel create/test `HTTP 200`, cleanup), `/rca` (`164 ms` analysis, `orders-gateway` candidates), Dark & Light theme switching, and mobile responsive layout (`scrollWidth === innerWidth === 390`).

---

## 7. Updated Feature Inventory

`docs/roadmap/unified-feature-inventory.md` updated to mark **Threshold & Baseline Alerting** and **Causal Root-Cause Analysis (RCA)** as **Implemented** in Phase 7.
