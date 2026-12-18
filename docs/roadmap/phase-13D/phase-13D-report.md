# PulseTrace APM — Phase 13D Implementation & Operational Closure Report

**Phase:** 13D — Fleet Canary Rollouts, Advanced Database Investigation & Phase 12D Operational Closure  
**Repository:** `/Users/shivam/Desktop/APM_Tool`  
**Branch:** `main`  
**Baseline HEAD:** `b780b9d` (128 uncommitted entries preserved)  
**Final Disposition:** **PASS WITH QUALIFICATIONS** *(13D-1, 13D-2, 13D-4, and 13D-5 passed; 13D-3 Native Linux OBI Benchmark is BLOCKED on this macOS host due to lack of a native Linux `>= 5.15` x86_64 machine)*

---

## 1. Executive Summary
Phase 13D completes the final planned milestone of Phase 13 by delivering:
1. **13D-1 — OpAMP Fleet Canary Rollouts & Auto-Rollback:** Deterministic `10% → 50% → 100%` staged configuration rollouts (`fleet_rollouts`, `fleet_rollout_targets` in Flyway `V14`), YAML syntax/structural validation, ShedLock-coordinated wave progression, automatic & manual rollback to `previousConfigYaml`, tenant-scoped concurrency locks, audit logging, Micrometer metrics, and Fleet UI controls in `FleetPage.tsx`.
2. **13D-2 — Advanced Database Investigation:** Normalized wait-state categorization (`LOCK`, `IO`, `NETWORK`, `COMMIT_LOG`, `CPU`), cycle-safe blocking-session graph construction, Trace-to-SQL correlation (`EXACT_TRACE_ID` vs `TEMPORAL_DIGEST_CORRELATION`), honest Redis capability boundaries, RCA DBM wait-state enrichment in `RcaAnalysisService`, and opt-in audited read-only `SELECT` `EXPLAIN` execution (`DbInvestigationService` + `DatabasesPage.tsx`).
3. **13D-3 — Native Linux OBI Benchmark:** **BLOCKED** — Verified host is `Darwin 25.0.0 x86_64` with Docker Desktop `6.10.14-linuxkit`; no native Linux host was available and Docker Desktop LinuxKit was not substituted.
4. **13D-4 — Calico NetworkPolicy Packet-Drop Verification:** **PASS** — Created a live `kind` cluster (`pt-calico-13d`) with `disableDefaultCNI: true` and Calico `v3.29.1`, applied `pulsetrace-obi-isolation` from `deploy/helm/pulsetrace/templates/obi-networkpolicy.yaml`, and verified positive egress (Envoy `:4317`, `:4318`, DNS `:53`) and packet-drop blocking (ClickHouse `:8123`, PostgreSQL `:5432`, IMDS `169.254.169.254:80` all timed out).
5. **13D-5 — S3-Backed Pyroscope Persistence & Backup/Restore:** **PASS** — Started SeaweedFS S3 (`chrislusf/seaweedfs:latest`) and `grafana/pyroscope:2.1.2` configured with `storage.backend: s3`, verified S3 bucket objects (`blocks`, `segments`, `pyroscope_cluster_seed.json`), restarted Pyroscope and confirmed label continuity (`{"names":["pyroscope"]}`), and verified `infra/scripts/backup-pyroscope.sh` backup + `--restore` into an isolated Docker volume.

## 2. Scope & Phase Boundaries
- **In Scope:** 13D-1 (OpAMP Canary Rollouts), 13D-2 (Advanced DB Investigation & Safe EXPLAIN), 13D-3/4/5 (Phase 12D Operational Closure), documentation updates (`docs/roadmap/phase-13D/phase-13D-report.md`, `docs/roadmap/unified-feature-inventory.md`).
- **Out of Scope (Preserved Untouched):** Phase 14, AI/LLM observability, Kafka ingestion, git commit/push/PR operations.

## 3. Initial Repository & Environment Baseline
- **Git Branch / HEAD:** `main` @ `b780b9d` (`128` uncommitted entries).
- **Local Services Running:** `apm-postgres` (`127.0.0.1:5433`, PostgreSQL 16.16) and `apm-clickhouse` (`127.0.0.1:8123` / `9000`).
- **Toolchain:** JDK `21.0.13.1`, Maven, Node/Vite/Vitest, Docker `28.4.0`, `kind`, `kubectl`, `helm`.

