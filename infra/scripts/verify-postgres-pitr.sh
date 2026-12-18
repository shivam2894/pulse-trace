#!/usr/bin/env bash
set -euo pipefail

# PulseTrace APM — Disposable PostgreSQL Base Backup + Continuous WAL Archiving + PITR Verification
# Tests real Point-In-Time Recovery on isolated disposable containers (never touches apm-postgres).

PG_IMAGE="${PG_IMAGE:-postgres:16-alpine}"
TEST_ID="$(date -u +%s)"
NET_NAME="pt-pitr-net-${TEST_ID}"
SRC_CONTAINER="pt-pitr-src-${TEST_ID}"
DST_CONTAINER="pt-pitr-dst-${TEST_ID}"
WORK_DIR="/tmp/pulsetrace-pitr-test-${TEST_ID}"
PG_USER="apm_user"
PG_PASS="pitr_test_secret"
PG_DB="apm_control"

cleanup() {
  docker rm -f "${SRC_CONTAINER}" "${DST_CONTAINER}" >/dev/null 2>&1 || true
  docker network rm "${NET_NAME}" >/dev/null 2>&1 || true
  rm -rf "${WORK_DIR}" >/dev/null 2>&1 || true
}
trap cleanup EXIT

mkdir -p "${WORK_DIR}/wal_archive" "${WORK_DIR}/basebackup" "${WORK_DIR}/restore_data"
chmod -R 777 "${WORK_DIR}"

docker network create "${NET_NAME}" >/dev/null

echo "[pitr] 1. Starting disposable source PostgreSQL with wal_level=replica & archive_mode=on..."
docker run -d --name "${SRC_CONTAINER}" --network "${NET_NAME}" \
  -e POSTGRES_DB="${PG_DB}" -e POSTGRES_USER="${PG_USER}" -e POSTGRES_PASSWORD="${PG_PASS}" \
  -v "${WORK_DIR}/wal_archive:/wal_archive" \
  "${PG_IMAGE}" \
  -c wal_level=replica \
  -c archive_mode=on \
  -c "archive_command=test ! -f /wal_archive/%f && cp %p /wal_archive/%f" \
  -c max_wal_senders=4 \
  -c archive_timeout=5 >/dev/null

for _ in $(seq 1 30); do
  if docker exec "${SRC_CONTAINER}" pg_isready -U "${PG_USER}" -d "${PG_DB}" >/dev/null 2>&1; then
    break
  fi
  sleep 1
done

echo "[pitr] 2. Creating test table and inserting baseline row..."
docker exec -e PGPASSWORD="${PG_PASS}" "${SRC_CONTAINER}" psql -U "${PG_USER}" -d "${PG_DB}" -c \
  "CREATE TABLE pitr_events (id INT PRIMARY KEY, label TEXT, created_at TIMESTAMPTZ DEFAULT now()); INSERT INTO pitr_events (id, label) VALUES (1, 'before_base_backup');" >/dev/null

echo "[pitr] 3. Taking physical base backup via pg_basebackup..."
T0=$(date +%s)
docker exec -e PGPASSWORD="${PG_PASS}" "${SRC_CONTAINER}" \
  pg_basebackup -U "${PG_USER}" -D /tmp/basebackup -Ft -z -P -X stream >/dev/null
docker cp "${SRC_CONTAINER}:/tmp/basebackup/." "${WORK_DIR}/basebackup/"

echo "[pitr] 4. Inserting post-backup valid row (id=2), capturing recovery target timestamp, then simulating accidental DROP/DELETE..."
docker exec -e PGPASSWORD="${PG_PASS}" "${SRC_CONTAINER}" psql -U "${PG_USER}" -d "${PG_DB}" -c \
  "INSERT INTO pitr_events (id, label) VALUES (2, 'after_backup_valid');" >/dev/null
