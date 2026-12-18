-- Phase 9 M2: Independent Database Monitoring Target Registry
CREATE TABLE IF NOT EXISTS db_targets (
    id UUID PRIMARY KEY,
    tenant_id UUID NOT NULL,
    engine VARCHAR(32) NOT NULL,
    display_name VARCHAR(120) NOT NULL,
    host VARCHAR(255) NOT NULL,
    port INTEGER NOT NULL,
    database_name VARCHAR(128) NOT NULL DEFAULT '',
    username VARCHAR(128) NOT NULL DEFAULT '',
    password_encrypted TEXT NOT NULL DEFAULT '',
    target_masked VARCHAR(255) NOT NULL,
    scrape_interval_sec INTEGER NOT NULL DEFAULT 15,
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    last_scrape_at TIMESTAMPTZ NULL,
    last_scrape_status VARCHAR(24) NOT NULL DEFAULT 'PENDING',
    last_scrape_error VARCHAR(500) NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_db_targets_tenant_name UNIQUE (tenant_id, display_name)
);

CREATE INDEX IF NOT EXISTS idx_db_targets_tenant_enabled
    ON db_targets (tenant_id, enabled);
