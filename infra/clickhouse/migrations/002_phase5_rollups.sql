-- Phase 5 Multi-Level Telemetry Rollups (tenant_id-leading ORDER BY keys)
CREATE DATABASE IF NOT EXISTS apm_telemetry;

-- 1-minute Service RED Rollup
CREATE TABLE IF NOT EXISTS apm_telemetry.otel_service_red_1m
(
    tenant_id LowCardinality(String),
    service_name LowCardinality(String),
    environment LowCardinality(String),
    bucket_1m DateTime('UTC'),
    request_count SimpleAggregateFunction(sum, UInt64),
    error_count SimpleAggregateFunction(sum, UInt64),
    duration_sum_ns SimpleAggregateFunction(sum, UInt64),
    duration_min_ns SimpleAggregateFunction(min, UInt64),
    duration_max_ns SimpleAggregateFunction(max, UInt64),
    p95_state AggregateFunction(quantile(0.95), UInt64)
)
ENGINE = AggregatingMergeTree()
PARTITION BY toYYYYMMDD(bucket_1m)
ORDER BY (tenant_id, service_name, environment, bucket_1m)
TTL bucket_1m + INTERVAL 30 DAY;

CREATE MATERIALIZED VIEW IF NOT EXISTS apm_telemetry.otel_service_red_1m_mv
TO apm_telemetry.otel_service_red_1m
AS SELECT
    if(empty(ResourceAttributes['pulsetrace.tenant.id']), '00000000-0000-0000-0000-000000000001', ResourceAttributes['pulsetrace.tenant.id']) AS tenant_id,
    ServiceName AS service_name,
    if(empty(ResourceAttributes['deployment.environment.name']), 'default', ResourceAttributes['deployment.environment.name']) AS environment,
    toStartOfMinute(Timestamp) AS bucket_1m,
    toUInt64(count()) AS request_count,
    toUInt64(countIf(StatusCode = 'Error')) AS error_count,
    toUInt64(sum(Duration)) AS duration_sum_ns,
    toUInt64(min(Duration)) AS duration_min_ns,
    toUInt64(max(Duration)) AS duration_max_ns,
    quantileState(0.95)(Duration) AS p95_state
FROM apm_telemetry.otel_traces
WHERE SpanKind = 'Server'
GROUP BY tenant_id, service_name, environment, bucket_1m;

-- 10-minute Service RED Rollup (cascading from 1m)
CREATE TABLE IF NOT EXISTS apm_telemetry.otel_service_red_10m
(
    tenant_id LowCardinality(String),
    service_name LowCardinality(String),
    environment LowCardinality(String),
    bucket_10m DateTime('UTC'),
    request_count SimpleAggregateFunction(sum, UInt64),
    error_count SimpleAggregateFunction(sum, UInt64),
    duration_sum_ns SimpleAggregateFunction(sum, UInt64),
    duration_min_ns SimpleAggregateFunction(min, UInt64),
    duration_max_ns SimpleAggregateFunction(max, UInt64),
    p95_state AggregateFunction(quantile(0.95), UInt64)
)
ENGINE = AggregatingMergeTree()
PARTITION BY toYYYYMMDD(bucket_10m)
ORDER BY (tenant_id, service_name, environment, bucket_10m)
TTL bucket_10m + INTERVAL 90 DAY;

CREATE MATERIALIZED VIEW IF NOT EXISTS apm_telemetry.otel_service_red_10m_mv
TO apm_telemetry.otel_service_red_10m
AS SELECT
    tenant_id,
    service_name,
    environment,
    toStartOfTenMinutes(bucket_1m) AS bucket_10m,
    sum(request_count) AS request_count,
    sum(error_count) AS error_count,
    sum(duration_sum_ns) AS duration_sum_ns,
    min(duration_min_ns) AS duration_min_ns,
    max(duration_max_ns) AS duration_max_ns,
    quantileMergeState(0.95)(p95_state) AS p95_state
FROM apm_telemetry.otel_service_red_1m
GROUP BY tenant_id, service_name, environment, bucket_10m;

