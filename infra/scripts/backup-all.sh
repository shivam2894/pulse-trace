#!/usr/bin/env bash
set -uo pipefail

# PulseTrace APM — Backup Orchestrator
# Runs PostgreSQL and ClickHouse backups independently and fails if either fails.

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

PG_STATUS="FAILED"
CH_STATUS="FAILED"
OVERALL_RC=0

if "${SCRIPT_DIR}/backup-postgres.sh"; then
  PG_STATUS="SUCCESS"
else
  PG_STATUS="FAILED"
  OVERALL_RC=1
fi

if "${SCRIPT_DIR}/backup-clickhouse.sh"; then
  CH_STATUS="SUCCESS"
else
  CH_STATUS="FAILED"
  OVERALL_RC=1
fi

echo "=== PulseTrace Backup Summary ==="
echo "PostgreSQL: ${PG_STATUS}"
echo "ClickHouse: ${CH_STATUS}"

exit "${OVERALL_RC}"
