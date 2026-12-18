#!/usr/bin/env bash
set -euo pipefail

# PulseTrace APM — PostgreSQL Logical Backup & Integrity Verification
# Never prints or embeds credentials.

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
ENV_FILE="${ROOT_DIR}/infra/.env"
if [[ -f "${ENV_FILE}" ]]; then
  set -a
  # shellcheck disable=SC1090
  source "${ENV_FILE}"
  set +a
fi

PG_CONTAINER="${PG_CONTAINER:-apm-postgres}"
PG_DB="${POSTGRES_DB:-apm_control}"
PG_USER="${POSTGRES_USER:-apm_user}"
PG_PASS="${POSTGRES_PASSWORD:-}"
BACKUP_ROOT="${BACKUP_DIR:-${ROOT_DIR}/backups}"
PG_BACKUP_DIR="${BACKUP_ROOT}/postgres"
RETENTION_DAYS="${RETENTION_DAYS:-7}"

if [[ -z "${PG_PASS}" ]]; then
  echo "[pg-backup] ERROR: POSTGRES_PASSWORD is not set." >&2
  exit 1
fi

umask 077
mkdir -p "${PG_BACKUP_DIR}"
chmod 700 "${BACKUP_ROOT}" "${PG_BACKUP_DIR}"

TS="$(date -u +%Y%m%dT%H%M%SZ)"
OUT_FILE="${PG_BACKUP_DIR}/pulsetrace-pg-${PG_DB}-${TS}.dump"
TMP_FILE="${OUT_FILE}.tmp"
SHA_FILE="${OUT_FILE}.sha256"
META_FILE="${OUT_FILE}.meta.json"

cleanup() {
  rm -f "${TMP_FILE}"
}
trap cleanup EXIT

echo "[pg-backup] Starting pg_dump for database=${PG_DB} container=${PG_CONTAINER}..."
docker exec -e PGPASSWORD="${PG_PASS}" "${PG_CONTAINER}" \
  pg_dump -U "${PG_USER}" -d "${PG_DB}" --format=custom --no-owner --no-acl > "${TMP_FILE}"

if [[ ! -s "${TMP_FILE}" ]]; then
  echo "[pg-backup] ERROR: Backup file is empty." >&2
  exit 1
fi

mv "${TMP_FILE}" "${OUT_FILE}"
chmod 600 "${OUT_FILE}"

# Integrity check 1: SHA-256 checksum
(cd "${PG_BACKUP_DIR}" && shasum -a 256 "$(basename "${OUT_FILE}")" > "$(basename "${SHA_FILE}")")
chmod 600 "${SHA_FILE}"
(cd "${PG_BACKUP_DIR}" && shasum -a 256 -c "$(basename "${SHA_FILE}")" >/dev/null)

# Integrity check 2: Verify pg_restore TOC listing
TOC_COUNT="$(docker exec -i "${PG_CONTAINER}" pg_restore --list < "${OUT_FILE}" | grep -c -v '^;' || true)"
if [[ "${TOC_COUNT}" -lt 1 ]]; then
  echo "[pg-backup] ERROR: pg_restore --list returned 0 objects." >&2
  exit 1
fi

SIZE_BYTES="$(wc -c < "${OUT_FILE}" | tr -d ' ')"
cat > "${META_FILE}" <<EOF
{
  "database": "${PG_DB}",
  "container": "${PG_CONTAINER}",
  "timestampUtc": "${TS}",
  "file": "$(basename "${OUT_FILE}")",
  "sizeBytes": ${SIZE_BYTES},
  "tocObjects": ${TOC_COUNT}
}
EOF
chmod 600 "${META_FILE}"

# Retention cleanup strictly within PG_BACKUP_DIR
if [[ "${RETENTION_DAYS}" =~ ^[0-9]+$ ]] && [[ "${RETENTION_DAYS}" -gt 0 ]]; then
  find "${PG_BACKUP_DIR}" -maxdepth 1 -type f -name "pulsetrace-pg-*.dump*" -mtime "+${RETENTION_DAYS}" -delete
fi

echo "[pg-backup] SUCCESS: file=${OUT_FILE} size=${SIZE_BYTES}B toc_objects=${TOC_COUNT}"
