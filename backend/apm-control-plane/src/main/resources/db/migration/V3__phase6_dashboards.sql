-- Phase 6: Custom Dashboards Control-Plane Schema
CREATE TABLE IF NOT EXISTS dashboards (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL REFERENCES tenants(id) ON DELETE CASCADE,
    name VARCHAR(160) NOT NULL,
    description TEXT,
    owner_username VARCHAR(120) NOT NULL,
    visibility VARCHAR(24) NOT NULL DEFAULT 'TENANT',
    schema_version INT NOT NULL DEFAULT 1,
    config_json JSONB NOT NULL DEFAULT '{}'::jsonb,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT chk_dashboard_visibility CHECK (visibility IN ('PRIVATE', 'TENANT'))
);

CREATE INDEX IF NOT EXISTS idx_dashboards_tenant_updated
    ON dashboards (tenant_id, updated_at DESC);

CREATE INDEX IF NOT EXISTS idx_dashboards_tenant_owner
    ON dashboards (tenant_id, owner_username);
