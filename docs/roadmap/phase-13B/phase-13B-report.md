# PulseTrace APM — Phase 13B Implementation Report
## Extended Database Monitoring: Oracle, Microsoft SQL Server & MongoDB

**Date:** 2026-12-18  
**Phase:** 13B — Extended DBM & Multi-Tenant Database Monitoring  
**Overall Disposition:** **PASS**  
**Branch:** `main`  
**Base HEAD:** `b780b9d` *(all changes left uncommitted per project policy)*

---

## 1. Executive Summary and Final Disposition

Phase 13B extended PulseTrace APM's Database Monitoring (DBM) platform to support **Oracle Database**, **Microsoft SQL Server**, and **MongoDB**, eliminated the hardcoded default tenant UUID in the DBM Collector pipeline, isolated scraper execution pools per database engine, added Oracle `DBMS_SESSION` / `DBMS_APPLICATION_INFO` trace correlation, and integrated all three engines into ClickHouse, Alerting, and the unified `DatabasesPage` UI.

- **Disposition:** **PASS** *(all three engines verified live against real Docker containers + ClickHouse + PostgreSQL).*

---

## 2. Initial Git Baseline and Working-Tree Preservation

- **Branch:** `main` @ `b780b9d`
- **Initial Uncommitted Entries:** `115` (all Phase 0–13A uncommitted work preserved untouched; zero `git reset`, `git clean`, commit, or push operations).

---

## 3. Architecture Decisions and Implementation Boundaries

- Preserved the established PostgreSQL `db_targets` + AES-256-GCM `NotificationSecretCrypto` + ShedLock + ClickHouse `otel_dbm_*` architecture.
- Used a hybrid approach: official JDBC/MongoDB drivers (`ojdbc11`, `mssql-jdbc`, `mongodb-driver-sync`) inside engine-isolated `DbmTargetService` / `ExtendedDbmScrapers` pools for dynamic multi-tenant target scraping, and Envoy-authenticated OTLP export for the OpenTelemetry DBM Collector.
- Kept Phase **13C** (SAML/SCIM) and Phase **13D** (canary rollouts, lock-chain graph UI, Phase 12D closure) strictly out of scope.

---

## 4. Open-Source Components and Pinned Versions

| Component | Dependency / Version | Usage |
|---|---|---|
| Oracle JDBC | `com.oracle.database.jdbc:ojdbc11:23.5.0.24.07` | Oracle connection, health, session, sysstat, tablespace & SQL scraping |
| SQL Server JDBC | `com.microsoft.sqlserver:mssql-jdbc:12.8.1.jre11` | SQL Server DMV, I/O, wait, lock & query-stats scraping |
| MongoDB Sync Driver | `org.mongodb:mongodb-driver-sync:5.2.1` | `serverStatus`, `dbStats`, `replSetGetStatus`, `$currentOp`, opt-in `system.profile` |
| Test Containers | `gvenzl/oracle-free:23.5-slim-faststart`, `mcr.microsoft.com/mssql/server:2022-CU16-ubuntu-22.04`, `mongo:7.0` | Live integration verification |

---

## 5. Oracle DBM Implementation

