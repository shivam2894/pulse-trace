#!/usr/bin/env bash
set -euo pipefail

# PulseTrace APM — Disposable 3-Keeper + 2-ClickHouse HA Replication & Failover Verification
# Verifies Keeper quorum, ON CLUSTER ReplicatedMergeTree / ReplicatedAggregatingMergeTree DDL,
# node failure during writes, and automatic replica catch-up on recovery.

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)"
TEST_ID="$(date -u +%s)"
NET_NAME="pt-ch-ha-${TEST_ID}"
WORK_DIR="/tmp/pulsetrace-ch-ha-${TEST_ID}"
CH_IMAGE="${CH_IMAGE:-clickhouse/clickhouse-server:25.12.5}"
KEEPER_IMAGE="${KEEPER_IMAGE:-clickhouse/clickhouse-keeper:25.12.5}"

cleanup() {
  for c in ch-k1 ch-k2 ch-k3 ch-n1 ch-n2; do
    docker rm -f "${c}-${TEST_ID}" >/dev/null 2>&1 || true
  done
  docker network rm "${NET_NAME}" >/dev/null 2>&1 || true
  rm -rf "${WORK_DIR}" >/dev/null 2>&1 || true
}
trap cleanup EXIT

mkdir -p "${WORK_DIR}/keeper" "${WORK_DIR}/ch"
docker network create "${NET_NAME}" >/dev/null

for idx in 1 2 3; do
  cat > "${WORK_DIR}/keeper/keeper-${idx}.xml" <<EOF
<clickhouse>
    <logger><level>warning</level><console>true</console></logger>
    <listen_host>0.0.0.0</listen_host>
    <keeper_server>
        <tcp_port>9181</tcp_port>
        <server_id>${idx}</server_id>
        <log_storage_path>/var/lib/clickhouse-keeper/coordination/log</log_storage_path>
        <snapshot_storage_path>/var/lib/clickhouse-keeper/coordination/snapshots</snapshot_storage_path>
        <coordination_settings>
            <operation_timeout_ms>10000</operation_timeout_ms>
            <session_timeout_ms>30000</session_timeout_ms>
            <raft_logs_level>warning</raft_logs_level>
        </coordination_settings>
        <raft_configuration>
            <server><id>1</id><hostname>ch-k1-${TEST_ID}</hostname><port>9234</port></server>
            <server><id>2</id><hostname>ch-k2-${TEST_ID}</hostname><port>9234</port></server>
            <server><id>3</id><hostname>ch-k3-${TEST_ID}</hostname><port>9234</port></server>
        </raft_configuration>
    </keeper_server>
</clickhouse>
EOF
  docker run -d --name "ch-k${idx}-${TEST_ID}" --network "${NET_NAME}" \
    -v "${WORK_DIR}/keeper/keeper-${idx}.xml:/etc/clickhouse-keeper/keeper_config.xml:ro" \
    "${KEEPER_IMAGE}" \
    clickhouse-keeper --config-file=/etc/clickhouse-keeper/keeper_config.xml >/dev/null
done

echo "[ch-ha] Waiting for 3-node ClickHouse Keeper quorum..."
sleep 5

for idx in 1 2; do
  cat > "${WORK_DIR}/ch/cluster-${idx}.xml" <<EOF
<clickhouse>
    <listen_host>0.0.0.0</listen_host>
    <macros>
        <cluster>pulsetrace_cluster</cluster>
        <shard>01</shard>
        <replica>ch-n${idx}</replica>
    </macros>
    <remote_servers>
        <pulsetrace_cluster>
            <shard>
                <internal_replication>true</internal_replication>
                <replica><host>ch-n1-${TEST_ID}</host><port>9000</port></replica>
                <replica><host>ch-n2-${TEST_ID}</host><port>9000</port></replica>
            </shard>
        </pulsetrace_cluster>
    </remote_servers>
    <zookeeper>
        <node><host>ch-k1-${TEST_ID}</host><port>9181</port></node>
        <node><host>ch-k2-${TEST_ID}</host><port>9181</port></node>
        <node><host>ch-k3-${TEST_ID}</host><port>9181</port></node>
    </zookeeper>
</clickhouse>
EOF
  docker run -d --name "ch-n${idx}-${TEST_ID}" --network "${NET_NAME}" \
    -e CLICKHOUSE_DB=apm_telemetry -e CLICKHOUSE_USER=apm_ch_user -e CLICKHOUSE_PASSWORD=ch_ha_secret \
    -e CLICKHOUSE_DEFAULT_ACCESS_MANAGEMENT=1 \
    -v "${WORK_DIR}/ch/cluster-${idx}.xml:/etc/clickhouse-server/config.d/cluster.xml:ro" \
    "${CH_IMAGE}" >/dev/null
