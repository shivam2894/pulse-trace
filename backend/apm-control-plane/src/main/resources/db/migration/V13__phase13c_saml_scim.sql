-- Phase 13C: Enterprise Identity — SAML 2.0 SSO & SCIM 2.0 Provisioning

ALTER TABLE users
    ADD COLUMN IF NOT EXISTS external_id VARCHAR(255) NULL,
    ADD COLUMN IF NOT EXISTS provisioning_source VARCHAR(32) NOT NULL DEFAULT 'LOCAL',
    ADD COLUMN IF NOT EXISTS last_synced_at TIMESTAMPTZ NULL;

CREATE INDEX IF NOT EXISTS idx_users_tenant_external_id
    ON users (tenant_id, external_id)
    WHERE external_id IS NOT NULL;

CREATE TABLE IF NOT EXISTS saml_identity_providers (
    id                       UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id                UUID NOT NULL REFERENCES tenants(id) ON DELETE CASCADE,
    registration_id          VARCHAR(80) NOT NULL UNIQUE,
    display_name             VARCHAR(160) NOT NULL,
    idp_entity_id            VARCHAR(512) NOT NULL,
    idp_sso_url              VARCHAR(512) NOT NULL,
    idp_metadata_url         VARCHAR(512) NULL,
    idp_signing_cert_pem     TEXT NOT NULL,
    idp_secondary_cert_pem   TEXT NULL,
    idp_cert_not_before      TIMESTAMPTZ NULL,
    idp_cert_not_after       TIMESTAMPTZ NULL,
    sp_entity_id             VARCHAR(512) NULL,
    sp_private_key_encrypted TEXT NULL,
    sp_cert_pem              TEXT NULL,
    attribute_mappings       JSONB NOT NULL DEFAULT '{}'::jsonb,
    role_mappings            JSONB NOT NULL DEFAULT '{}'::jsonb,
    default_role             VARCHAR(32) NOT NULL DEFAULT 'VIEWER',
    jit_provisioning         BOOLEAN NOT NULL DEFAULT FALSE,
    allow_idp_initiated      BOOLEAN NOT NULL DEFAULT FALSE,
    enabled                  BOOLEAN NOT NULL DEFAULT TRUE,
    last_auth_error          TEXT NULL,
    created_at               TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at               TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_saml_idp_tenant_name UNIQUE (tenant_id, display_name)
);

CREATE INDEX IF NOT EXISTS idx_saml_idp_tenant_enabled
    ON saml_identity_providers (tenant_id, enabled);

CREATE TABLE IF NOT EXISTS scim_tokens (
    id           UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id    UUID NOT NULL REFERENCES tenants(id) ON DELETE CASCADE,
    name         VARCHAR(120) NOT NULL,
    token_prefix VARCHAR(16) NOT NULL,
    token_hash   CHAR(64) NOT NULL UNIQUE,
    status       VARCHAR(16) NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'REVOKED')),
    expires_at   TIMESTAMPTZ NULL,
    last_used_at TIMESTAMPTZ NULL,
    revoked_at   TIMESTAMPTZ NULL,
    created_by   VARCHAR(120) NOT NULL,
    created_at   TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_scim_token_tenant_name UNIQUE (tenant_id, name)
);

CREATE INDEX IF NOT EXISTS idx_scim_tokens_hash ON scim_tokens (token_hash);
CREATE INDEX IF NOT EXISTS idx_scim_tokens_tenant ON scim_tokens (tenant_id, status);