Implemented in [ExtendedDbmScrapers.java](file:///Users/shivam/Desktop/APM_Tool/backend/apm-control-plane/src/main/java/com/apm/platform/controlplane/service/ExtendedDbmScrapers.java):
- **Instance Health:** `v$instance` (`db_up`, `uptime_seconds`).
- **Sessions & Resource Utilization:** `v$session` (`total_sessions`, `active_sessions`, `inactive_sessions`, `blocked_sessions`, `blocking_sessions`, `waiting_sessions`, `long_running_sessions`) and `v$resource_limit` (`session_utilization_pct`).
- **System Statistics:** `v$sysstat` (`logical_reads`, `physical_reads`, `buffer_cache_hit_ratio`, `redo_size_bytes`, `user_commits`, `parse_count`, `execute_count`, `cpu_used_cs`).
- **Storage:** `dba_data_files` / `dba_free_space` (`tablespace_total_mb`, `tablespace_free_mb`, `tablespace_used_pct`).
- **Top SQL & Session Detail:** `v$sqlstats` + `v$session` (`CLIENT_IDENTIFIER`, `MODULE`, `ACTION` trace correlation).
- **Permission Visibility:** Missing view grants append to `permissionWarnings` and set `lastScrapeStatus = PARTIAL` rather than silently reporting `0`.

---

## 6. SQL Server DBM Implementation

Implemented in [ExtendedDbmScrapers.java](file:///Users/shivam/Desktop/APM_Tool/backend/apm-control-plane/src/main/java/com/apm/platform/controlplane/service/ExtendedDbmScrapers.java):
- **Instance & DB Size:** `sys.dm_os_sys_info` (`uptime_seconds`, `cpu_count`, `physical_memory_mb`), `sys.master_files` (`database_size_mb`).
- **Connections, Locks & Blocking:** `sys.dm_exec_sessions`, `sys.dm_exec_requests`, `sys.dm_tran_locks` (`active_connections`, `blocked_requests`, `blocking_sessions`, `active_locks`).
- **I/O & Wait Stats:** `sys.dm_io_virtual_file_stats` (`io_stall_ms`, `io_latency_ms`), `sys.dm_os_wait_stats` (`wait_time_ms`, `wait_count`).
- **Top Queries & Active Requests:** `sys.dm_exec_query_stats` + `sys.dm_exec_sql_text`.

---

## 7. MongoDB DBM Implementation

Implemented in [ExtendedDbmScrapers.java](file:///Users/shivam/Desktop/APM_Tool/backend/apm-control-plane/src/main/java/com/apm/platform/controlplane/service/ExtendedDbmScrapers.java):
- **Server Health & Connections:** `serverStatus` (`db_up`, `uptime_seconds`, `connections_current`, `connections_available`, `connection_utilization_pct`).
- **Operations & WiredTiger:** `opcounters` (`op_insert`, `op_query`, `op_update`, `op_delete`, `op_command`), `wiredTiger.cache` (`wt_cache_used_mb`, `wt_cache_used_pct`, `wt_cache_evictions`).
- **Database Stats & Replication:** `dbStats` (`db_size_mb`, `storage_size_mb`, `collections_count`, `indexes_count`, `objects_count`); `replSetGetStatus` (`replset_members_healthy`, `replication_lag_sec`, gracefully skipped on standalone instances).
- **Active/Slow Ops:** `$currentOp` always enabled; `system.profile` strictly **opt-in** (`profilingOptIn=true` only, never auto-enabled).

---

## 8. Least-Privilege Database Permissions

Documented least-privilege setup scripts:
- Oracle: [infra/dbm/oracle-least-privilege.sql](file:///Users/shivam/Desktop/APM_Tool/infra/dbm/oracle-least-privilege.sql) (`CREATE SESSION` + `SELECT` on `V_$*` & `DBA_TABLESPACES`/`DBA_DATA_FILES`/`DBA_FREE_SPACE`; no `SYSDBA`).
- SQL Server: [infra/dbm/sqlserver-least-privilege.sql](file:///Users/shivam/Desktop/APM_Tool/infra/dbm/sqlserver-least-privilege.sql) (`VIEW SERVER STATE`, `VIEW ANY DATABASE`, `VIEW ANY DEFINITION`, or SQL 2022 `VIEW SERVER PERFORMANCE STATE`; no `sysadmin`).
- MongoDB: [infra/dbm/mongodb-least-privilege.js](file:///Users/shivam/Desktop/APM_Tool/infra/dbm/mongodb-least-privilege.js) (`clusterMonitor` + `readAnyDatabase` on `admin`; no `root`).

---

## 9. Multi-Tenant DBM Pipeline & 10. Removal of Hardcoded Tenant Assumptions

- Removed hardcoded `pulsetrace.tenant.id: "00000000-0000-0000-0000-000000000001"` from both [deploy/helm/pulsetrace/templates/otel-collector-dbm-configmap.yaml](file:///Users/shivam/Desktop/APM_Tool/deploy/helm/pulsetrace/templates/otel-collector-dbm-configmap.yaml) and [infra/otel-collector/otel-collector-dbm.yaml](file:///Users/shivam/Desktop/APM_Tool/infra/otel-collector/otel-collector-dbm.yaml).
- Replaced direct ClickHouse export in `otel-collector-dbm` with authenticated `otlp/envoy` export (`x-apm-api-key: ${env:PULSETRACE_DBM_API_KEY}`) so **Envoy `ext_authz`** derives the authoritative `X-PulseTrace-Tenant-Id`.
- Wired `PULSETRACE_DBM_API_KEY` in [otel-collector-dbm-deployment.yaml](file:///Users/shivam/Desktop/APM_Tool/deploy/helm/pulsetrace/templates/otel-collector-dbm-deployment.yaml) and [infra/docker-compose.yml](file:///Users/shivam/Desktop/APM_Tool/infra/docker-compose.yml).
- Added `DbmTargetService.requireOwned(tenantId, targetId)` in [DbmController.java](file:///Users/shivam/Desktop/APM_Tool/backend/apm-control-plane/src/main/java/com/apm/platform/controlplane/api/DbmController.java) to prevent cross-tenant target/telemetry access.

---

## 11. Scraper Isolation and Scheduling

In [DbmTargetService.java](file:///Users/shivam/Desktop/APM_Tool/backend/apm-control-plane/src/main/java/com/apm/platform/controlplane/service/DbmTargetService.java):
- Replaced the shared 4-thread executor with **4 isolated bounded `ThreadPoolExecutor`s** (`coreEngineExecutor`, `oracleExecutor`, `sqlServerExecutor`, `mongoExecutor` — `2` threads each, `ArrayBlockingQueue<>(64)`, `AbortPolicy`).
- Added per-target circuit breaker (`CIRCUIT_FAILURE_THRESHOLD=3`, `CIRCUIT_OPEN_SEC=30`), `4s` connect / `5s` query timeouts, and Micrometer metrics (`pulsetrace_dbm_scrape_duration_seconds`, `pulsetrace_dbm_scrape_errors_total`).

---

## 12. Credential Management

- Extended [V12__phase13b_extended_dbm.sql](file:///Users/shivam/Desktop/APM_Tool/backend/apm-control-plane/src/main/resources/db/migration/V12__phase13b_extended_dbm.sql) (`tls_enabled`, `profiling_opt_in`, `permission_warnings`) and [DbTargetEntity.java](file:///Users/shivam/Desktop/APM_Tool/backend/apm-control-plane/src/main/java/com/apm/platform/controlplane/domain/DbTargetEntity.java).
- Passwords remain AES-256-GCM encrypted at rest via `NotificationSecretCrypto`, never returned in API responses (`hasPassword` boolean only), and scrubbed from error logs.

---

## 13. ClickHouse Schemas and Query Normalization

- Added [infra/clickhouse/migrations/007_phase13b_extended_dbm.sql](file:///Users/shivam/Desktop/APM_Tool/infra/clickhouse/migrations/007_phase13b_extended_dbm.sql) creating `otel_dbm_metrics_1h` (`SummingMergeTree`, `ORDER BY (tenant_id, target_id, engine, metric_name, bucket_1h)`, 90-day TTL) + `otel_dbm_metrics_1h_mv`.
- Extended [DbmSqlNormalizer.java](file:///Users/shivam/Desktop/APM_Tool/backend/apm-control-plane/src/main/java/com/apm/platform/controlplane/service/DbmSqlNormalizer.java) with `normalizeForEngine` and `normalizeMongoCommand` (handles Oracle `q'[...]'`, SQL Server `N'...'`, and MongoDB JSON literal/PII redaction).

---

## 14. Oracle Session-Context Correlation

- Added opt-in [OracleSessionContextHelper.java](file:///Users/shivam/Desktop/APM_Tool/agent/pulsetrace-otel-extension/src/main/java/com/pulsetrace/agent/tracing/OracleSessionContextHelper.java) using `DBMS_SESSION.SET_IDENTIFIER` and `DBMS_APPLICATION_INFO.SET_MODULE` (preserving Oracle shared-pool cursor caching without SQL comments) and `clearSessionContext` on pool return.
- Verified live against Oracle Free + HikariCP: `V$SESSION` showed `CLIENT_IDENTIFIER`, `MODULE`, and `ACTION`, and all three cleared cleanly on pool cleanup.

---

## 15. Backend APIs and Frontend UI

- Updated [DbmControlDtos.java](file:///Users/shivam/Desktop/APM_Tool/backend/apm-control-plane/src/main/java/com/apm/platform/controlplane/api/dto/DbmControlDtos.java), [client.ts](file:///Users/shivam/Desktop/APM_Tool/frontend/src/api/client.ts), and [DatabasesPage.tsx](file:///Users/shivam/Desktop/APM_Tool/frontend/src/pages/DatabasesPage.tsx) with `ORACLE` (`1521`), `SQLSERVER` (`1433`), `MONGODB` (`27017`), TLS & Mongo profiling switches, `permissionWarnings` banner, and engine-specific KPI cards (`null` / `—` when unavailable, never `0`).

---

## 16. Alerting Integration

Added 8 tenant-scoped DBM alert signals in [ClickHouseAlertQueryService.java](file:///Users/shivam/Desktop/APM_Tool/backend/apm-storage/src/main/java/com/apm/platform/storage/clickhouse/ClickHouseAlertQueryService.java):
`DBM_ORACLE_SESSION_UTILIZATION_PCT`, `DBM_ORACLE_TABLESPACE_USED_PCT`, `DBM_ORACLE_BLOCKING_SESSIONS`, `DBM_SQLSERVER_BLOCKED_REQUESTS`, `DBM_SQLSERVER_IO_LATENCY_MS`, `DBM_MONGODB_CONNECTION_UTILIZATION_PCT`, `DBM_MONGODB_REPLICATION_LAG_SEC`, `DBM_MONGODB_WT_CACHE_USED_PCT`.

---

## 17. OpAMP Integration & 18. Deployment / Test Infrastructure

- Preserved Phase 13A OpAMP (`opamp.enabled: false` default).
- Added [infra/docker-compose.dbm-test.yml](file:///Users/shivam/Desktop/APM_Tool/infra/docker-compose.dbm-test.yml) for reproducible local Oracle Free, SQL Server 2022, and MongoDB 7.0 testing (torn down after verification).

---

## 19. Exact Test Results and Live Database Evidence

- **Live Database Integration (`Phase13BLiveDbIntegrationTest` with `PULSETRACE_RUN_LIVE_DBM_TESTS=true`):** `1/1 PASS` (`25.12s`) — verified live connection tests, scrapes, ClickHouse metric persistence (`db_up`, `active_sessions`, `active_connections`, `connections_current`), and HikariCP + Oracle `V$SESSION` correlation/cleanup against:
  - `gvenzl/oracle-free:23.5-slim-faststart`
  - `mcr.microsoft.com/mssql/server:2022-CU16-ubuntu-22.04`
  - `mongo:7.0`
- **Backend Unit & Isolation Tests (`Phase13BExtendedDbmTest` + `Phase9M2DbmIntegrationTest`):** `3/3 PASS` + `2/2 PASS` (`6/6` total with live test, `0` failures, `0` skipped).
- **Java Agent Tests (`mvn -f agent/pom.xml test`):** `PASS` (including `OracleSessionContextHelperTest`).
- **Frontend (`Phase9M2Pages.test.tsx` + `npm run build`):** `1/1 PASS`, production build `PASS` (`9.92s`).
- **Helm & Compose:** `helm lint` (`0` failed), `docker compose config -q` (`PASS`).

---

## 20. Performance and Resource Measurements

- Engine pools are strictly bounded (`2` threads, `64` queue capacity per engine) with `4s` connect / `5s` query timeouts.
- Combined live test across Oracle Free, SQL Server 2022, and MongoDB 7.0 completed in `25.12s`.
- Local test DB memory footprints: Oracle Free (`2560m` limit), SQL Server 2022 (`1536m` limit), MongoDB 7.0 (`512m` limit).

---

## 21. Security Verification

- Cross-tenant `GET /overview`, `/queries`, `/sessions`, and `DELETE /targets/{id}` return `404 Not Found` (`Phase13BExtendedDbmTest`).
- Raw passwords are never returned in API JSON (`hasPassword` only) and are AES-256-GCM encrypted in PostgreSQL.
- MongoDB `system.profile` is disabled by default (`profilingOptIn=false`).

---

## 22. Known Limitations and Unresolved Risks

- Live MongoDB container ran as standalone (`replSetGetStatus` graceful skip verified; multi-node replica-set lag test requires a replica-set Compose topology).
- Detailed wait-state / lock-chain graph UI remains scoped to **Phase 13D**.

---

## 23. Unified Feature Inventory Updates

Updated [unified-feature-inventory.md](file:///Users/shivam/Desktop/APM_Tool/docs/roadmap/unified-feature-inventory.md) to mark **Oracle Database Independent DBM**, **SQL Server & MongoDB Independent DBM**, and **App-to-DB Trace Correlation (Oracle Context)** as **Implemented** *(Phase 13B)*.

---

## 24. Explicit Scope Confirmation

**Confirmed:** Phase **13C** (SAML 2.0 / SCIM 2.0) and Phase **13D** (canary rollouts, deep lock-chain UI, Phase 12D closure) were **NOT** implemented.
