# PulseTrace APM — Phase 10A Implementation Report: Essential Foundations

**Date:** 2026-12-16  
**Repository:** `/Users/shivam/Desktop/APM_Tool`  
**Branch / HEAD:** `main` @ `b780b9d` (`chore: initialize PulseTrace APM Phase 0 foundation and research blueprint`)  
**Disposition:** **PASS**  
**Scope:** Workstreams `10A-1` through `10A-5` only (all changes left uncommitted per policy)

---

## 1. Executive Summary

Phase 10A closed the P0 security, auditability, self-observability, and data-recoverability gaps identified in the Phase 10 Enterprise Readiness Assessment:
1. **10A-1 (Internal & Alertmanager Auth):** `/api/v1/internal/auth/otlp/**` now fails closed unless Envoy supplies `X-PulseTrace-Internal-Secret` (`PULSETRACE_INTERNAL_AUTH_SECRET`, constant-time verified, with Lua header stripping). `/api/v1/alerts/internal/alertmanager-sink` is implemented and authenticated with `PULSETRACE_ALERTMANAGER_SINK_SECRET` (`Authorization: Bearer` / `X-PulseTrace-Alertmanager-Secret`), bounded payload/rate limits, and 15-minute Caffeine deduplication.
2. **10A-2 (Audit Coverage, API & UI):** Extended `audit_events` (`V7__phase10a_audit_extensions.sql`) with `outcome`, `correlation_id`, query indexes, and a PostgreSQL `BEFORE UPDATE OR DELETE` append-only trigger (`prevent_audit_events_mutation`). Added audit events for login success/failure, logout, DBM, synthetic monitors, alert rules/lifecycle, and notification channels with recursive secret redaction, `GET /api/v1/audit`, and the `/audit` frontend page.
3. **10A-3 (Self-Observability & Container Limits):** Exposed `/actuator/prometheus` (Micrometer Prometheus registry) secured by `ROLE_ADMIN` or `X-PulseTrace-Metrics-Secret`; enabled internal `:8888/metrics` across all four OTel Collectors (`otel-collector`, `otel-collector-tail-1`, `otel-collector-tail-2`, `otel-collector-dbm`); added `mem_limit` to `postgres` (`512m`, `shm_size: 128m`), `clickhouse` (`2g`), and `envoy` (`256m`); and added `infra/scripts/diagnose-platform.sh`.
4. **10A-4 (Backup Automation):** Implemented `backup-postgres.sh`, `backup-clickhouse.sh`, and `backup-all.sh` with `0700`/`0600` permissions, SHA-256 checksums, `pg_restore --list` / `tar -tzf` verification, safe retention cleanup, and `.gitignore` exclusion for `backups/`.
5. **10A-5 (Isolated Restore & Runbooks):** Verified clean restores in disposable isolated containers (`verify-restore-isolated.sh`: PostgreSQL `4s`, ClickHouse `22s`) and documented procedures in `docs/runbooks/backup-and-recovery.md`.

---

## 2. Workstream Details & Key Files

### 10A-1: Internal Authentication & Alertmanager Callback Security
- **Backend:**
  - `backend/apm-control-plane/src/main/java/com/apm/platform/controlplane/security/InternalServiceAuthProperties.java`
  - `backend/apm-control-plane/src/main/java/com/apm/platform/controlplane/security/InternalSharedSecretFilter.java`
  - `backend/apm-control-plane/src/main/java/com/apm/platform/controlplane/security/SecurityConfig.java` (`@Order(0)` internal OTLP with `UnauthenticatedIpRateLimitFilter` + `InternalSharedSecretFilter`, `@Order(1)` Alertmanager sink, `@Order(2)` agent/RUM, `@Order(3)` admin + `/actuator/prometheus`)
  - `backend/apm-control-plane/src/main/java/com/apm/platform/controlplane/api/AlertmanagerSinkController.java`
- **Infrastructure:**
  - `infra/envoy/envoy.yaml` (Lua strips client `x-pulsetrace-internal-secret`; `ext_authz` injects configured secret; route strips header before upstream Collector)
  - `infra/alertmanager/alertmanager.yml` (`http_config.authorization` Bearer `credentials_file: /tmp/alertmanager-sink-secret`)
  - `infra/docker-compose.yml` & `infra/.env.example` (env-based secret injection without hardcoded defaults)

### 10A-2: Complete Audit Coverage & Audit Viewer
- **Migration:** `backend/apm-control-plane/src/main/resources/db/migration/V7__phase10a_audit_extensions.sql`
- **Backend:** `AuditEventEntity.java` (`@Immutable`), `AuditEventRepository.java` (`JpaSpecificationExecutor`), `AuditService.java` (`sanitizeDetails`, `recordIsolated`, `query`), `AuditController.java` (`GET /api/v1/audit`), plus audit instrumentation in `AuthController.java`, `DbmTargetService.java`, `SyntheticMonitorService.java`, `AlertRuleAndLifecycleService.java`, and `NotificationDispatchService.java`.
- **Frontend:** `frontend/src/pages/AuditPage.tsx`, `frontend/src/pages/AuditPage.test.tsx`, `frontend/src/api/client.ts`, `frontend/src/App.tsx`, `frontend/src/components/AppShell.tsx`.
- **Tamper-Evidence Limitation:** `audit_events` is protected against ordinary application `UPDATE`/`DELETE` via `@Immutable` and PostgreSQL trigger `trg_audit_events_append_only`, but a PostgreSQL superuser can still alter or drop the trigger; external WORM log shipping remains a future compliance enhancement.