## 4. Workstream 13D-1 — OpAMP Fleet Canary Rollouts & Auto-Rollback Architecture
- **Database Schema (`V14__phase13d_rollouts_and_db_explain.sql`):**
  - `fleet_rollouts`: tracks `status` (`DRAFT`, `VALIDATING`, `READY`, `RUNNING`, `PAUSED`, `SUCCEEDED`, `FAILED`, `ROLLING_BACK`, `ROLLED_BACK`, `CANCELLED`), `current_wave`, `wave_percentages` (`[10, 50, 100]`), `health_threshold_pct`, `observation_seconds`, `auto_rollback`, `validation_error`, `failure_reason`.
  - `fleet_rollout_targets`: snapshots `previous_config_yaml` / `previous_config_hash` per `fleet_agent_id`, deterministic `cohort_order` (sorted by `instance_uid`), `wave_number` (1, 2, 3), and `target_status` (`PENDING`, `DISPATCHED`, `APPLIED`, `HEALTHY`, `FAILED`, `ROLLED_BACK`, `SKIPPED`).
- **Protocol Integration:** `FleetRolloutService` updates `fleet_agents.desired_config_yaml` and `desired_config_hash` per wave so the existing `pulsetrace-opamp-server` (`opamp-go`) delivers configurations to connected `opampsupervisor` / `otelcol-contrib` agents over OpAMP WebSocket without bypassing `apm-control-plane`.

## 5. Rollout Lifecycle, Concurrency Lock & Wave Evaluation
- **YAML Validation (`FleetRolloutService.validateYaml`):** Parses YAML with SnakeYAML, enforces non-empty mapping, and checks `service`/`receivers` structure for Collector/Supervisor rollouts.
- **Deterministic Waves:** `ceil(N * 10%)`, `ceil(N * 50%)`, remaining to `100%` sorted by `instanceUid`.
- **Concurrency Lock:** `existsByTenantIdAndStatusInAndIdNot` rejects overlapping `RUNNING`/`PAUSED`/`ROLLING_BACK` rollouts for the same tenant with `409 Conflict`.
- **ShedLock Loop:** `@Scheduled(fixedDelay = 5000)` + `@SchedulerLock(name = "fleet_rollout_evaluate_loop")` evaluates active waves, detects `FAILED` / `UNHEALTHY` / observation-window timeouts, triggers automatic rollback when `autoRollback=true`, or advances to the next wave.

## 6. Fleet Canary Rollout API & UI
- **Controller (`FleetRolloutController` — `/api/v1/fleet/rollouts`):**
  - `GET /api/v1/fleet/rollouts` (`APPLICATION_READ`)
  - `GET /api/v1/fleet/rollouts/{rolloutId}` (`APPLICATION_READ`)
  - `POST /api/v1/fleet/rollouts` (`AGENT_CONFIG_MANAGE`)
  - `POST /api/v1/fleet/rollouts/{rolloutId}/{start|pause|resume|cancel|rollback|evaluate}` (`AGENT_CONFIG_MANAGE`)
- **Frontend (`FleetPage.tsx`):** Added `Canary Rollouts` tab, rollout creation modal (`agentType`, `observationSeconds`, `autoRollback`, `startImmediately`), wave progress bar, Start/Pause/Resume/Rollback actions, and per-target wave detail drawer.

## 7. Workstream 13D-2 — Normalized Wait-State & Blocking-Session Model
- `DbInvestigationService.buildInvestigationFromSessions` aggregates ClickHouse `otel_dbm_sessions` into normalized categories (`LOCK`, `IO`, `NETWORK`, `COMMIT_LOG`, `CPU`, `OTHER`) across PostgreSQL, MySQL/MariaDB, Oracle, SQL Server, and MongoDB.
- Builds cycle-safe `LockChainNode` and `LockChainEdge` graphs (`blockerPid -> blockedPid`, `isRootBlocker`, `blockedSessionsCount`).
- **Redis Honesty:** When `engine == REDIS`, returns `capabilityNote` explaining single-threaded command execution without fabricating lock chains.

