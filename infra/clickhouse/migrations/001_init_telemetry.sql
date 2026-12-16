-- Phase 0 ClickHouse Telemetry Schema v001
CREATE DATABASE IF NOT EXISTS apm_telemetry;

CREATE TABLE IF NOT EXISTS apm_telemetry.schema_migrations
(
    version String,
    description String,
    applied_at DateTime DEFAULT now()
)
ENGINE = MergeTree()
ORDER BY version;

CREATE TABLE IF NOT EXISTS apm_telemetry.spans
(
    tenant_id UUID,
    timestamp DateTime64(9, 'UTC'),
    trace_id FixedString(32),
    span_id FixedString(16),
    parent_span_id String,
    service_name LowCardinality(String),
    environment LowCardinality(String),
    span_name LowCardinality(String),
    span_kind LowCardinality(String),
    duration_ns UInt64,
    status_code LowCardinality(String),
    status_message String,
    http_method LowCardinality(String),
    http_route LowCardinality(String),
    http_status_code UInt16,
    db_system LowCardinality(String),
    db_operation LowCardinality(String),
    db_statement String,
    exception_type LowCardinality(String),
    exception_message String,
    exception_stacktrace String,
    resource_attributes Map(LowCardinality(String), String),
    span_attributes Map(LowCardinality(String), String)
)
ENGINE = MergeTree()
PARTITION BY toYYYYMMDD(timestamp)
ORDER BY (tenant_id, service_name, environment, timestamp, trace_id)
TTL toDateTime(timestamp) + INTERVAL 7 DAY
SETTINGS index_granularity = 8192;

CREATE TABLE IF NOT EXISTS apm_telemetry.metrics
(
    tenant_id UUID,
    timestamp DateTime64(9, 'UTC'),
    service_name LowCardinality(String),
    environment LowCardinality(String),
    metric_name LowCardinality(String),
    metric_type LowCardinality(String),
    value Float64,
    attributes Map(LowCardinality(String), String)
)
ENGINE = MergeTree()
PARTITION BY toYYYYMMDD(timestamp)
ORDER BY (tenant_id, service_name, environment, metric_name, timestamp)
TTL toDateTime(timestamp) + INTERVAL 30 DAY
SETTINGS index_granularity = 8192;

CREATE TABLE IF NOT EXISTS apm_telemetry.logs
(
    tenant_id UUID,
    timestamp DateTime64(9, 'UTC'),
    trace_id String,
    span_id String,
    service_name LowCardinality(String),
    environment LowCardinality(String),
    severity_text LowCardinality(String),
    body String,
    attributes Map(LowCardinality(String), String)
)
ENGINE = MergeTree()
PARTITION BY toYYYYMMDD(timestamp)
ORDER BY (tenant_id, service_name, environment, timestamp)
TTL toDateTime(timestamp) + INTERVAL 7 DAY
SETTINGS index_granularity = 8192;
