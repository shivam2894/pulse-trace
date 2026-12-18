-- Phase 9 M3 ClickHouse Schema: Synthetic Monitoring Runs
CREATE DATABASE IF NOT EXISTS apm_telemetry;

CREATE TABLE IF NOT EXISTS apm_telemetry.synthetic_runs
(
    tenant_id LowCardinality(String),
    monitor_id String,
    monitor_name LowCardinality(String),
    monitor_type LowCardinality(String),
    target_url String,
    run_id String,
    status LowCardinality(String),
    failure_category LowCardinality(String),
    latency_ms Float64,
    http_status Int32,
    step_diagnostics String,
    console_errors String,
    trace_id String,
    timestamp DateTime64(3, 'UTC')
)
ENGINE = MergeTree()
PARTITION BY toYYYYMMDD(timestamp)
ORDER BY (tenant_id, monitor_id, timestamp)
TTL toDateTime(timestamp) + INTERVAL 30 DAY;