### 10A-3: Self-Observability & Container Resource Hardening
- **Backend:** `micrometer-registry-prometheus` in `backend/apm-server/pom.xml`; `management.endpoints.web.exposure.include: health,prometheus` in `application.yml`.
- **Collectors:** `service.telemetry.metrics.level: detailed` + Prometheus pull exporter on `0.0.0.0:8888` (internal Docker network only, not host-published) in `otel-collector.yaml`, `otel-collector-tail.yaml`, and `otel-collector-dbm.yaml`.
- **Container Limits (`infra/docker-compose.yml`):** `postgres` (`512m`, `shm_size: 128m`), `clickhouse` (`2g`), `envoy` (`256m`), preserving existing `10001:10001`, `read_only`, `cap_drop: [ALL]`, `no-new-privileges`, and `docker-socket-proxy` hardening.
- **Diagnostics:** `infra/scripts/diagnose-platform.sh` (verifies Envoy, Alertmanager, Synthetic Runner, PostgreSQL, ClickHouse, and internal Collector `:13133` + `:8888/metrics` via `apm-synthetic-runner` Node `fetch` without needing host-exposed `:8888`).

### 10A-4 & 10A-5: Backup Automation, Isolated Restore & Runbooks
- **Scripts:** `infra/scripts/backup-postgres.sh`, `infra/scripts/backup-clickhouse.sh`, `infra/scripts/backup-all.sh`, `infra/scripts/verify-restore-isolated.sh`.
- **Runbook:** `docs/runbooks/backup-and-recovery.md`.
- **Backup & Restore Verification Results (Measured):**
  - `backup-all.sh`:
    - PostgreSQL: `pulsetrace-pg-apm_control-20261216T173514Z.dump` (`144,428` bytes, `102` TOC objects, SHA-256 verified)
    - ClickHouse: `pulsetrace-ch-apm_telemetry-20261216T173515Z.tar.gz` (`1,481,156` bytes, `23` tables, `13` views/materialized views, SHA-256 verified)
  - `verify-restore-isolated.sh` (ephemeral containers `pulsetrace-restore-test-pg-*` and `pulsetrace-restore-test-ch-*`):
    - PostgreSQL restore: **PASSED** in **4s** (`tables=17`, `foreign_keys=18`, `tenants=1`, `applications=257`, `audit_events=829`)
    - ClickHouse restore: **PASSED** in **22s** (`tables=23`, `views=13`, `traces=451`, `red_1m=346`, `logs=43`)

---

## 3. Verification Summary

- **Backend Maven Suite (`mvn test` with Java 21 + `pgtest`):** **48/48 tests passed, 0 failures, 0 errors, 0 skipped** (`BUILD SUCCESS`), including:
  - `Phase10AInternalSecurityTest` (`2/2`)
  - `Phase10AAuditTest` (`4/4`)
  - `Phase10ASelfObservabilityTest` (`3/3`)
  - `Phase3OtlpAuthAndClickHouseTest` (`2/2`) and all existing Phase 0–9 backend regression tests.
- **Frontend Vitest & Build (`npx vitest run --no-file-parallelism && npm run build`):**
  - **11/11 test files, 29/29 tests passed** (including `AuditPage.test.tsx` `3/3`).
  - `tsc -b && vite build` passed (`AuditPage` chunk `4.95 kB` / `2.17 kB` gzip; main chunk `108.41 kB` / `35.42 kB` gzip).
- **Live Infrastructure Verification:**
  - All 10 Compose services running/healthy (`apm-postgres`, `apm-clickhouse`, `apm-envoy`, `apm-alertmanager`, `apm-synthetic-runner`, `apm-docker-socket-proxy`, `apm-otel-collector`, `apm-otel-collector-tail-1`, `apm-otel-collector-tail-2`, `apm-otel-collector-dbm`).
  - Collector `:8888/metrics` verified via internal network (`otelcol_metrics`: `224` on `apm-otel-collector`, `44` on each tail worker, `196` on `apm-otel-collector-dbm`).
  - Note: `apm-server` was not left running as a daemon during `diagnose-platform.sh` (`UNREACHABLE`); `/actuator/health` and `/actuator/prometheus` were verified via `Phase10ASelfObservabilityTest` (`MockMvc`).

---

## 4. Residual Risks & Next Phase

- **Residual Risks:** Backup files are unencrypted on local disk unless synced to encrypted off-host storage; `audit_events` append-only trigger can be bypassed by a PostgreSQL superuser; `otel-collector` `file_storage` drops batches if ClickHouse outage exceeds `120s` or `512 MiB`.
- **Next Phase:** **Phase 10B** (PostgreSQL RBAC, OIDC SSO, `ShedLock`, `TenantContext`, Synthetic OTLP root span, and `k6` load testing) — awaiting explicit authorization.