-- 1-hour Service RED Rollup (cascading from 10m)
CREATE TABLE IF NOT EXISTS apm_telemetry.otel_service_red_1h
(
    tenant_id LowCardinality(String),
    service_name LowCardinality(String),
    environment LowCardinality(String),
    bucket_1h DateTime('UTC'),
    request_count SimpleAggregateFunction(sum, UInt64),
    error_count SimpleAggregateFunction(sum, UInt64),
    duration_sum_ns SimpleAggregateFunction(sum, UInt64),
    duration_min_ns SimpleAggregateFunction(min, UInt64),
    duration_max_ns SimpleAggregateFunction(max, UInt64),
    p95_state AggregateFunction(quantile(0.95), UInt64)
)
ENGINE = AggregatingMergeTree()
PARTITION BY toYYYYMM(bucket_1h)
ORDER BY (tenant_id, service_name, environment, bucket_1h)
TTL bucket_1h + INTERVAL 365 DAY;

CREATE MATERIALIZED VIEW IF NOT EXISTS apm_telemetry.otel_service_red_1h_mv
TO apm_telemetry.otel_service_red_1h
AS SELECT
    tenant_id,
    service_name,
    environment,
    toStartOfHour(bucket_10m) AS bucket_1h,
    sum(request_count) AS request_count,
    sum(error_count) AS error_count,
    sum(duration_sum_ns) AS duration_sum_ns,
    min(duration_min_ns) AS duration_min_ns,
    max(duration_max_ns) AS duration_max_ns,
    quantileMergeState(0.95)(p95_state) AS p95_state
FROM apm_telemetry.otel_service_red_10m
GROUP BY tenant_id, service_name, environment, bucket_1h;

-- Error Count Rollups (1m and 1h) to avoid bounded raw-span scan undercounting
CREATE TABLE IF NOT EXISTS apm_telemetry.otel_error_counts_1m
(
    tenant_id LowCardinality(String),
    service_name LowCardinality(String),
    environment LowCardinality(String),
    exception_type LowCardinality(String),
    bucket_1m DateTime('UTC'),
    error_count SimpleAggregateFunction(sum, UInt64)
)
ENGINE = AggregatingMergeTree()
PARTITION BY toYYYYMMDD(bucket_1m)
ORDER BY (tenant_id, service_name, environment, exception_type, bucket_1m)
TTL bucket_1m + INTERVAL 30 DAY;

CREATE MATERIALIZED VIEW IF NOT EXISTS apm_telemetry.otel_error_counts_1m_mv
TO apm_telemetry.otel_error_counts_1m
AS SELECT
    if(empty(ResourceAttributes['pulsetrace.tenant.id']), '00000000-0000-0000-0000-000000000001', ResourceAttributes['pulsetrace.tenant.id']) AS tenant_id,
    ServiceName AS service_name,
    if(empty(ResourceAttributes['deployment.environment.name']), 'default', ResourceAttributes['deployment.environment.name']) AS environment,
    if(
        has(Events.Name, 'exception') AND notEmpty(Events.Attributes[indexOf(Events.Name, 'exception')]['exception.type']),
        Events.Attributes[indexOf(Events.Name, 'exception')]['exception.type'],
        if(notEmpty(SpanAttributes['http.response.status_code']), concat('HTTP ', SpanAttributes['http.response.status_code']), 'SpanError')
    ) AS exception_type,
    toStartOfMinute(Timestamp) AS bucket_1m,
    toUInt64(count()) AS error_count
FROM apm_telemetry.otel_traces
WHERE StatusCode = 'Error' OR has(Events.Name, 'exception')
GROUP BY tenant_id, service_name, environment, exception_type, bucket_1m;

CREATE TABLE IF NOT EXISTS apm_telemetry.otel_error_counts_1h
(
    tenant_id LowCardinality(String),
    service_name LowCardinality(String),
    environment LowCardinality(String),
    exception_type LowCardinality(String),
    bucket_1h DateTime('UTC'),
    error_count SimpleAggregateFunction(sum, UInt64)
)
ENGINE = AggregatingMergeTree()
PARTITION BY toYYYYMM(bucket_1h)
ORDER BY (tenant_id, service_name, environment, exception_type, bucket_1h)
TTL bucket_1h + INTERVAL 365 DAY;

CREATE MATERIALIZED VIEW IF NOT EXISTS apm_telemetry.otel_error_counts_1h_mv
TO apm_telemetry.otel_error_counts_1h
AS SELECT
    tenant_id,
    service_name,
    environment,
    exception_type,
    toStartOfHour(bucket_1m) AS bucket_1h,
    sum(error_count) AS error_count
FROM apm_telemetry.otel_error_counts_1m
GROUP BY tenant_id, service_name, environment, exception_type, bucket_1h;
