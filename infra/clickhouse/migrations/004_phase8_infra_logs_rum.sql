-- Phase 8 ClickHouse Schema: Host/Container Infrastructure Rollups, Log Volume Rollups, and Browser RUM
CREATE DATABASE IF NOT EXISTS apm_telemetry;

-- 1. Host Infrastructure 1-minute Rollup (Gauge + Sum)
CREATE TABLE IF NOT EXISTS apm_telemetry.otel_infra_host_1m
(
    tenant_id LowCardinality(String),
    host_name LowCardinality(String),
    metric_name LowCardinality(String),
    bucket_1m DateTime('UTC'),
    avg_val AggregateFunction(avg, Float64),
    min_val SimpleAggregateFunction(min, Float64),
    max_val SimpleAggregateFunction(max, Float64),
    sample_count SimpleAggregateFunction(sum, UInt64)
)
ENGINE = AggregatingMergeTree()
PARTITION BY toYYYYMMDD(bucket_1m)
ORDER BY (tenant_id, host_name, metric_name, bucket_1m)
TTL bucket_1m + INTERVAL 30 DAY;

CREATE MATERIALIZED VIEW IF NOT EXISTS apm_telemetry.otel_infra_host_gauge_1m_mv
TO apm_telemetry.otel_infra_host_1m
AS SELECT
    if(empty(ResourceAttributes['pulsetrace.tenant.id']), '00000000-0000-0000-0000-000000000001', ResourceAttributes['pulsetrace.tenant.id']) AS tenant_id,
    if(empty(ResourceAttributes['host.name']), 'local-host', ResourceAttributes['host.name']) AS host_name,
    MetricName AS metric_name,
    toStartOfMinute(TimeUnix) AS bucket_1m,
    avgState(Value) AS avg_val,
    min(Value) AS min_val,
    max(Value) AS max_val,
    toUInt64(count()) AS sample_count
FROM apm_telemetry.otel_metrics_gauge
WHERE MetricName LIKE 'system.%' OR MetricName LIKE 'process.runtime.%'
GROUP BY tenant_id, host_name, metric_name, bucket_1m;

CREATE MATERIALIZED VIEW IF NOT EXISTS apm_telemetry.otel_infra_host_sum_1m_mv
TO apm_telemetry.otel_infra_host_1m
AS SELECT
    if(empty(ResourceAttributes['pulsetrace.tenant.id']), '00000000-0000-0000-0000-000000000001', ResourceAttributes['pulsetrace.tenant.id']) AS tenant_id,
    if(empty(ResourceAttributes['host.name']), 'local-host', ResourceAttributes['host.name']) AS host_name,
    MetricName AS metric_name,
    toStartOfMinute(TimeUnix) AS bucket_1m,
    avgState(Value) AS avg_val,
    min(Value) AS min_val,
    max(Value) AS max_val,
    toUInt64(count()) AS sample_count
FROM apm_telemetry.otel_metrics_sum
WHERE MetricName LIKE 'system.%'
GROUP BY tenant_id, host_name, metric_name, bucket_1m;

-- 2. Container Infrastructure 1-minute Rollup (Gauge + Sum)
CREATE TABLE IF NOT EXISTS apm_telemetry.otel_infra_container_1m
(
    tenant_id LowCardinality(String),
    host_name LowCardinality(String),
    container_id String,
    container_name LowCardinality(String),
    image_name LowCardinality(String),
    metric_name LowCardinality(String),
    bucket_1m DateTime('UTC'),
    avg_val AggregateFunction(avg, Float64),
    min_val SimpleAggregateFunction(min, Float64),
    max_val SimpleAggregateFunction(max, Float64),
    sample_count SimpleAggregateFunction(sum, UInt64)
)
ENGINE = AggregatingMergeTree()
PARTITION BY toYYYYMMDD(bucket_1m)
ORDER BY (tenant_id, host_name, container_name, metric_name, bucket_1m)
TTL bucket_1m + INTERVAL 30 DAY;

CREATE MATERIALIZED VIEW IF NOT EXISTS apm_telemetry.otel_infra_container_gauge_1m_mv
TO apm_telemetry.otel_infra_container_1m
AS SELECT
    if(empty(ResourceAttributes['pulsetrace.tenant.id']), '00000000-0000-0000-0000-000000000001', ResourceAttributes['pulsetrace.tenant.id']) AS tenant_id,
    if(empty(ResourceAttributes['host.name']), 'local-host', ResourceAttributes['host.name']) AS host_name,
    ResourceAttributes['container.id'] AS container_id,
    if(empty(ResourceAttributes['container.name']), substring(ResourceAttributes['container.id'], 1, 12), ResourceAttributes['container.name']) AS container_name,
    ResourceAttributes['container.image.name'] AS image_name,
    MetricName AS metric_name,
    toStartOfMinute(TimeUnix) AS bucket_1m,
    avgState(Value) AS avg_val,
    min(Value) AS min_val,
    max(Value) AS max_val,
    toUInt64(count()) AS sample_count
FROM apm_telemetry.otel_metrics_gauge
WHERE MetricName LIKE 'container.%'
GROUP BY tenant_id, host_name, container_id, container_name, image_name, metric_name, bucket_1m;