done

for idx in 1 2; do
  for _ in $(seq 1 30); do
    if docker exec "ch-n${idx}-${TEST_ID}" clickhouse-client -u apm_ch_user --password ch_ha_secret -q "SELECT 1" >/dev/null 2>&1; then
      break
    fi
    sleep 1
  done
done

echo "[ch-ha] Applying rendered HA DDL (001-006 + ReplicatedMergeTree)..."
"${ROOT_DIR}/infra/clickhouse/scripts/render-ha-ddl.sh" > "${WORK_DIR}/ha-ddl.sql"
# Pre-create otel_traces / otel_logs / otel_metrics_gauge / otel_metrics_sum stubs required by MVs 002-004
docker exec -i "ch-n1-${TEST_ID}" clickhouse-client -u apm_ch_user --password ch_ha_secret -n <<'SQL'
CREATE DATABASE IF NOT EXISTS apm_telemetry ON CLUSTER 'pulsetrace_cluster';
CREATE TABLE IF NOT EXISTS apm_telemetry.otel_traces ON CLUSTER 'pulsetrace_cluster' (
    Timestamp DateTime64(9, 'UTC'),
    TraceId String,
    SpanId String,
    ParentSpanId String,
    TraceState String,
    SpanName LowCardinality(String),
    SpanKind LowCardinality(String),
    ServiceName LowCardinality(String),
    ResourceAttributes Map(LowCardinality(String), String),
    ScopeName String,
    ScopeVersion String,
    SpanAttributes Map(LowCardinality(String), String),
    Duration UInt64,
    StatusCode LowCardinality(String),
    StatusMessage String,
    Events Nested (Timestamp DateTime64(9, 'UTC'), Name LowCardinality(String), Attributes Map(LowCardinality(String), String)),
    Links Nested (TraceId String, SpanId String, TraceState String, Attributes Map(LowCardinality(String), String))
) ENGINE = ReplicatedMergeTree('/clickhouse/tables/{shard}/apm_telemetry/otel_traces', '{replica}')
PARTITION BY toYYYYMMDD(Timestamp)
ORDER BY (ServiceName, SpanName, Timestamp);

CREATE TABLE IF NOT EXISTS apm_telemetry.otel_logs ON CLUSTER 'pulsetrace_cluster' (
    Timestamp DateTime64(9, 'UTC'),
    TraceId String,
    SpanId String,
    ServiceName LowCardinality(String),
    SeverityText LowCardinality(String),
    Body String,
    ResourceAttributes Map(LowCardinality(String), String),
    LogAttributes Map(LowCardinality(String), String)
) ENGINE = ReplicatedMergeTree('/clickhouse/tables/{shard}/apm_telemetry/otel_logs', '{replica}')
PARTITION BY toYYYYMMDD(Timestamp)
ORDER BY (ServiceName, Timestamp);

CREATE TABLE IF NOT EXISTS apm_telemetry.otel_metrics_gauge ON CLUSTER 'pulsetrace_cluster' (
    ResourceAttributes Map(LowCardinality(String), String),
    ServiceName LowCardinality(String),
    MetricName LowCardinality(String),
    Attributes Map(LowCardinality(String), String),
    TimeUnix DateTime64(9, 'UTC'),
    Value Float64
) ENGINE = ReplicatedMergeTree('/clickhouse/tables/{shard}/apm_telemetry/otel_metrics_gauge', '{replica}')
PARTITION BY toYYYYMMDD(TimeUnix)
ORDER BY (ServiceName, MetricName, TimeUnix);

CREATE TABLE IF NOT EXISTS apm_telemetry.otel_metrics_sum ON CLUSTER 'pulsetrace_cluster' (
    ResourceAttributes Map(LowCardinality(String), String),
    ServiceName LowCardinality(String),
    MetricName LowCardinality(String),
    Attributes Map(LowCardinality(String), String),
    TimeUnix DateTime64(9, 'UTC'),
    Value Float64
) ENGINE = ReplicatedMergeTree('/clickhouse/tables/{shard}/apm_telemetry/otel_metrics_sum', '{replica}')
PARTITION BY toYYYYMMDD(TimeUnix)
ORDER BY (ServiceName, MetricName, TimeUnix);
SQL

