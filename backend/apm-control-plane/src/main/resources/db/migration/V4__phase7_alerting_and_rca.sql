-- Phase 7: Intelligent Alerting, Dynamic Baselines, Notification Channels & Causal RCA

CREATE TABLE IF NOT EXISTS notification_channels (
    id UUID PRIMARY KEY,
    tenant_id UUID NOT NULL,
    name VARCHAR(120) NOT NULL,
    channel_type VARCHAR(32) NOT NULL CHECK (channel_type IN ('WEBHOOK', 'SLACK', 'PAGERDUTY', 'EMAIL', 'ALERTMANAGER')),
    target_masked VARCHAR(512) NOT NULL,
    config_encrypted TEXT NOT NULL,
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    rate_limit_per_hour INTEGER NOT NULL DEFAULT 30,
    created_by VARCHAR(120) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_notification_channel_tenant_name UNIQUE (tenant_id, name)
);

CREATE INDEX IF NOT EXISTS idx_notification_channels_tenant ON notification_channels (tenant_id);

CREATE TABLE IF NOT EXISTS alert_rules (
    id UUID PRIMARY KEY,
    tenant_id UUID NOT NULL,
    name VARCHAR(160) NOT NULL,
    description TEXT,
    rule_type VARCHAR(24) NOT NULL CHECK (rule_type IN ('THRESHOLD', 'BASELINE')),
    metric VARCHAR(64) NOT NULL,
    service_name VARCHAR(160),
    environment VARCHAR(80),
    aggregation_window_seconds INTEGER NOT NULL DEFAULT 300,
    evaluation_interval_seconds INTEGER NOT NULL DEFAULT 60,
    operator VARCHAR(16) NOT NULL CHECK (operator IN ('GT', 'GTE', 'LT', 'LTE', 'EQ', 'NEQ')),
    threshold DOUBLE PRECISION,
    consecutive_breaches INTEGER NOT NULL DEFAULT 1,
    baseline_method VARCHAR(32) CHECK (baseline_method IN ('EWMA', 'Z_SCORE', 'SEASONAL_HOURLY')),
    baseline_sensitivity DOUBLE PRECISION DEFAULT 3.0,
    baseline_window_hours INTEGER DEFAULT 24,
    min_data_points INTEGER DEFAULT 10,
    severity VARCHAR(24) NOT NULL CHECK (severity IN ('INFO', 'WARNING', 'CRITICAL')),
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    cooldown_seconds INTEGER NOT NULL DEFAULT 300,
    notification_channel_ids JSONB NOT NULL DEFAULT '[]'::jsonb,
    created_by VARCHAR(120) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_alert_rule_tenant_name UNIQUE (tenant_id, name)
);

CREATE INDEX IF NOT EXISTS idx_alert_rules_tenant_enabled ON alert_rules (tenant_id, enabled);

CREATE TABLE IF NOT EXISTS alert_instances (
    id UUID PRIMARY KEY,
    tenant_id UUID NOT NULL,
    rule_id UUID NOT NULL REFERENCES alert_rules (id) ON DELETE CASCADE,
    fingerprint VARCHAR(255) NOT NULL,
    service_name VARCHAR(160),
    environment VARCHAR(80),
    state VARCHAR(24) NOT NULL CHECK (state IN ('PENDING', 'FIRING', 'ACKNOWLEDGED', 'RESOLVED', 'SILENCED')),
    severity VARCHAR(24) NOT NULL CHECK (severity IN ('INFO', 'WARNING', 'CRITICAL')),
    consecutive_breaches INTEGER NOT NULL DEFAULT 0,
    observed_value DOUBLE PRECISION,
    expected_baseline DOUBLE PRECISION,
    deviation DOUBLE PRECISION,
    detection_method VARCHAR(32),
    confidence VARCHAR(16),
    summary TEXT,
    fired_at TIMESTAMPTZ,
    acknowledged_at TIMESTAMPTZ,
    acknowledged_by VARCHAR(120),
    resolved_at TIMESTAMPTZ,
    silenced_until TIMESTAMPTZ,
    last_evaluated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    last_notified_at TIMESTAMPTZ,
    reopen_count INTEGER NOT NULL DEFAULT 0,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_alert_instance_fingerprint UNIQUE (tenant_id, rule_id, fingerprint)
);

CREATE INDEX IF NOT EXISTS idx_alert_instances_tenant_state ON alert_instances (tenant_id, state);
CREATE INDEX IF NOT EXISTS idx_alert_instances_rule ON alert_instances (rule_id);

CREATE TABLE IF NOT EXISTS alert_history (
    id UUID PRIMARY KEY,
    tenant_id UUID NOT NULL,
    rule_id UUID NOT NULL REFERENCES alert_rules (id) ON DELETE CASCADE,
    instance_id UUID NOT NULL REFERENCES alert_instances (id) ON DELETE CASCADE,
    event_type VARCHAR(32) NOT NULL,
    from_state VARCHAR(24),
    to_state VARCHAR(24) NOT NULL,
    actor VARCHAR(120) NOT NULL,
    message TEXT,
    observed_value DOUBLE PRECISION,
    expected_baseline DOUBLE PRECISION,
    deviation DOUBLE PRECISION,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_alert_history_instance ON alert_history (tenant_id, instance_id, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_alert_history_tenant ON alert_history (tenant_id, created_at DESC);

CREATE TABLE IF NOT EXISTS notification_deliveries (
    id UUID PRIMARY KEY,
    tenant_id UUID NOT NULL,
    instance_id UUID NOT NULL REFERENCES alert_instances (id) ON DELETE CASCADE,
    channel_id UUID NOT NULL REFERENCES notification_channels (id) ON DELETE CASCADE,
    channel_type VARCHAR(32) NOT NULL,
    status VARCHAR(24) NOT NULL CHECK (status IN ('SENT', 'FAILED', 'RATE_LIMITED', 'SUPPRESSED')),
    attempt_count INTEGER NOT NULL DEFAULT 1,
    http_status INTEGER,
    error_message TEXT,
    payload_summary TEXT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_notification_deliveries_tenant ON notification_deliveries (tenant_id, created_at DESC);