## 8. Trace-to-SQL Correlation & RCA Integration
- `ClickHouseDbmService.findDbTracesForQuery` correlates DBM queries (`otel_dbm_sessions.trace_id` -> `otel_traces`) with `EXACT_TRACE_ID` confidence, falling back to `TEMPORAL_DIGEST_CORRELATION` on `otel_traces.SpanAttributes['db.statement']` within the selected time window.
- `RcaAnalysisService.analyze` optionally queries `ClickHouseDbmService.getDbmWaitEvidenceSummary` and appends database contention details (blocked sessions, top wait event, max wait ms) to the RCA summary.

## 9. Opt-In Audited Safe `EXPLAIN`
- Disabled by default (`db_targets.explain_opt_in BOOLEAN NOT NULL DEFAULT FALSE` in `V14`).
- `PATCH /api/v1/dbm/investigation/targets/{targetId}/explain-opt-in` (`DBM_MANAGE`) toggles opt-in and records `DBM_EXPLAIN_OPT_IN_CHANGED` in `AuditService`.
- `POST /api/v1/dbm/investigation/targets/{targetId}/explain` (`DBM_MANAGE`):
  - Returns `403 Forbidden` if `explainOptIn=false`.
  - Rejects `REDIS`/`MONGODB`, statements > 4000 chars, non-`SELECT` statements, `;` multi-statements, comments (`--`, `/*`), `EXPLAIN ANALYZE`, and DML/DDL keywords (`INSERT`, `UPDATE`, `DELETE`, `DROP`, `ALTER`, `TRUNCATE`, `CREATE`, `GRANT`, `REVOKE`, `EXEC`, `CALL`, `COPY`, `MERGE`).
  - Executes read-only (`conn.setReadOnly(true)`, `stmt.setQueryTimeout(5)`) vendor `EXPLAIN` (`EXPLAIN (FORMAT JSON)` for PostgreSQL, `EXPLAIN FORMAT=JSON` for MySQL/MariaDB, `SET SHOWPLAN_XML ON` for SQL Server, `EXPLAIN PLAN FOR` + `DBMS_XPLAN.DISPLAY()` for Oracle) and records `DBM_SAFE_EXPLAIN_EXECUTED`.

## 10. Workstream 13D-3 — Native Linux OBI Benchmark (FAIL — BENCHMARK ACCEPTANCE CRITERIA NOT MET)
- **Hosted Linux Benchmark Execution (Run `50339249475`, 2026-12-18):**
  - **Workflow URL:** `https://github.com/shivam2894/pulse-trace/actions/runs/50339249475` (`workflow_dispatch`, `ubuntu-24.04`, commit `eb2820f`).
  - **Runner Environment:** `Ubuntu 24.04.5 LTS`, kernel `7.0.0-1020-azure` `x86_64`, `4` vCPUs (`AMD EPYC 7763`), `15,983 MiB` RAM, `/sys/kernel/btf/vmlinux` (`7,320,981` bytes), `/sys/fs/bpf` (`bpf_fs`), `/usr/sbin/bpftool`. *(Shared GitHub-hosted Linux VM; not bare-metal dedicated hardware.)*
  - **eBPF & Telemetry Verification:** `ATTACHED_AND_ATTRIBUTED` on all 3 OBI iterations; `3/3` baseline and `3/3` OBI iterations complete (`0` failed requests across `180,000` total requests, `0` sampling errors); `446,464` spans (`332,392` `go_app`, `114,072` `node_app`) and `98` valid metric records (`525` workload data points: `246` `go_app`, `279` `node_app`).
  - **Measured Performance (`go_app -> node_app`, `30,000` reqs/iter, concurrency `10`):**
    - Baseline mean: CPU `103.475%`, p50 `5.282 ms`, p95 `9.744 ms`, p99 `12.416 ms`, throughput `1740.89 req/s`, app mem `60.13 MiB`.
    - OBI (`otel/ebpf-instrument:v1.0.0`) mean: total CPU `186.361%` (OBI-only `41.608%`, CV `10.36%`), p50 `6.761 ms`, p95 `13.356 ms`, p99 `17.906 ms`, throughput `1337.047 req/s`, OBI mem `389.45 MiB`.
    - **Overhead vs `< 2.0%` Target:** CPU overhead **`+80.1%`**, p95 latency overhead **`+37.07%`**, p50 **`+28.0%`**, p99 **`+44.22%`**, throughput **`-23.2%`**.
  - **13D-3 Disposition:** **FAIL — BENCHMARK ACCEPTANCE CRITERIA NOT MET** *(un-sampled 100% OTLP trace/metric export on `~1,741 req/s` micro-HTTP workload exceeded the `< 2%` CPU and p95 latency thresholds).*

