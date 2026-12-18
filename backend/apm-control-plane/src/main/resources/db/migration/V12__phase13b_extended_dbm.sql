-- Phase 13B: Extended DBM (Oracle, SQL Server, MongoDB) target metadata & permission tracking

ALTER TABLE db_targets
    ADD COLUMN IF NOT EXISTS tls_enabled BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN IF NOT EXISTS profiling_opt_in BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN IF NOT EXISTS permission_warnings TEXT NULL;
