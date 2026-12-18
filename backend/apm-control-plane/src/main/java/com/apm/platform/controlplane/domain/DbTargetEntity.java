package com.apm.platform.controlplane.domain;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "db_targets", uniqueConstraints = {
    @UniqueConstraint(name = "uq_db_targets_tenant_name", columnNames = {"tenant_id", "display_name"})
})
public class DbTargetEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "tenant_id", nullable = false)
    private UUID tenantId;

    @Column(nullable = false, length = 32)
    private String engine;

    @Column(name = "display_name", nullable = false, length = 120)
    private String displayName;

    @Column(nullable = false, length = 255)
    private String host;

    @Column(nullable = false)
    private int port;

    @Column(name = "database_name", nullable = false, length = 128)
    private String databaseName = "";

    @Column(nullable = false, length = 128)
    private String username = "";

    @Column(name = "password_encrypted", nullable = false, columnDefinition = "TEXT")
    private String passwordEncrypted = "";

    @Column(name = "target_masked", nullable = false, length = 255)
    private String targetMasked;

    @Column(name = "scrape_interval_sec", nullable = false)
    private int scrapeIntervalSec = 15;

    @Column(nullable = false)
    private boolean enabled = true;

    @Column(name = "last_scrape_at")
    private Instant lastScrapeAt;

    @Column(name = "last_scrape_status", nullable = false, length = 24)
    private String lastScrapeStatus = "PENDING";

    @Column(name = "last_scrape_error", length = 500)
    private String lastScrapeError;

    @Column(name = "tls_enabled", nullable = false)
    private boolean tlsEnabled = false;

    @Column(name = "profiling_opt_in", nullable = false)
    private boolean profilingOptIn = false;

    @Column(name = "explain_opt_in", nullable = false)
    private boolean explainOptIn = false;

    @Column(name = "permission_warnings", columnDefinition = "TEXT")
    private String permissionWarnings;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now();

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt = Instant.now();

    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }
    public UUID getTenantId() { return tenantId; }
    public void setTenantId(UUID tenantId) { this.tenantId = tenantId; }
    public String getEngine() { return engine; }
    public void setEngine(String engine) { this.engine = engine; }
    public String getDisplayName() { return displayName; }
    public void setDisplayName(String displayName) { this.displayName = displayName; }
    public String getHost() { return host; }
    public void setHost(String host) { this.host = host; }
    public int getPort() { return port; }
    public void setPort(int port) { this.port = port; }
    public String getDatabaseName() { return databaseName; }
    public void setDatabaseName(String databaseName) { this.databaseName = databaseName; }
    public String getUsername() { return username; }
    public void setUsername(String username) { this.username = username; }
    public String getPasswordEncrypted() { return passwordEncrypted; }
    public void setPasswordEncrypted(String passwordEncrypted) { this.passwordEncrypted = passwordEncrypted; }
    public String getTargetMasked() { return targetMasked; }
    public void setTargetMasked(String targetMasked) { this.targetMasked = targetMasked; }
    public int getScrapeIntervalSec() { return scrapeIntervalSec; }
    public void setScrapeIntervalSec(int scrapeIntervalSec) { this.scrapeIntervalSec = scrapeIntervalSec; }
    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
    public Instant getLastScrapeAt() { return lastScrapeAt; }
    public void setLastScrapeAt(Instant lastScrapeAt) { this.lastScrapeAt = lastScrapeAt; }
    public String getLastScrapeStatus() { return lastScrapeStatus; }
    public void setLastScrapeStatus(String lastScrapeStatus) { this.lastScrapeStatus = lastScrapeStatus; }
    public String getLastScrapeError() { return lastScrapeError; }
    public void setLastScrapeError(String lastScrapeError) { this.lastScrapeError = lastScrapeError; }
    public boolean isTlsEnabled() { return tlsEnabled; }
    public void setTlsEnabled(boolean tlsEnabled) { this.tlsEnabled = tlsEnabled; }
    public boolean isProfilingOptIn() { return profilingOptIn; }
    public void setProfilingOptIn(boolean profilingOptIn) { this.profilingOptIn = profilingOptIn; }
    public boolean isExplainOptIn() { return explainOptIn; }
    public void setExplainOptIn(boolean explainOptIn) { this.explainOptIn = explainOptIn; }
    public String getPermissionWarnings() { return permissionWarnings; }
    public void setPermissionWarnings(String permissionWarnings) { this.permissionWarnings = permissionWarnings; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }
}