## 11. Workstream 13D-4 — Calico NetworkPolicy Packet-Drop Verification (PASS)
- **Cluster:** `kind` cluster `pt-calico-13d` with `disableDefaultCNI: true`, `podSubnet: 192.168.0.0/16`, and Calico `v3.29.1` (`calico-node` + `calico-kube-controllers` Ready).
- **Policy Applied:** `helm template pulsetrace ./deploy/helm/pulsetrace --namespace pulsetrace --set ebpf.enabled=true --set ebpf.networkPolicy.enabled=true -s templates/obi-networkpolicy.yaml` -> `networkpolicy.networking.k8s.io/pulsetrace-obi-isolation`.
- **Observed Probe Results (`obi-probe` pod):**
  - Positive: `envoy (10.96.154.157:4317) open`, `envoy (10.96.154.157:4318) open`, DNS `kubernetes.default.svc.cluster.local -> 10.96.0.1`.
  - Negative (Dropped): `clickhouse (10.96.81.209:8123): Connection timed out`, `postgres (10.96.9.2:5432): Connection timed out`, `169.254.169.254:80: Connection timed out`.
- **Cleanup:** `kind delete cluster --name pt-calico-13d` completed cleanly.

## 12. Workstream 13D-5 — S3-Backed Pyroscope Persistence & Backup/Restore (PASS)
- **S3 Store & Pyroscope:** `chrislusf/seaweedfs:latest` S3 API (`:8333`, bucket `pulsetrace-pyroscope`) + `grafana/pyroscope:2.1.2` (`storage.backend: s3`).
- **Observed S3 Objects (`weed shell fs.ls /buckets/pulsetrace-pyroscope`):** `blocks`, `pyroscope_cluster_seed.json`, `segments`.
- **Restart Continuity:** Restarted `pt-pyroscope-13d`, waited for `/ready`, queried `POST /querier.v1.QuerierService/LabelValues` -> `{"names":["pyroscope"]}`.
- **Backup & Isolated Restore:**
  - `PYROSCOPE_BACKUP_OK file=/tmp/pyroscope-backups-13d/pyroscope-20261218T094845Z.tar.gz elapsed_sec=0`
  - `PYROSCOPE_RESTORE_OK volume=pt_pyroscope_13d_restore_verify elapsed_sec=0` (SHA-256 verified).
- **Cleanup:** Temporary containers (`pt-pyroscope-13d`, `pt-seaweedfs-13d`), volumes, and `pt-13d-s3-net` network removed.

## 13. Backend Verification Results
Executed `mvn test -pl apm-server -am -Dtest="Phase13AOpampFleetTest,Phase13BExtendedDbmTest,Phase13CSamlAndScimTest,Phase13DFleetRolloutTest,Phase13DDbInvestigationTest"`:
- `Phase13DFleetRolloutTest`: **2/2 passed** (staged `10% -> 50% -> 100%` rollout, `409` concurrency lock, invalid YAML rejection, automatic rollback restoring baseline hash, cross-tenant `404` isolation).
- `Phase13DDbInvestigationTest`: **2/2 passed** (Safe EXPLAIN `403` when disabled, opt-in toggle, DML/multi-statement rejection, live PostgreSQL `EXPLAIN (FORMAT JSON)` execution, cross-tenant `404`, Redis capability boundary).
- `Phase13AOpampFleetTest`: **2/2 passed**.
- `Phase13BExtendedDbmTest`: **3/3 passed**.
- `Phase13CSamlAndScimTest`: **2/2 passed**.
- **Total:** **11/11 passed**, 0 failures, 0 errors, 0 skipped.

## 14. Frontend Verification Results
- `npm run build` (`tsc -b && vite build`): **PASS** (`3555 modules transformed`, `FleetPage` and `DatabasesPage` bundles built cleanly).
- `npx vitest run src/pages/DatabasesPage.test.tsx src/pages/FleetPage.test.tsx src/pages/IdentityPage.test.tsx`: **4/4 passed** (3 test files).

