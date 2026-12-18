-- Phase 10B-1: Multi-User Authentication & PostgreSQL-Backed RBAC
CREATE TABLE IF NOT EXISTS roles (
    id          UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    name        VARCHAR(32) NOT NULL UNIQUE,
    description VARCHAR(255) NOT NULL
);

INSERT INTO roles (name, description) VALUES
    ('ORG_ADMIN', 'Organization administration, user/role management, and full configuration access'),
    ('OPERATOR', 'Operational management, alerting, DBM, synthetics, and incident response'),
    ('DEVELOPER', 'Read and investigate telemetry, manage dashboards and permitted application configs'),
    ('VIEWER', 'Read-only access to permitted observability data')
ON CONFLICT (name) DO NOTHING;

CREATE TABLE IF NOT EXISTS users (
    id               UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id        UUID NOT NULL REFERENCES tenants(id) ON DELETE CASCADE,
    username         VARCHAR(120) NOT NULL,
    email            VARCHAR(255),
    display_name     VARCHAR(160) NOT NULL,
    password_hash    VARCHAR(255),
    auth_provider    VARCHAR(32) NOT NULL DEFAULT 'LOCAL',
    external_issuer  VARCHAR(512),
    external_subject VARCHAR(255),
    status           VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
    auth_version     BIGINT NOT NULL DEFAULT 1,
    created_at       TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at       TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_users_tenant_username UNIQUE (tenant_id, username),
    CONSTRAINT uq_users_oidc_identity UNIQUE (external_issuer, external_subject)
);

CREATE INDEX IF NOT EXISTS idx_users_tenant_status ON users(tenant_id, status);

CREATE TABLE IF NOT EXISTS user_roles (
    user_id     UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    role_id     UUID NOT NULL REFERENCES roles(id) ON DELETE CASCADE,
    assigned_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    assigned_by VARCHAR(120),
    PRIMARY KEY (user_id, role_id)
);

CREATE TABLE IF NOT EXISTS application_memberships (
    user_id        UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    application_id UUID NOT NULL REFERENCES applications(id) ON DELETE CASCADE,
    access_level   VARCHAR(32) NOT NULL DEFAULT 'DEVELOPER',
    created_at     TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    PRIMARY KEY (user_id, application_id)
);
