-- Phase 6: Dynamic Service Topology Edge Rollups (tenant_id-leading ORDER BY)
CREATE DATABASE IF NOT EXISTS apm_telemetry;

CREATE TABLE IF NOT EXISTS apm_telemetry.otel_service_edges_1m
(
    tenant_id LowCardinality(String),
    environment LowCardinality(String),
    source_service LowCardinality(String),
    target_node LowCardinality(String),
    dependency_type LowCardinality(String), -- DATABASE | CACHE | MESSAGING | EXTERNAL
    protocol LowCardinality(String),
    bucket_1m DateTime('UTC'),
    request_count SimpleAggregateFunction(sum, UInt64),
    error_count SimpleAggregateFunction(sum, UInt64),
    duration_sum_ns SimpleAggregateFunction(sum, UInt64),
    p95_state AggregateFunction(quantile(0.95), UInt64)
)
ENGINE = AggregatingMergeTree()
PARTITION BY toYYYYMMDD(bucket_1m)
ORDER BY (tenant_id, environment, source_service, target_node, dependency_type, bucket_1m)
TTL bucket_1m + INTERVAL 30 DAY;

CREATE MATERIALIZED VIEW IF NOT EXISTS apm_telemetry.otel_service_edges_1m_mv
TO apm_telemetry.otel_service_edges_1m
AS SELECT
    if(empty(ResourceAttributes['pulsetrace.tenant.id']), '00000000-0000-0000-0000-000000000001', ResourceAttributes['pulsetrace.tenant.id']) AS tenant_id,
    if(empty(ResourceAttributes['deployment.environment.name']), 'default', ResourceAttributes['deployment.environment.name']) AS environment,
    ServiceName AS source_service,
    multiIf(
        notEmpty(SpanAttributes['db.system']),
            if(notEmpty(SpanAttributes['db.name']), concat(SpanAttributes['db.name'], ' (', SpanAttributes['db.system'], ')'), SpanAttributes['db.system']),
        notEmpty(SpanAttributes['messaging.system']),
            SpanAttributes['messaging.system'],
        notEmpty(SpanAttributes['peer.service']),
            SpanAttributes['peer.service'],
        notEmpty(SpanAttributes['server.address']),
            SpanAttributes['server.address'],
        'external-dependency'
    ) AS target_node,
    multiIf(
        lower(SpanAttributes['db.system']) IN ('redis', 'memcached'), 'CACHE',
        notEmpty(SpanAttributes['db.system']), 'DATABASE',
        notEmpty(SpanAttributes['messaging.system']), 'MESSAGING',
        'EXTERNAL'
    ) AS dependency_type,
    multiIf(
        notEmpty(SpanAttributes['db.system']), SpanAttributes['db.system'],
        notEmpty(SpanAttributes['messaging.system']), SpanAttributes['messaging.system'],
        notEmpty(SpanAttributes['rpc.system']), SpanAttributes['rpc.system'],
        'http'
    ) AS protocol,
    toStartOfMinute(Timestamp) AS bucket_1m,
    toUInt64(count()) AS request_count,
    toUInt64(countIf(StatusCode = 'Error')) AS error_count,
    toUInt64(sum(Duration)) AS duration_sum_ns,
    quantileState(0.95)(Duration) AS p95_state
FROM apm_telemetry.otel_traces
WHERE SpanKind IN ('Client', 'Producer')
  AND (
      notEmpty(SpanAttributes['db.system'])
      OR notEmpty(SpanAttributes['messaging.system'])
      OR notEmpty(SpanAttributes['peer.service'])
      OR notEmpty(SpanAttributes['server.address'])
  )
GROUP BY tenant_id, environment, source_service, target_node, dependency_type, protocol, bucket_1m;