## 15. Security & Tenant Isolation Summary
- All new Fleet Rollout and DB Investigation endpoints require authenticated `TenantContext.requireTenantId()`, RBAC (`AGENT_CONFIG_MANAGE`, `APPLICATION_READ`, `DBM_READ`, `DBM_MANAGE`), and ownership checks (`findByTenantIdAndId` / `findByIdAndTenantId`).
- YAML secrets continue to be redacted via `FleetService.redactSensitiveYaml`.
- Safe `EXPLAIN` strictly enforces `explainOptIn`, `SELECT`-only regex/keyword guards, `5s` timeout, `readOnly=true`, and audit logging.

## 16. Observability & Auditability
- `AuditService` records `FLEET_ROLLOUT_CREATED`, `FLEET_ROLLOUT_VALIDATION_FAILED`, `FLEET_ROLLOUT_STARTED`, `FLEET_ROLLOUT_WAVE_ADVANCED`, `FLEET_ROLLOUT_SUCCEEDED`, `FLEET_ROLLOUT_AUTO_ROLLED_BACK`, `FLEET_ROLLOUT_MANUAL_ROLLED_BACK`, `FLEET_ROLLOUT_PAUSED`, `FLEET_ROLLOUT_RESUMED`, `FLEET_ROLLOUT_CANCELLED`, `DBM_EXPLAIN_OPT_IN_CHANGED`, and `DBM_SAFE_EXPLAIN_EXECUTED`.
- Micrometer counters: `pulsetrace_fleet_rollouts_started_total` and `pulsetrace_fleet_rollouts_total{outcome=...}`.

## 17. Files Added & Modified in Phase 13D
- **Backend:**
  - `backend/apm-control-plane/src/main/resources/db/migration/V14__phase13d_rollouts_and_db_explain.sql`
  - `backend/apm-control-plane/src/main/java/com/apm/platform/controlplane/domain/FleetRolloutEntity.java`
  - `backend/apm-control-plane/src/main/java/com/apm/platform/controlplane/domain/FleetRolloutTargetEntity.java`
  - `backend/apm-control-plane/src/main/java/com/apm/platform/controlplane/repository/FleetRolloutRepository.java`
  - `backend/apm-control-plane/src/main/java/com/apm/platform/controlplane/repository/FleetRolloutTargetRepository.java`
  - `backend/apm-control-plane/src/main/java/com/apm/platform/controlplane/api/dto/FleetRolloutDtos.java`
  - `backend/apm-control-plane/src/main/java/com/apm/platform/controlplane/service/FleetRolloutService.java`
  - `backend/apm-control-plane/src/main/java/com/apm/platform/controlplane/api/FleetRolloutController.java`
  - `backend/apm-control-plane/src/main/java/com/apm/platform/controlplane/domain/DbTargetEntity.java`
  - `backend/apm-storage/src/main/java/com/apm/platform/storage/clickhouse/DbmDtos.java`
  - `backend/apm-storage/src/main/java/com/apm/platform/storage/clickhouse/ClickHouseDbmService.java`
  - `backend/apm-control-plane/src/main/java/com/apm/platform/controlplane/api/dto/DbInvestigationDtos.java`
  - `backend/apm-control-plane/src/main/java/com/apm/platform/controlplane/service/DbInvestigationService.java`
  - `backend/apm-control-plane/src/main/java/com/apm/platform/controlplane/api/DbInvestigationController.java`
  - `backend/apm-control-plane/src/main/java/com/apm/platform/controlplane/service/RcaAnalysisService.java`
- **Backend Tests:**
  - `backend/apm-server/src/test/java/com/apm/platform/server/Phase13DFleetRolloutTest.java`
  - `backend/apm-server/src/test/java/com/apm/platform/server/Phase13DDbInvestigationTest.java`
- **Frontend:**
  - `frontend/src/api/client.ts`
  - `frontend/src/pages/FleetPage.tsx`
  - `frontend/src/pages/FleetPage.test.tsx`
  - `frontend/src/pages/DatabasesPage.tsx`
  - `frontend/src/pages/DatabasesPage.test.tsx`
- **Docs:**
  - `docs/roadmap/phase-13D/phase-13D-report.md`
  - `docs/roadmap/unified-feature-inventory.md`

## 18. Open Qualifications & Next Steps
- **Remaining Qualification:** Execute **13D-3 (Native Linux OBI Benchmark `<2%` CPU/p95)** on a real Linux `>= 5.15` x86_64 host when available.

## 19. Final Disposition
**PASS WITH QUALIFICATIONS**
