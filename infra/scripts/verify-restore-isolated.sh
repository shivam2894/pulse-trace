#!/usr/bin/env bash
set -euo pipefail

# PulseTrace APM — Isolated Disposable Restore Verification
# NEVER touches live/dev apm-postgres or apm-clickhouse containers.
# Spins up ephemeral containers, restores latest verified backups, checks schemas & rows, and cleans up.

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
BACKUP_ROOT="${BACKUP_DIR:-${ROOT_DIR}/backups}"
PG_BACKUP="${1:-$(ls -t "${BACKUP_ROOT}/postgres"/pulsetrace-pg-*.dump 2>/dev/null | head -n 1 || true)}"
CH_BACKUP="${2:-$(ls -t "${BACKUP_ROOT}/clickhouse"/pulsetrace-ch-*.tar.gz 2>/dev/null | head -n 1 || true)}"

if [[ -z "${PG_BACKUP}" || ! -f "${PG_BACKUP}" ]]; then
  echo "[restore-verify] ERROR: No PostgreSQL backup found." >&2
  exit 1
fi
if [[ -z "${CH_BACKUP}" || ! -f "${CH_BACKUP}" ]]; then
  echo "[restore-verify] ERROR: No ClickHouse backup found." >&2
  exit 1
fi

PG_TEST_CONTAINER="pulsetrace-restore-test-pg-$$"
CH_TEST_CONTAINER="pulsetrace-restore-test-ch-$$"
WORK_DIR="$(mktemp -d)"

cleanup() {
  docker rm -f "${PG_TEST_CONTAINER}" >/dev/null 2>&1 || true
  docker rm -f "${CH_TEST_CONTAINER}" >/dev/null 2>&1 || true
  rm -rf "${WORK_DIR}"
}
trap cleanup EXIT

echo "=== [1/2] PostgreSQL Isolated Restore Verification ==="
(cd "$(dirname "${PG_BACKUP}")" && shasum -a 256 -c "$(basename "${PG_BACKUP}").sha256")

PG_START="$(date +%s)"
docker run -d --name "${PG_TEST_CONTAINER}" \
  -e POSTGRES_DB=apm_control \
  -e POSTGRES_USER=apm_restore_test \
  -e POSTGRES_PASSWORD=ephemeral_restore_pw \
  postgres:16-alpine >/dev/null

for _ in $(seq 1 30); do
  if docker exec "${PG_TEST_CONTAINER}" pg_isready -U apm_restore_test -d apm_control >/dev/null 2>&1; then
    break
  fi
  sleep 1
done

docker exec -i -e PGPASSWORD=ephemeral_restore_pw "${PG_TEST_CONTAINER}" \
  pg_restore -U apm_restore_test -d apm_control --no-owner --no-acl --exit-on-error < "${PG_BACKUP}"

PG_TABLES="$(docker exec -e PGPASSWORD=ephemeral_restore_pw "${PG_TEST_CONTAINER}" \
  psql -U apm_restore_test -d apm_control -tAc "SELECT count(*) FROM information_schema.tables WHERE table_schema='public';")"
PG_TENANTS="$(docker exec -e PGPASSWORD=ephemeral_restore_pw "${PG_TEST_CONTAINER}" \
  psql -U apm_restore_test -d apm_control -tAc "SELECT count(*) FROM tenants;")"
PG_APPS="$(docker exec -e PGPASSWORD=ephemeral_restore_pw "${PG_TEST_CONTAINER}" \
  psql -U apm_restore_test -d apm_control -tAc "SELECT count(*) FROM applications;")"
PG_AUDIT="$(docker exec -e PGPASSWORD=ephemeral_restore_pw "${PG_TEST_CONTAINER}" \
  psql -U apm_restore_test -d apm_control -tAc "SELECT count(*) FROM audit_events;")"
PG_FKS="$(docker exec -e PGPASSWORD=ephemeral_restore_pw "${PG_TEST_CONTAINER}" \
  psql -U apm_restore_test -d apm_control -tAc "SELECT count(*) FROM information_schema.table_constraints WHERE constraint_type='FOREIGN KEY' AND table_schema='public';")"
PG_END="$(date +%s)"
PG_DURATION=$((PG_END - PG_START))

echo "[pg-restore] tables=${PG_TABLES} foreign_keys=${PG_FKS} tenants=${PG_TENANTS} applications=${PG_APPS} audit_events=${PG_AUDIT} duration_s=${PG_DURATION}"
if [[ "${PG_TABLES}" -lt 10 || "${PG_TENANTS}" -lt 1 ]]; then
  echo "[pg-restore] ERROR: Expected tables or tenant records missing." >&2
  exit 1
fi

