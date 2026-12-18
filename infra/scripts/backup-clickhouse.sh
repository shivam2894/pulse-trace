#!/usr/bin/env bash
set -euo pipefail

# PulseTrace APM — ClickHouse Consistent Logical Backup & Integrity Verification
# Exports database DDL, tables (Native+gzip), and materialized views without copying live data dirs.

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
ENV_FILE="${ROOT_DIR}/infra/.env"
if [[ -f "${ENV_FILE}" ]]; then
  set -a
  # shellcheck disable=SC1090
  source "${ENV_FILE}"
  set +a
fi

CH_CONTAINER="${CH_CONTAINER:-apm-clickhouse}"
CH_DB="${CLICKHOUSE_DB:-apm_telemetry}"
CH_USER="${CLICKHOUSE_USER:-apm_ch_user}"
CH_PASS="${CLICKHOUSE_PASSWORD:-}"
BACKUP_ROOT="${BACKUP_DIR:-${ROOT_DIR}/backups}"
CH_BACKUP_DIR="${BACKUP_ROOT}/clickhouse"
RETENTION_DAYS="${RETENTION_DAYS:-7}"

if [[ -z "${CH_PASS}" ]]; then
  echo "[ch-backup] ERROR: CLICKHOUSE_PASSWORD is not set." >&2
  exit 1
fi

umask 077
mkdir -p "${CH_BACKUP_DIR}"
chmod 700 "${BACKUP_ROOT}" "${CH_BACKUP_DIR}"

TS="$(date -u +%Y%m%dT%H%M%SZ)"
STAGE_DIR="${CH_BACKUP_DIR}/.stage-${TS}"
ARCHIVE_FILE="${CH_BACKUP_DIR}/pulsetrace-ch-${CH_DB}-${TS}.tar.gz"
SHA_FILE="${ARCHIVE_FILE}.sha256"

cleanup() {
  rm -rf "${STAGE_DIR}"
}
trap cleanup EXIT

mkdir -p "${STAGE_DIR}/ddl" "${STAGE_DIR}/data"

ch_query() {
  local sql="$1"
  docker exec -e CLICKHOUSE_PASSWORD="${CH_PASS}" "${CH_CONTAINER}" \
    clickhouse-client --user "${CH_USER}" --password "${CH_PASS}" --query "${sql}"
}

echo "[ch-backup] Exporting schema and data for database=${CH_DB} container=${CH_CONTAINER}..."

ch_query "SHOW CREATE DATABASE \`${CH_DB}\` FORMAT TSVRaw" > "${STAGE_DIR}/ddl/000_database.sql"

TABLES_RAW="$(ch_query "SELECT name, engine FROM system.tables WHERE database = '${CH_DB}' ORDER BY if(engine = 'MaterializedView', 2, if(engine = 'View', 3, 1)), name FORMAT TSVRaw")"

TABLE_COUNT=0
MV_COUNT=0
while IFS=$'\t' read -r tbl engine; do
  [[ -z "${tbl}" ]] && continue
  if [[ "${engine}" == "MaterializedView" || "${engine}" == "View" ]]; then
    MV_COUNT=$((MV_COUNT + 1))
    ch_query "SHOW CREATE TABLE \`${CH_DB}\`.\`${tbl}\` FORMAT TSVRaw" > "${STAGE_DIR}/ddl/200_view_${tbl}.sql"
  else
    TABLE_COUNT=$((TABLE_COUNT + 1))
    ch_query "SHOW CREATE TABLE \`${CH_DB}\`.\`${tbl}\` FORMAT TSVRaw" > "${STAGE_DIR}/ddl/100_table_${tbl}.sql"
    ch_query "SELECT * FROM \`${CH_DB}\`.\`${tbl}\` FORMAT Native" | gzip -c > "${STAGE_DIR}/data/${tbl}.native.gz"
  fi
done <<< "${TABLES_RAW}"

if [[ "${TABLE_COUNT}" -lt 1 ]]; then
  echo "[ch-backup] ERROR: No tables found in ClickHouse database ${CH_DB}." >&2
  exit 1
fi

cat > "${STAGE_DIR}/manifest.json" <<EOF
{
  "database": "${CH_DB}",
  "container": "${CH_CONTAINER}",
  "timestampUtc": "${TS}",
  "tableCount": ${TABLE_COUNT},
  "viewCount": ${MV_COUNT}
}
EOF

tar -czf "${ARCHIVE_FILE}" -C "${STAGE_DIR}" .
chmod 600 "${ARCHIVE_FILE}"

# Integrity checks: SHA-256 + gzip/tar archive test
(cd "${CH_BACKUP_DIR}" && shasum -a 256 "$(basename "${ARCHIVE_FILE}")" > "$(basename "${SHA_FILE}")")
chmod 600 "${SHA_FILE}"
(cd "${CH_BACKUP_DIR}" && shasum -a 256 -c "$(basename "${SHA_FILE}")" >/dev/null)
tar -tzf "${ARCHIVE_FILE}" >/dev/null

# Retention cleanup strictly within CH_BACKUP_DIR
if [[ "${RETENTION_DAYS}" =~ ^[0-9]+$ ]] && [[ "${RETENTION_DAYS}" -gt 0 ]]; then
  find "${CH_BACKUP_DIR}" -maxdepth 1 -type f -name "pulsetrace-ch-*.tar.gz*" -mtime "+${RETENTION_DAYS}" -delete
fi

SIZE_BYTES="$(wc -c < "${ARCHIVE_FILE}" | tr -d ' ')"
echo "[ch-backup] SUCCESS: file=${ARCHIVE_FILE} size=${SIZE_BYTES}B tables=${TABLE_COUNT} views=${MV_COUNT}"
