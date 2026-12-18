-- Phase 13B ClickHouse Schema: Hourly DBM Metric Rollups (Tenant-Isolated)
CREATE DATABASE IF NOT EXISTS apm_telemetry;

CREATE TABLE IF NOT EXISTS apm_telemetry.otel_dbm_metrics_1h
(
    tenant_id LowCardinality(String),
    target_id String,
    target_name LowCardinality(String),
    engine LowCardinality(String),
    metric_name LowCardinality(String),
    bucket_1h DateTime('UTC'),
    value_sum Float64,
    sample_count UInt64
)
ENGINE = SummingMergeTree((value_sum, sample_count))
PARTITION BY toYYYYMM(bucket_1h)
ORDER BY (tenant_id, target_id, engine, metric_name, bucket_1h)
TTL bucket_1h + INTERVAL 90 DAY;

CREATE MATERIALIZED VIEW IF NOT EXISTS apm_telemetry.otel_dbm_metrics_1h_mv
TO apm_telemetry.otel_dbm_metrics_1h
AS SELECT
    tenant_id,
    target_id,
    target_name,
    engine,
    metric_name,
    toStartOfHour(bucket_1m) AS bucket_1h,
    value AS value_sum,
    toUInt64(1) AS sample_count
FROM apm_telemetry.otel_dbm_metrics_1m;
