-- Phase 13A: OpAMP Fleet Foundation & Unified Agent Fleet Management

CREATE TABLE IF NOT EXISTS fleet_agents (
    id                      UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id               UUID NOT NULL REFERENCES tenants(id) ON DELETE CASCADE,
    application_id          UUID REFERENCES applications(id) ON DELETE SET NULL,
    environment_id          UUID REFERENCES environments(id) ON DELETE SET NULL,
    instance_uid            VARCHAR(128) NOT NULL,
    agent_type              VARCHAR(32) NOT NULL CHECK (agent_type IN ('OTEL_COLLECTOR', 'OTEL_SUPERVISOR', 'OBI_SIDECAR')),
    protocol                VARCHAR(16) NOT NULL DEFAULT 'OPAMP' CHECK (protocol IN ('OPAMP')),
    agent_name              VARCHAR(160) NOT NULL,
    service_identity        VARCHAR(160),
    agent_version           VARCHAR(64) NOT NULL DEFAULT 'unknown',
    runtime_platform        VARCHAR(160),
    host_name               VARCHAR(255),
    connection_status       VARCHAR(24) NOT NULL DEFAULT 'OFFLINE' CHECK (connection_status IN ('CONNECTED', 'STALE', 'OFFLINE')),
    last_seen_at            TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    capabilities            JSONB NOT NULL DEFAULT '{}'::jsonb,
    health_status           VARCHAR(32) NOT NULL DEFAULT 'UNKNOWN',
    health_detail           TEXT,
    desired_config_yaml     TEXT,
    desired_config_hash     VARCHAR(128),
    effective_config_yaml   TEXT,
    effective_config_hash   VARCHAR(128),
    config_status           VARCHAR(32) NOT NULL DEFAULT 'UNSET' CHECK (config_status IN ('UNSET', 'APPLYING', 'APPLIED', 'FAILED')),
    last_config_error       TEXT,
    registered_at           TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at              TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_fleet_agent_tenant_uid UNIQUE (tenant_id, instance_uid)
);

CREATE INDEX IF NOT EXISTS idx_fleet_agents_tenant_status
    ON fleet_agents (tenant_id, connection_status, last_seen_at DESC);

CREATE INDEX IF NOT EXISTS idx_fleet_agents_tenant_type
    ON fleet_agents (tenant_id, agent_type);
