#!/usr/bin/env bash
set -euo pipefail

# Renders PulseTrace ClickHouse migrations (001-006) into production HA DDL
# using ON CLUSTER '{cluster}' and ReplicatedMergeTree / ReplicatedAggregatingMergeTree.
# Preserves tenant_id-leading ORDER BY keys, PARTITION BY, TTL, and Materialized View TO targets.

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)"
MIGRATIONS_DIR="${ROOT_DIR}/infra/clickhouse/migrations"
CLUSTER_NAME="${CLICKHOUSE_CLUSTER:-pulsetrace_cluster}"
DB_NAME="${CLICKHOUSE_DB:-apm_telemetry}"

python3 - "${MIGRATIONS_DIR}" "${CLUSTER_NAME}" "${DB_NAME}" <<'PY'
import glob
import os
import re
import sys

mig_dir, cluster, db = sys.argv[1], sys.argv[2], sys.argv[3]
files = sorted(glob.glob(os.path.join(mig_dir, "*.sql")))
if not files:
    sys.exit(f"No SQL migrations found in {mig_dir}")

print(f"-- Auto-generated ClickHouse HA DDL for cluster={cluster} db={db}")
print(f"CREATE DATABASE IF NOT EXISTS {db} ON CLUSTER '{cluster}';\n")

for path in files:
    print(f"-- Source: {os.path.basename(path)}")
    with open(path, "r", encoding="utf-8") as f:
        sql = f.read()

    # Remove standalone CREATE DATABASE lines (handled above with ON CLUSTER)
    sql = re.sub(r"CREATE DATABASE IF NOT EXISTS\s+\w+\s*;\s*\n?", "", sql)

    # Add ON CLUSTER to CREATE TABLE and CREATE MATERIALIZED VIEW
    sql = re.sub(
        r"CREATE TABLE IF NOT EXISTS\s+([a-zA-Z0-9_.]+)",
        rf"CREATE TABLE IF NOT EXISTS \1 ON CLUSTER '{cluster}'",
        sql,
    )
    sql = re.sub(
        r"CREATE MATERIALIZED VIEW IF NOT EXISTS\s+([a-zA-Z0-9_.]+)",
        rf"CREATE MATERIALIZED VIEW IF NOT EXISTS \1 ON CLUSTER '{cluster}'",
        sql,
    )

    # Replace MergeTree() and AggregatingMergeTree() with Replicated equivalents
    # Track the most recent table name for deterministic ZooKeeper/Keeper paths.
    out_lines = []
    current_table = "unknown"
    for line in sql.splitlines():
        m_tbl = re.search(r"CREATE TABLE IF NOT EXISTS\s+(?:[a-zA-Z0-9_]+\.)?([a-zA-Z0-9_]+)", line)
        if m_tbl:
            current_table = m_tbl.group(1)
        line = re.sub(
            r"ENGINE\s*=\s*AggregatingMergeTree\(\s*\)",
            f"ENGINE = ReplicatedAggregatingMergeTree('/clickhouse/tables/{{shard}}/{db}/{current_table}', '{{replica}}')",
            line,
        )
        line = re.sub(
            r"ENGINE\s*=\s*MergeTree\(\s*\)",
            f"ENGINE = ReplicatedMergeTree('/clickhouse/tables/{{shard}}/{db}/{current_table}', '{{replica}}')",
            line,
        )
        out_lines.append(line)
    print("\n".join(out_lines))
    print("")
PY
