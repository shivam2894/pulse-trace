-- Phase 11B: SLOs, Error Budgets, Burn-Rate Alerting & Deployment Markers

CREATE TABLE IF NOT EXISTS slos (
    id UUID PRIMARY KEY,
    tenant_id UUID NOT NULL,
    application_id UUID REFERENCES applications (id) ON DELETE SET NULL,
    name VARCHAR(160) NOT NULL,
    description TEXT,
    service_name VARCHAR(160) NOT NULL,
    environment VARCHAR(80) NOT NULL DEFAULT 'default',
    sli_type VARCHAR(32) NOT NULL CHECK (sli_type IN (
        'AVAILABILITY',
        'REQUEST_SUCCESS_RATIO',
        'ERROR_RATIO',
        'LATENCY_COMPLIANCE',
        'THROUGHPUT_COMPLIANCE',
        'CUSTOM_METRIC'
    )),
    evaluation_window_days INTEGER NOT NULL CHECK (evaluation_window_days IN (7, 28, 30)),
    target_percentage DOUBLE PRECISION NOT NULL CHECK (target_percentage > 0.0 AND target_percentage < 100.0),
    latency_threshold_ms DOUBLE PRECISION,
    throughput_min_rpm DOUBLE PRECISION,
    custom_metric_name VARCHAR(160),
    custom_metric_operator VARCHAR(16),
    custom_metric_threshold DOUBLE PRECISION,
    filter_http_route VARCHAR(255),
    burn_rate_policy VARCHAR(32) NOT NULL DEFAULT 'MULTI_WINDOW_SRE'
        CHECK (burn_rate_policy IN ('MULTI_WINDOW_SRE', 'FAST_BURN_ONLY', 'DISABLED')),
    fast_burn_threshold DOUBLE PRECISION NOT NULL DEFAULT 14.4,
    slow_burn_threshold DOUBLE PRECISION NOT NULL DEFAULT 6.0,
    min_sample_requests INTEGER NOT NULL DEFAULT 20,
    severity VARCHAR(24) NOT NULL DEFAULT 'CRITICAL' CHECK (severity IN ('INFO', 'WARNING', 'CRITICAL')),
    notification_channel_ids JSONB NOT NULL DEFAULT '[]'::jsonb,
    linked_alert_rule_id UUID REFERENCES alert_rules (id) ON DELETE SET NULL,
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    created_by VARCHAR(120) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_slo_tenant_name UNIQUE (tenant_id, name)
);

CREATE INDEX IF NOT EXISTS idx_slos_tenant_enabled ON slos (tenant_id, enabled);
CREATE INDEX IF NOT EXISTS idx_slos_tenant_service ON slos (tenant_id, service_name, environment);

CREATE TABLE IF NOT EXISTS deployment_markers (
    id UUID PRIMARY KEY,
    tenant_id UUID NOT NULL,
    application_id UUID REFERENCES applications (id) ON DELETE SET NULL,
    service_name VARCHAR(160) NOT NULL,
    environment VARCHAR(80) NOT NULL DEFAULT 'default',
    version VARCHAR(120) NOT NULL,
    deployment_id VARCHAR(160) NOT NULL,
    idempotency_key VARCHAR(200) NOT NULL,
    status VARCHAR(24) NOT NULL CHECK (status IN ('STARTED', 'COMPLETED', 'FAILED', 'ROLLED_BACK')),
    source VARCHAR(80) NOT NULL DEFAULT 'ci-cd',
    commit_sha VARCHAR(64),
    release_notes TEXT,
    metadata JSONB NOT NULL DEFAULT '{}'::jsonb,
    deployed_at TIMESTAMPTZ NOT NULL,
    created_by VARCHAR(120) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_deployment_tenant_idempotency UNIQUE (tenant_id, idempotency_key)
);

CREATE INDEX IF NOT EXISTS idx_deployments_tenant_service_time
    ON deployment_markers (tenant_id, service_name, environment, deployed_at DESC);
CREATE INDEX IF NOT EXISTS idx_deployments_tenant_time
    ON deployment_markers (tenant_id, deployed_at DESC);