CREATE MATERIALIZED VIEW IF NOT EXISTS apm_telemetry.otel_infra_container_sum_1m_mv
TO apm_telemetry.otel_infra_container_1m
AS SELECT
    if(empty(ResourceAttributes['pulsetrace.tenant.id']), '00000000-0000-0000-0000-000000000001', ResourceAttributes['pulsetrace.tenant.id']) AS tenant_id,
    if(empty(ResourceAttributes['host.name']), 'local-host', ResourceAttributes['host.name']) AS host_name,
    ResourceAttributes['container.id'] AS container_id,
    if(empty(ResourceAttributes['container.name']), substring(ResourceAttributes['container.id'], 1, 12), ResourceAttributes['container.name']) AS container_name,
    ResourceAttributes['container.image.name'] AS image_name,
    MetricName AS metric_name,
    toStartOfMinute(TimeUnix) AS bucket_1m,
    avgState(Value) AS avg_val,
    min(Value) AS min_val,
    max(Value) AS max_val,
    toUInt64(count()) AS sample_count
FROM apm_telemetry.otel_metrics_sum
WHERE MetricName LIKE 'container.%'
GROUP BY tenant_id, host_name, container_id, container_name, image_name, metric_name, bucket_1m;

-- 3. Log Volume & Severity 1-minute Rollup (tenant-leading over otel_logs)
CREATE TABLE IF NOT EXISTS apm_telemetry.otel_logs_volume_1m
(
    tenant_id LowCardinality(String),
    service_name LowCardinality(String),
    environment LowCardinality(String),
    severity_text LowCardinality(String),
    bucket_1m DateTime('UTC'),
    log_count SimpleAggregateFunction(sum, UInt64)
)
ENGINE = AggregatingMergeTree()
PARTITION BY toYYYYMMDD(bucket_1m)
ORDER BY (tenant_id, service_name, environment, severity_text, bucket_1m)
TTL bucket_1m + INTERVAL 14 DAY;

CREATE MATERIALIZED VIEW IF NOT EXISTS apm_telemetry.otel_logs_volume_1m_mv
TO apm_telemetry.otel_logs_volume_1m
AS SELECT
    if(empty(ResourceAttributes['pulsetrace.tenant.id']), '00000000-0000-0000-0000-000000000001', ResourceAttributes['pulsetrace.tenant.id']) AS tenant_id,
    ServiceName AS service_name,
    if(empty(ResourceAttributes['deployment.environment.name']), 'default', ResourceAttributes['deployment.environment.name']) AS environment,
    if(empty(SeverityText), 'INFO', upper(SeverityText)) AS severity_text,
    toStartOfMinute(Timestamp) AS bucket_1m,
    toUInt64(count()) AS log_count
FROM apm_telemetry.otel_logs
GROUP BY tenant_id, service_name, environment, severity_text, bucket_1m;

-- 4. Browser Real User Monitoring (RUM) Events & Core Web Vitals Rollups
CREATE TABLE IF NOT EXISTS apm_telemetry.rum_events
(
    tenant_id UUID,
    application_id String,
    app_name LowCardinality(String),
    environment LowCardinality(String),
    timestamp DateTime64(3, 'UTC'),
    session_id String,
    event_type LowCardinality(String),
    route LowCardinality(String),
    url_path String,
    vital_name LowCardinality(String),
    vital_value Float64,
    vital_rating LowCardinality(String),
    ttfb_ms Float64,
    fcp_ms Float64,
    dom_load_ms Float64,
    error_message String,
    error_stack String,
    browser_name LowCardinality(String),
    os_name LowCardinality(String),
    device_type LowCardinality(String),
    trace_id String,
    span_id String,
    INDEX idx_rum_trace_id trace_id TYPE bloom_filter(0.001) GRANULARITY 1
)
ENGINE = MergeTree()
PARTITION BY toYYYYMMDD(timestamp)
ORDER BY (tenant_id, app_name, environment, event_type, timestamp)
TTL toDateTime(timestamp) + INTERVAL 14 DAY
SETTINGS index_granularity = 8192;

CREATE TABLE IF NOT EXISTS apm_telemetry.rum_vitals_1m
(
    tenant_id String,
    app_name LowCardinality(String),
    environment LowCardinality(String),
    route LowCardinality(String),
    vital_name LowCardinality(String),
    bucket_1m DateTime('UTC'),
    sample_count SimpleAggregateFunction(sum, UInt64),
    p75_state AggregateFunction(quantile(0.75), Float64),
    avg_state AggregateFunction(avg, Float64),
    good_count SimpleAggregateFunction(sum, UInt64),
    poor_count SimpleAggregateFunction(sum, UInt64)
)
ENGINE = AggregatingMergeTree()
PARTITION BY toYYYYMMDD(bucket_1m)
ORDER BY (tenant_id, app_name, environment, route, vital_name, bucket_1m)
TTL bucket_1m + INTERVAL 30 DAY;

CREATE MATERIALIZED VIEW IF NOT EXISTS apm_telemetry.rum_vitals_1m_mv
TO apm_telemetry.rum_vitals_1m
AS SELECT
    toString(tenant_id) AS tenant_id,
    app_name,
    environment,
    route,
    vital_name,
    toStartOfMinute(timestamp) AS bucket_1m,
    toUInt64(count()) AS sample_count,
    quantileState(0.75)(vital_value) AS p75_state,
    avgState(vital_value) AS avg_state,
    toUInt64(countIf(vital_rating = 'good')) AS good_count,
    toUInt64(countIf(vital_rating = 'poor')) AS poor_count
FROM apm_telemetry.rum_events
WHERE event_type = 'web_vital' AND vital_name != ''
GROUP BY tenant_id, app_name, environment, route, vital_name, bucket_1m;
