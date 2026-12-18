-- Phase 9 M2 ClickHouse Schema: Independent Database Monitoring (PostgreSQL, MySQL/MariaDB, Redis)
CREATE DATABASE IF NOT EXISTS apm_telemetry;

CREATE TABLE IF NOT EXISTS apm_telemetry.otel_dbm_metrics_1m
(
    tenant_id LowCardinality(String),
    target_id String,
    target_name LowCardinality(String),
    engine LowCardinality(String),
    metric_name LowCardinality(String),
    bucket_1m DateTime('UTC'),
    value Float64
)
ENGINE = MergeTree()
PARTITION BY toYYYYMMDD(bucket_1m)
ORDER BY (tenant_id, target_id, engine, metric_name, bucket_1m)
TTL bucket_1m + INTERVAL 30 DAY;

CREATE TABLE IF NOT EXISTS apm_telemetry.otel_dbm_queries
(
    tenant_id LowCardinality(String),
    target_id String,
    target_name LowCardinality(String),
    engine LowCardinality(String),
    query_id String,
    normalized_sql String,
    calls UInt64,
    total_time_ms Float64,
    mean_time_ms Float64,
    rows_affected UInt64,
    timestamp DateTime64(3, 'UTC')
)
ENGINE = MergeTree()
PARTITION BY toYYYYMMDD(timestamp)
ORDER BY (tenant_id, target_id, engine, query_id, timestamp)
TTL toDateTime(timestamp) + INTERVAL 14 DAY;

CREATE TABLE IF NOT EXISTS apm_telemetry.otel_dbm_sessions
(
    tenant_id LowCardinality(String),
    target_id String,
    target_name LowCardinality(String),
    engine LowCardinality(String),
    pid String,
    username LowCardinality(String),
    state LowCardinality(String),
    wait_event LowCardinality(String),
    blocking_pid String,
    duration_ms Float64,
    query_id String,
    normalized_sql String,
    trace_id String,
    timestamp DateTime64(3, 'UTC')
)
ENGINE = MergeTree()
PARTITION BY toYYYYMMDD(timestamp)
ORDER BY (tenant_id, target_id, engine, timestamp, pid)
TTL toDateTime(timestamp) + INTERVAL 7 DAY;