docker exec -i "ch-n1-${TEST_ID}" clickhouse-client -u apm_ch_user --password ch_ha_secret -n < "${WORK_DIR}/ha-ddl.sql"

echo "[ch-ha] Inserting initial trace on ch-n1 and verifying replication to ch-n2..."
docker exec "ch-n1-${TEST_ID}" clickhouse-client -u apm_ch_user --password ch_ha_secret -q \
  "INSERT INTO apm_telemetry.otel_traces (Timestamp, TraceId, SpanId, ParentSpanId, TraceState, SpanName, SpanKind, ServiceName, ResourceAttributes, ScopeName, ScopeVersion, SpanAttributes, Duration, StatusCode, StatusMessage) VALUES (now64(9), '11111111111111111111111111111111', '1111111111111111', '', '', 'GET /health', 'Server', 'orders-svc', {'pulsetrace.tenant.id':'00000000-0000-0000-0000-000000000001'}, 'test', '1.0', {}, 15000000, 'Ok', '')"
sleep 2
N2_BEFORE=$(docker exec "ch-n2-${TEST_ID}" clickhouse-client -u apm_ch_user --password ch_ha_secret -q "SELECT count() FROM apm_telemetry.otel_traces")
echo "[ch-ha] ch-n2 otel_traces count before failure: ${N2_BEFORE}"

echo "[ch-ha] Simulating replica failure: stopping ch-n2..."
docker stop "ch-n2-${TEST_ID}" >/dev/null
docker exec "ch-n1-${TEST_ID}" clickhouse-client -u apm_ch_user --password ch_ha_secret -q \
  "INSERT INTO apm_telemetry.otel_traces (Timestamp, TraceId, SpanId, ParentSpanId, TraceState, SpanName, SpanKind, ServiceName, ResourceAttributes, ScopeName, ScopeVersion, SpanAttributes, Duration, StatusCode, StatusMessage) VALUES (now64(9), '22222222222222222222222222222222', '2222222222222222', '', '', 'POST /checkout', 'Server', 'orders-svc', {'pulsetrace.tenant.id':'00000000-0000-0000-0000-000000000001'}, 'test', '1.0', {}, 25000000, 'Error', 'boom')"

echo "[ch-ha] Simulating Keeper node 3 loss while ch-n2 is down (quorum 2/3 still intact)..."
docker stop "ch-k3-${TEST_ID}" >/dev/null
N1_DURING=$(docker exec "ch-n1-${TEST_ID}" clickhouse-client -u apm_ch_user --password ch_ha_secret -q "SELECT count() FROM apm_telemetry.otel_traces")
echo "[ch-ha] ch-n1 otel_traces count during partial failure: ${N1_DURING}"

echo "[ch-ha] Recovering ch-n2 and verifying automatic replication catch-up + rollup MV..."
docker start "ch-n2-${TEST_ID}" >/dev/null
for _ in $(seq 1 30); do
  if docker exec "ch-n2-${TEST_ID}" clickhouse-client -u apm_ch_user --password ch_ha_secret -q "SELECT 1" >/dev/null 2>&1; then
    break
  fi
  sleep 1
done
sleep 3

N2_AFTER=$(docker exec "ch-n2-${TEST_ID}" clickhouse-client -u apm_ch_user --password ch_ha_secret -q "SELECT count() FROM apm_telemetry.otel_traces")
RED_N2=$(docker exec "ch-n2-${TEST_ID}" clickhouse-client -u apm_ch_user --password ch_ha_secret -q "SELECT sum(request_count) FROM apm_telemetry.otel_service_red_1m")
KEEPER_MODE=$(docker exec "ch-n1-${TEST_ID}" clickhouse-client -u apm_ch_user --password ch_ha_secret -q "SELECT count() FROM system.zookeeper WHERE path = '/clickhouse'")

echo "[ch-ha] ch-n2 otel_traces after recovery=${N2_AFTER}, otel_service_red_1m request_count=${RED_N2}, keeper_root_children=${KEEPER_MODE}"
if [[ "${N2_BEFORE}" == "1" && "${N1_DURING}" == "2" && "${N2_AFTER}" == "2" && "${RED_N2}" == "2" ]]; then
  echo "[ch-ha] PASS: ClickHouse HA replication, 2/3 Keeper quorum survival, and replica catch-up verified."
else
  echo "[ch-ha] FAIL: Replication counts did not match expected values." >&2
  exit 1
fi