echo "=== [2/2] ClickHouse Isolated Restore Verification ==="
(cd "$(dirname "${CH_BACKUP}")" && shasum -a 256 -c "$(basename "${CH_BACKUP}").sha256")
tar -xzf "${CH_BACKUP}" -C "${WORK_DIR}"

CH_START="$(date +%s)"
docker run -d --name "${CH_TEST_CONTAINER}" \
  -e CLICKHOUSE_DB=apm_telemetry \
  -e CLICKHOUSE_USER=apm_ch_restore \
  -e CLICKHOUSE_PASSWORD=ephemeral_ch_pw \
  -e CLICKHOUSE_DEFAULT_ACCESS_MANAGEMENT=1 \
  clickhouse/clickhouse-server:25.12.5 >/dev/null

READY_STREAK=0
for _ in $(seq 1 40); do
  if docker exec "${CH_TEST_CONTAINER}" clickhouse-client --user apm_ch_restore --password ephemeral_ch_pw --query "SELECT 1" >/dev/null 2>&1; then
    READY_STREAK=$((READY_STREAK + 1))
    if [[ "${READY_STREAK}" -ge 2 ]]; then
      break
    fi
  else
    READY_STREAK=0
  fi
  sleep 1
done

sed 's/^CREATE DATABASE /CREATE DATABASE IF NOT EXISTS /' "${WORK_DIR}/ddl/000_database.sql" | \
  docker exec -i "${CH_TEST_CONTAINER}" clickhouse-client --user apm_ch_restore --password ephemeral_ch_pw --multiquery

for ddl in "${WORK_DIR}"/ddl/100_table_*.sql; do
  [[ -e "${ddl}" ]] || continue
  docker exec -i "${CH_TEST_CONTAINER}" clickhouse-client --user apm_ch_restore --password ephemeral_ch_pw --database apm_telemetry --multiquery < "${ddl}"
done

for data_file in "${WORK_DIR}"/data/*.native.gz; do
  [[ -e "${data_file}" ]] || continue
  tbl="$(basename "${data_file}" .native.gz)"
  if [[ "$(gzip -dc "${data_file}" | head -c 1 | wc -c)" -gt 0 ]]; then
    gzip -dc "${data_file}" | docker exec -i "${CH_TEST_CONTAINER}" \
      clickhouse-client --user apm_ch_restore --password ephemeral_ch_pw --database apm_telemetry \
      --query "INSERT INTO \`apm_telemetry\`.\`${tbl}\` FORMAT Native"
  fi
done

for ddl in "${WORK_DIR}"/ddl/200_view_*.sql; do
  [[ -e "${ddl}" ]] || continue
  docker exec -i "${CH_TEST_CONTAINER}" clickhouse-client --user apm_ch_restore --password ephemeral_ch_pw --database apm_telemetry --multiquery < "${ddl}"
done

CH_TABLES="$(docker exec "${CH_TEST_CONTAINER}" clickhouse-client --user apm_ch_restore --password ephemeral_ch_pw --query "SELECT count() FROM system.tables WHERE database='apm_telemetry' AND engine NOT IN ('View','MaterializedView')")"
CH_VIEWS="$(docker exec "${CH_TEST_CONTAINER}" clickhouse-client --user apm_ch_restore --password ephemeral_ch_pw --query "SELECT count() FROM system.tables WHERE database='apm_telemetry' AND engine IN ('View','MaterializedView')")"
CH_TRACES="$(docker exec "${CH_TEST_CONTAINER}" clickhouse-client --user apm_ch_restore --password ephemeral_ch_pw --query "SELECT count() FROM apm_telemetry.otel_traces")"
CH_RED="$(docker exec "${CH_TEST_CONTAINER}" clickhouse-client --user apm_ch_restore --password ephemeral_ch_pw --query "SELECT count() FROM apm_telemetry.otel_service_red_1m")"
CH_LOGS="$(docker exec "${CH_TEST_CONTAINER}" clickhouse-client --user apm_ch_restore --password ephemeral_ch_pw --query "SELECT count() FROM apm_telemetry.otel_logs")"
CH_END="$(date +%s)"
CH_DURATION=$((CH_END - CH_START))

echo "[ch-restore] tables=${CH_TABLES} views=${CH_VIEWS} traces=${CH_TRACES} red_1m=${CH_RED} logs=${CH_LOGS} duration_s=${CH_DURATION}"
if [[ "${CH_TABLES}" -lt 20 || "${CH_VIEWS}" -lt 10 ]]; then
  echo "[ch-restore] ERROR: Expected ClickHouse tables or materialized views missing." >&2
  exit 1
fi

echo "=== Restore Verification PASSED (PG=${PG_DURATION}s, CH=${CH_DURATION}s) ==="
