-- Phase 9 M3: Isolated Synthetic Monitoring Metadata
CREATE TABLE IF NOT EXISTS synthetic_monitors (
    id UUID PRIMARY KEY,
    tenant_id UUID NOT NULL,
    name VARCHAR(120) NOT NULL,
    monitor_type VARCHAR(16) NOT NULL,
    target_url VARCHAR(2048) NOT NULL,
    http_method VARCHAR(16) NOT NULL DEFAULT 'GET',
    headers_encrypted TEXT NOT NULL DEFAULT '',
    request_body TEXT NULL,
    schedule_interval_sec INTEGER NOT NULL DEFAULT 60,
    timeout_ms INTEGER NOT NULL DEFAULT 10000,
    assertions_json JSONB NOT NULL DEFAULT '{}'::jsonb,
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    running_since TIMESTAMPTZ NULL,
    next_run_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    last_run_at TIMESTAMPTZ NULL,
    last_status VARCHAR(24) NOT NULL DEFAULT 'PENDING',
    last_latency_ms DOUBLE PRECISION NULL,
    last_error VARCHAR(500) NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_synthetic_monitors_tenant_name UNIQUE (tenant_id, name)
);

CREATE INDEX IF NOT EXISTS idx_synthetic_monitors_due
    ON synthetic_monitors (tenant_id, enabled, next_run_at);
