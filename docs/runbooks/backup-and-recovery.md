# PulseTrace APM — Backup & Disaster Recovery Runbook

## 1. Overview

PulseTrace stores state in two databases:
1. **PostgreSQL (`apm_control`):** Authoritative control-plane metadata (applications, environments, API keys, agent configs, dashboards, alert rules, notification channels, DBM targets, synthetic monitors, and append-only `audit_events`).
2. **ClickHouse (`apm_telemetry`):** Time-series telemetry (spans, RED rollups, metrics, logs, RUM events, DBM queries/metrics, synthetic runs, and materialized views).

---

## 2. Automated Backup Scripts

All backup scripts live in `infra/scripts/` and read credentials from `infra/.env` (never committed, never printed). Backups are written under `backups/` (`0700` directory, `0600` files, gitignored).

| Script | Responsibility | Retention Default |
|---|---|---|
| `infra/scripts/backup-postgres.sh` | `pg_dump --format=custom --no-owner --no-acl` + SHA-256 + `pg_restore --list` verification | `RETENTION_DAYS=7` |
| `infra/scripts/backup-clickhouse.sh` | Consistent DDL (`SHOW CREATE DATABASE/TABLE`) + `Native` gzip data export + `tar -tzf` & SHA-256 verification | `RETENTION_DAYS=7` |
| `infra/scripts/backup-all.sh` | Runs both independently; exits nonzero if either fails | `RETENTION_DAYS=7` |
| `infra/scripts/verify-restore-isolated.sh` | Spins up ephemeral isolated Docker containers, restores latest PG + CH backups, validates tables/rows/FKs, and cleans up | N/A |

### Manual & Scheduled Execution

```bash
# Run full backup
./infra/scripts/backup-all.sh

# Example daily cron (02:00 UTC)
0 2 * * * cd /opt/pulsetrace && RETENTION_DAYS=14 ./infra/scripts/backup-all.sh >> /var/log/pulsetrace-backup.log 2>&1
```

> **Security Note:** Backups produced by these scripts are **not encrypted at rest** by the script itself. For production deployments, sync `backups/` to encrypted off-host object storage (e.g., S3 with SSE-KMS or GCS CMEK) or an encrypted filesystem volume.

---

## 3. RPO / RTO Targets vs. Measured Baseline

| Store | Proposed Production Target | Current Strategy | Measured Isolated Restore (Dev Dataset) |
|---|---|---|---|
| **PostgreSQL (`apm_control`)** | RPO <= 60s (WAL archiving) / <= 24h (logical); RTO <= 30m | `pg_basebackup` + continuous WAL archiving (`archive_mode=on`, `wal_level=replica`) + daily `pg_dump` | `4s` logical (`10A`); `14s` PITR WAL replay (`verify-postgres-pitr.sh`, 4 WAL segments) |
| **ClickHouse (`apm_telemetry`)** | RPO <= 24h (logical) / HA 2-replica sync; RTO <= 2h | `ReplicatedMergeTree` + 3-node ClickHouse Keeper (`values-prod.yaml`) + daily `Native` gzip export | `22s` isolated restore (`10A`); live 3-Keeper + 2-Replica failover verified (`verify-clickhouse-ha.sh`) |

> **Kubernetes Production Tooling Evaluation (`pgBackRest` vs `WAL-G`):** For S3/GCS-backed Kubernetes production clusters, **pgBackRest** (or **CloudNativePG** with `barman-cloud`) is recommended over raw `cp`-based WAL archiving due to built-in parallel compression, incremental backups, backup expiration, and S3/GCS encryption. `WAL-G` is a lighter single-binary alternative. The PulseTrace Helm chart enables `wal_level=replica` and `archive_mode=on` directly in `postgres-statefulset.yaml` (`values-prod.yaml`) so either local PVC archiving or `pgBackRest`/`WAL-G` `archive_command` integration works without container image changes.

---

## 4. Recovery Procedures

### 4.1 Prerequisites
- Target database credentials (`POSTGRES_USER`, `POSTGRES_PASSWORD`, `CLICKHOUSE_USER`, `CLICKHOUSE_PASSWORD`).
- Verified `.dump` / `.tar.gz` and matching `.sha256` checksum files.
- **Safety Rule:** Always verify the target container/database before restoring. Never overwrite a live production database without first taking a pre-restore snapshot.

### 4.2 PostgreSQL Recovery
1. Verify checksum: `(cd backups/postgres && shasum -a 256 -c <file>.dump.sha256)`
2. Ensure target PostgreSQL instance is running and empty/recreated:
   ```bash
   docker exec -i -e PGPASSWORD="${POSTGRES_PASSWORD}" apm-postgres \
     pg_restore -U "${POSTGRES_USER}" -d "${POSTGRES_DB}" --clean --if-exists --no-owner --no-acl < backups/postgres/<file>.dump
   ```
3. Validate table count, foreign keys, and `flyway_schema_history`.

### 4.3 ClickHouse Recovery
1. Verify checksum and extract archive to a secure temp directory (`umask 077`):
   ```bash
   (cd backups/clickhouse && shasum -a 256 -c <file>.tar.gz.sha256)
   mkdir -p /tmp/ch-restore && tar -xzf backups/clickhouse/<file>.tar.gz -C /tmp/ch-restore
   ```
2. Apply database and base table DDLs (`ddl/000_database.sql`, `ddl/100_table_*.sql`) before loading `data/*.native.gz`.
3. Load each `data/<table>.native.gz` via `gzip -dc | clickhouse-client --query "INSERT INTO <table> FORMAT Native"`.
4. Apply view and materialized view DDLs (`ddl/200_view_*.sql`) last so MVs do not double-aggregate historical rows during load.

### 4.4 Full Platform Recovery Sequence
1. Restore **PostgreSQL** first (control-plane metadata & API keys).
2. Restore **ClickHouse** second (telemetry tables & materialized views).
3. Start `apm-server` (Spring Boot) and verify `/actuator/health` and Flyway validation.
4. Start `infra/docker-compose.yml` (`envoy`, Collectors, `alertmanager`, `synthetic-runner`) and run `./infra/scripts/diagnose-platform.sh`.

---

## 5. Failure Scenarios & Data-Loss Considerations
- **Collector outage / ClickHouse down > 120s:** `otel-collector` `file_storage` (`bbolt`, `512 MiB`, `max_elapsed_time: 120s`) will drop telemetry batches once retry window or queue size is exceeded.
- **Logical backup RPO window:** Telemetry ingested between the last backup and a catastrophic storage loss cannot be recovered by daily logical backups alone; add WAL archiving (`pgBackRest`) for PostgreSQL PITR and ClickHouse Keeper + `ReplicatedMergeTree` for HA.
