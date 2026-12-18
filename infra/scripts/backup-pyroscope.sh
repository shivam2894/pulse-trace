#!/usr/bin/env bash
set -euo pipefail

# PulseTrace APM — Pyroscope Backup & Restore Helper
# Backs up and restores the Pyroscope TSDB/block volume (infra_apm_pyroscope_data)
# without exposing tenant credentials or secrets.

VOLUME_NAME="${PYROSCOPE_VOLUME:-infra_apm_pyroscope_data}"
BACKUP_DIR="${BACKUP_DIR:-/Users/shivam/Desktop/APM_Tool/backups/pyroscope}"
mkdir -p "${BACKUP_DIR}"

if [ "${1:-}" = "--restore" ]; then
  ARCHIVE="${2:?Usage: $0 --restore <archive.tar.gz>}"
  [ -f "${ARCHIVE}" ] || { echo "Archive not found: ${ARCHIVE}" >&2; exit 1; }
  if [ -f "${ARCHIVE}.sha256" ]; then
    (cd "$(dirname "${ARCHIVE}")" && shasum -a 256 -c "$(basename "${ARCHIVE}.sha256")")
  fi
  T0=$(date +%s)
  docker run --rm -v "${VOLUME_NAME}:/var/lib/pyroscope" -v "$(cd "$(dirname "${ARCHIVE}")" && pwd):/backup:ro" \
    alpine:3.20 sh -c "rm -rf /var/lib/pyroscope/* && tar -xzf /backup/$(basename "${ARCHIVE}") -C /var/lib/pyroscope"
  T1=$(date +%s)
  echo "PYROSCOPE_RESTORE_OK volume=${VOLUME_NAME} elapsed_sec=$((T1 - T0))"
  exit 0
fi

STAMP=$(date -u +%Y%m%dT%H%M%SZ)
OUT_FILE="${BACKUP_DIR}/pyroscope-${STAMP}.tar.gz"
T0=$(date +%s)
docker run --rm -v "${VOLUME_NAME}:/var/lib/pyroscope:ro" -v "${BACKUP_DIR}:/backup" \
  alpine:3.20 sh -c "tar -czf /backup/$(basename "${OUT_FILE}") -C /var/lib/pyroscope ."
(cd "${BACKUP_DIR}" && shasum -a 256 "$(basename "${OUT_FILE}")" > "$(basename "${OUT_FILE}").sha256")
T1=$(date +%s)
echo "PYROSCOPE_BACKUP_OK file=${OUT_FILE} elapsed_sec=$((T1 - T0))"
