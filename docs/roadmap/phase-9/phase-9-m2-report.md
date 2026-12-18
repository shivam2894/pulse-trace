# PulseTrace APM — Phase 9 Milestone 2 (P9-M2) Report
## Independent Database Monitoring & Opt-In PostgreSQL SQLCommenter

**Date:** 2026-12-16  
**Branch / Base Commit:** `main` @ `b780b9d`  
**Disposition:** **PASS — P9-M2 Exit Criteria Met; Proceeding to P9-M3**

---

## 1. Objective & Scope

P9-M2 implemented **Independent Database Monitoring (DBM)** for **PostgreSQL**, **MySQL**, **MariaDB**, and **Redis**—completely decoupled from application-level JDBC tracing and the primary OTLP ingestion pipeline—alongside **opt-in PostgreSQL SQLCommenter** correlation (`sqlcommenter.enabled=false` by default) and the `/databases` UI (`DatabasesPage.tsx`).

---

## 2. Architecture Decisions & Trade-Offs

1. **Isolated DBM Pipeline (`otel-collector-dbm` + Bounded API-Driven `DbmTargetService`):**
   - **Static Collector Isolation:** Added `apm-otel-collector-dbm` (`otel/opentelemetry-collector-contrib:0.167.0`, `user: "10001:10001"`, `read_only: true`, `cap_drop: [ALL]`, `no-new-privileges:true`, `mem_limit: 256m`) running stock `postgresql` receiver in [`otel-collector-dbm.yaml`](file:///Users/shivam/Desktop/APM_Tool/infra/otel-collector/otel-collector-dbm.yaml), isolated from `apm-otel-collector`.
   - **Dynamic API-Registered Targets:** To support adding/editing/enabling/deleting database targets via `/api/v1/dbm/targets` without restarting Collectors or writing plaintext passwords to disk, `DbmTargetService` runs a bounded 4-thread `@Scheduled(fixedDelay = 15000)` scraper with per-target 5s timeouts and independent `try/catch` isolation.
   - **Trade-Off:** Avoids introducing OpAMP/Kafka or writing secrets to YAML files while keeping both stock OTel Collector DBM metrics and dynamic API-registered targets operational.

---

## 3. Implemented Components & Schemas

- **PostgreSQL Flyway Migration ([`V5__phase9_dbm.sql`](file:///Users/shivam/Desktop/APM_Tool/backend/apm-control-plane/src/main/resources/db/migration/V5__phase9_dbm.sql)):** `db_targets` table (`id`, `tenant_id`, `engine`, `display_name`, `host`, `port`, `database_name`, `username`, `password_encrypted`, `target_masked`, `scrape_interval_sec`, `enabled`, `last_scrape_at`, `last_scrape_status`, `last_scrape_error`).
- **ClickHouse Migration ([`005_phase9_dbm.sql`](file:///Users/shivam/Desktop/APM_Tool/infra/clickhouse/migrations/005_phase9_dbm.sql)):**
  - `otel_dbm_metrics_1m` (`MergeTree`, `ORDER BY (tenant_id, target_id, engine, metric_name, bucket_1m)`, `TTL 30 DAY`)
  - `otel_dbm_queries` (`MergeTree`, `ORDER BY (tenant_id, target_id, engine, query_id, timestamp)`, `TTL 14 DAY`)
  - `otel_dbm_sessions` (`MergeTree`, `ORDER BY (tenant_id, target_id, engine, timestamp, pid)`, `TTL 7 DAY`)
- **Backend (`apm-storage` + `apm-control-plane`):**
  - [`DbmDtos.java`](file:///Users/shivam/Desktop/APM_Tool/backend/apm-storage/src/main/java/com/apm/platform/storage/clickhouse/DbmDtos.java) & [`ClickHouseDbmService.java`](file:///Users/shivam/Desktop/APM_Tool/backend/apm-storage/src/main/java/com/apm/platform/storage/clickhouse/ClickHouseDbmService.java)
  - [`DbTargetEntity.java`](file:///Users/shivam/Desktop/APM_Tool/backend/apm-control-plane/src/main/java/com/apm/platform/controlplane/domain/DbTargetEntity.java), [`DbTargetRepository.java`](file:///Users/shivam/Desktop/APM_Tool/backend/apm-control-plane/src/main/java/com/apm/platform/controlplane/repository/DbTargetRepository.java), [`DbmControlDtos.java`](file:///Users/shivam/Desktop/APM_Tool/backend/apm-control-plane/src/main/java/com/apm/platform/controlplane/api/dto/DbmControlDtos.java)
  - [`DbmSqlNormalizer.java`](file:///Users/shivam/Desktop/APM_Tool/backend/apm-control-plane/src/main/java/com/apm/platform/controlplane/service/DbmSqlNormalizer.java) (strips literals -> `?`, 16-char SHA-256 `queryId`, extracts `traceparent` `traceId`)
  - [`DbmTargetService.java`](file:///Users/shivam/Desktop/APM_Tool/backend/apm-control-plane/src/main/java/com/apm/platform/controlplane/service/DbmTargetService.java) (PostgreSQL, MySQL/MariaDB via `mariadb-java-client`, Redis RESP2 `INFO`/`SLOWLOG`)
  - [`DbmController.java`](file:///Users/shivam/Desktop/APM_Tool/backend/apm-control-plane/src/main/java/com/apm/platform/controlplane/api/DbmController.java) (`/api/v1/dbm/**`)
- **Java Agent (`pulsetrace-otel-extension`):**
  - [`PulseTraceAgentConfig.java`](file:///Users/shivam/Desktop/APM_Tool/agent/pulsetrace-otel-extension/src/main/java/com/pulsetrace/agent/config/PulseTraceAgentConfig.java) & [`PulseTraceAutoConfigurationCustomizerProvider.java`](file:///Users/shivam/Desktop/APM_Tool/agent/pulsetrace-otel-extension/src/main/java/com/pulsetrace/agent/extension/PulseTraceAutoConfigurationCustomizerProvider.java): `sqlcommenter.enabled=false` by default; wires `otel.instrumentation.jdbc.experimental.sqlcommenter.enabled`.
  - [`PostgresSqlCommenter.java`](file:///Users/shivam/Desktop/APM_Tool/agent/pulsetrace-otel-extension/src/main/java/com/pulsetrace/agent/tracing/PostgresSqlCommenter.java): PostgreSQL-only safe `/*traceparent='...',route='...'*/` formatting without SQL parameter values or PII.
- **Frontend:**
  - [`DatabasesPage.tsx`](file:///Users/shivam/Desktop/APM_Tool/frontend/src/pages/DatabasesPage.tsx) (`/databases`), wired in [`client.ts`](file:///Users/shivam/Desktop/APM_Tool/frontend/src/api/client.ts), [`App.tsx`](file:///Users/shivam/Desktop/APM_Tool/frontend/src/App.tsx), and [`AppShell.tsx`](file:///Users/shivam/Desktop/APM_Tool/frontend/src/components/AppShell.tsx).

---

## 4. Security & Least-Privilege Monitoring Accounts

- **Credentials at Rest:** Encrypted with AES-256-GCM via `NotificationSecretCrypto`; raw passwords are never returned in API responses or error strings (`sanitizeError` masks `password=`/`pwd=`/`secret=`).
- **Verified Least-Privilege Accounts:**
  - **PostgreSQL:** `GRANT pg_monitor TO dbm_pg_mon;` (gracefully degrades if `pg_stat_statements` is not preloaded, emitting `db.pg_stat_statements.available = 0`).
  - **MySQL 8.0 & MariaDB 11:** `GRANT PROCESS ON *.* TO 'dbm_mon'@'%'; GRANT SELECT ON performance_schema.* TO 'dbm_mon'@'%';` (no application schema permissions required).
  - **Redis 7.4:** ACL user `ACL SETUSER dbm_reader on '>...' '+info' '+slowlog|get' '+ping'`.

---

## 5. Automated Tests & Live Multi-Engine Verification

- **Java Agent (`mvn test`):** **`Tests run: 8, Failures: 0, Errors: 0, Skipped: 0`** (includes [`PostgresSqlCommenterTest.java`](file:///Users/shivam/Desktop/APM_Tool/agent/pulsetrace-otel-extension/src/test/java/com/pulsetrace/agent/tracing/PostgresSqlCommenterTest.java)).
- **Backend (`mvn test package`):** **`Tests run: 37, Failures: 0, Errors: 0, Skipped: 0`** (`BUILD SUCCESS`), including [`Phase9M2DbmIntegrationTest.java`](file:///Users/shivam/Desktop/APM_Tool/backend/apm-server/src/test/java/com/apm/platform/server/Phase9M2DbmIntegrationTest.java) (live PostgreSQL scrape, credential masking, failure isolation on unreachable port `59999`, SQL normalizer).
- **Frontend (`npx vitest run && npm run build`):** **`Test Files 9 passed (9), Tests 25 passed (25)`** (including [`Phase9M2Pages.test.tsx`](file:///Users/shivam/Desktop/APM_Tool/frontend/src/__tests__/Phase9M2Pages.test.tsx)); `vite build` succeeded (`DatabasesPage` chunk `9.84 kB` / `3.49 kB` gzip).
- **Live Docker Verification:**
  - `apm-otel-collector-dbm`: `User=10001:10001 CapDrop=[ALL] SecurityOpt=[no-new-privileges:true] ReadonlyRootfs=true`.
  - **PostgreSQL 16 (`dbm_pg_mon`):** `scrape=OK`, `db.cache.hit_ratio_pct: 99.7`.
  - **Redis 7.4 (`dbm_reader`):** `scrape=OK`, `db.cache.hit_ratio_pct: 100.0`, `redis.used_memory_bytes: 1064216.0`.
  - **MariaDB 11 (`dbm_mon`):** `scrape=OK`, `db.connections.active: 2.0`, `db.transactions.total: 11.0`.
  - **MySQL 8.0 (`dbm_mon`):** `scrape=OK`, `db.cache.hit_ratio_pct: 93.58`, `db.connections.active: 1.0`, `db.transactions.total: 11.0`.

---

## 6. Known Limitations
- `pg_stat_statements` requires `shared_preload_libraries = 'pg_stat_statements'` in PostgreSQL; when absent, `DatabasesPage` displays an informational banner and continues collecting `pg_stat_database` and `pg_stat_activity` metrics.