TARGET_TIME=$(docker exec -e PGPASSWORD="${PG_PASS}" "${SRC_CONTAINER}" psql -U "${PG_USER}" -d "${PG_DB}" -Atc \
  "SELECT to_char(clock_timestamp() AT TIME ZONE 'UTC', 'YYYY-MM-DD HH24:MI:SS.US+00');")
sleep 2
docker exec -e PGPASSWORD="${PG_PASS}" "${SRC_CONTAINER}" psql -U "${PG_USER}" -d "${PG_DB}" -c \
  "DELETE FROM pitr_events; INSERT INTO pitr_events (id, label) VALUES (999, 'accidental_corruption');" >/dev/null
docker exec -e PGPASSWORD="${PG_PASS}" "${SRC_CONTAINER}" psql -U "${PG_USER}" -d "${PG_DB}" -c \
  "SELECT pg_switch_wal();" >/dev/null
sleep 2

WAL_COUNT=$(find "${WORK_DIR}/wal_archive" -type f | wc -l | tr -d ' ')
echo "[pitr] Archived WAL segments: ${WAL_COUNT}, Target PITR timestamp: ${TARGET_TIME}"

echo "[pitr] 5. Restoring base backup + replaying WAL to ${TARGET_TIME} in isolated container..."
tar -xzf "${WORK_DIR}/basebackup/base.tar.gz" -C "${WORK_DIR}/restore_data"
if [[ -f "${WORK_DIR}/basebackup/pg_wal.tar.gz" ]]; then
  mkdir -p "${WORK_DIR}/restore_data/pg_wal"
  tar -xzf "${WORK_DIR}/basebackup/pg_wal.tar.gz" -C "${WORK_DIR}/restore_data/pg_wal"
fi
touch "${WORK_DIR}/restore_data/recovery.signal"
cat >> "${WORK_DIR}/restore_data/postgresql.auto.conf" <<EOF
restore_command = 'cp /wal_archive/%f %p'
recovery_target_time = '${TARGET_TIME}'
recovery_target_inclusive = true
recovery_target_action = 'promote'
EOF
chmod 700 "${WORK_DIR}/restore_data"

docker run -d --name "${DST_CONTAINER}" --network "${NET_NAME}" \
  -e PGDATA=/var/lib/postgresql/data_pitr \
  -v "${WORK_DIR}/restore_data:/var/lib/postgresql/data_pitr" \
  -v "${WORK_DIR}/wal_archive:/wal_archive:ro" \
  "${PG_IMAGE}" >/dev/null

for _ in $(seq 1 30); do
  if docker exec "${DST_CONTAINER}" pg_isready -U "${PG_USER}" -d "${PG_DB}" >/dev/null 2>&1; then
    IN_RECOVERY=$(docker exec -e PGPASSWORD="${PG_PASS}" "${DST_CONTAINER}" psql -U "${PG_USER}" -d "${PG_DB}" -Atc "SELECT pg_is_in_recovery();" 2>/dev/null || echo "t")
    if [[ "${IN_RECOVERY}" == "f" ]]; then
      break
    fi
  fi
  sleep 1
done
T1=$(date +%s)
RTO_SECONDS=$((T1 - T0))

ROWS=$(docker exec -e PGPASSWORD="${PG_PASS}" "${DST_CONTAINER}" psql -U "${PG_USER}" -d "${PG_DB}" -Atc \
  "SELECT id || ':' || label FROM pitr_events ORDER BY id;")
echo "[pitr] Restored rows:"
echo "${ROWS}"

if echo "${ROWS}" | grep -q "1:before_base_backup" && echo "${ROWS}" | grep -q "2:after_backup_valid" && ! echo "${ROWS}" | grep -q "999:accidental_corruption"; then
  echo "[pitr] PASS: Point-In-Time Recovery restored pre-corruption state accurately (RTO=${RTO_SECONDS}s, WAL_SEGMENTS=${WAL_COUNT})."
else
  echo "[pitr] FAIL: Restored rows did not match expected PITR state!" >&2
  exit 1
fi
