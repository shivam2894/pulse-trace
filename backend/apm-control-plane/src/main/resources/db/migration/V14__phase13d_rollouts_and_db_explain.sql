-- Phase 13D: OpAMP Fleet Canary Rollouts & Opt-in Safe Database EXPLAIN

CREATE TABLE IF NOT EXISTS fleet_rollouts (
    id                      UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id               UUID NOT NULL REFERENCES tenants(id) ON DELETE CASCADE,
    name                    VARCHAR(160) NOT NULL,
    agent_type              VARCHAR(32),
    environment_id          UUID REFERENCES environments(id) ON DELETE SET NULL,
    target_config_yaml      TEXT NOT NULL,
    target_config_hash      VARCHAR(128) NOT NULL,
    status                  VARCHAR(32) NOT NULL CHECK (status IN (
        'DRAFT', 'VALIDATING', 'READY', 'RUNNING', 'PAUSED',
        'SUCCEEDED', 'FAILED', 'ROLLING_BACK', 'ROLLED_BACK', 'CANCELLED'
    )),
    current_wave            INT NOT NULL DEFAULT 0,
    wave_percentages        JSONB NOT NULL DEFAULT '[10, 50, 100]'::jsonb,
    health_threshold_pct    INT NOT NULL DEFAULT 100,
    observation_seconds     INT NOT NULL DEFAULT 30,
    wave_started_at         TIMESTAMPTZ,
    auto_rollback           BOOLEAN NOT NULL DEFAULT TRUE,
    validation_error        TEXT,
    failure_reason          TEXT,
    total_targets           INT NOT NULL DEFAULT 0,
    created_by              VARCHAR(160) NOT NULL,
    created_at              TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at              TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    completed_at            TIMESTAMPTZ
);

CREATE INDEX IF NOT EXISTS idx_fleet_rollouts_tenant_status
    ON fleet_rollouts (tenant_id, status, created_at DESC);

CREATE TABLE IF NOT EXISTS fleet_rollout_targets (
    id                      UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    rollout_id              UUID NOT NULL REFERENCES fleet_rollouts(id) ON DELETE CASCADE,
    tenant_id               UUID NOT NULL REFERENCES tenants(id) ON DELETE CASCADE,
    fleet_agent_id          UUID NOT NULL REFERENCES fleet_agents(id) ON DELETE CASCADE,
    instance_uid            VARCHAR(128) NOT NULL,
    wave_number             INT NOT NULL,
    cohort_order            INT NOT NULL,
    previous_config_yaml    TEXT,
    previous_config_hash    VARCHAR(128),
    target_status           VARCHAR(32) NOT NULL CHECK (target_status IN (
        'PENDING', 'DISPATCHED', 'APPLIED', 'HEALTHY', 'FAILED', 'ROLLED_BACK', 'SKIPPED'
    )),
    last_error              TEXT,
    dispatched_at           TIMESTAMPTZ,
    verified_at             TIMESTAMPTZ,
    rolled_back_at          TIMESTAMPTZ,
    CONSTRAINT uq_rollout_target UNIQUE (rollout_id, fleet_agent_id)
);

CREATE INDEX IF NOT EXISTS idx_fleet_rollout_targets_wave
    ON fleet_rollout_targets (rollout_id, wave_number, target_status);

ALTER TABLE db_targets
    ADD COLUMN IF NOT EXISTS explain_opt_in BOOLEAN NOT NULL DEFAULT FALSE;
