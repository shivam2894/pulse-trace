package com.apm.platform.controlplane.domain;

import jakarta.persistence.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "synthetic_monitors", uniqueConstraints = {
    @UniqueConstraint(name = "uq_synthetic_monitors_tenant_name", columnNames = {"tenant_id", "name"})
})
public class SyntheticMonitorEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "tenant_id", nullable = false)
    private UUID tenantId;

    @Column(nullable = false, length = 120)
    private String name;

    @Column(name = "monitor_type", nullable = false, length = 16)
    private String monitorType;

    @Column(name = "target_url", nullable = false, length = 2048)
    private String targetUrl;

    @Column(name = "http_method", nullable = false, length = 16)
    private String httpMethod = "GET";

    @Column(name = "headers_encrypted", nullable = false, columnDefinition = "TEXT")
    private String headersEncrypted = "";

    @Column(name = "request_body", columnDefinition = "TEXT")
    private String requestBody;

    @Column(name = "schedule_interval_sec", nullable = false)
    private int scheduleIntervalSec = 60;

    @Column(name = "timeout_ms", nullable = false)
    private int timeoutMs = 10000;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "assertions_json", nullable = false, columnDefinition = "jsonb")
    private String assertionsJson = "{}";

    @Column(nullable = false)
    private boolean enabled = true;

    @Column(name = "running_since")
    private Instant runningSince;

    @Column(name = "next_run_at", nullable = false)
    private Instant nextRunAt = Instant.now();

    @Column(name = "last_run_at")
    private Instant lastRunAt;

    @Column(name = "last_status", nullable = false, length = 24)
    private String lastStatus = "PENDING";

    @Column(name = "last_latency_ms")
    private Double lastLatencyMs;

    @Column(name = "last_error", length = 500)
    private String lastError;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now();

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt = Instant.now();

    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }
    public UUID getTenantId() { return tenantId; }
    public void setTenantId(UUID tenantId) { this.tenantId = tenantId; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public String getMonitorType() { return monitorType; }
    public void setMonitorType(String monitorType) { this.monitorType = monitorType; }
    public String getTargetUrl() { return targetUrl; }
    public void setTargetUrl(String targetUrl) { this.targetUrl = targetUrl; }
    public String getHttpMethod() { return httpMethod; }
    public void setHttpMethod(String httpMethod) { this.httpMethod = httpMethod; }
    public String getHeadersEncrypted() { return headersEncrypted; }
    public void setHeadersEncrypted(String headersEncrypted) { this.headersEncrypted = headersEncrypted; }
    public String getRequestBody() { return requestBody; }
    public void setRequestBody(String requestBody) { this.requestBody = requestBody; }
    public int getScheduleIntervalSec() { return scheduleIntervalSec; }
    public void setScheduleIntervalSec(int scheduleIntervalSec) { this.scheduleIntervalSec = scheduleIntervalSec; }
    public int getTimeoutMs() { return timeoutMs; }
    public void setTimeoutMs(int timeoutMs) { this.timeoutMs = timeoutMs; }
    public String getAssertionsJson() { return assertionsJson; }
    public void setAssertionsJson(String assertionsJson) { this.assertionsJson = assertionsJson; }
    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
    public Instant getRunningSince() { return runningSince; }
    public void setRunningSince(Instant runningSince) { this.runningSince = runningSince; }
    public Instant getNextRunAt() { return nextRunAt; }
    public void setNextRunAt(Instant nextRunAt) { this.nextRunAt = nextRunAt; }
    public Instant getLastRunAt() { return lastRunAt; }
    public void setLastRunAt(Instant lastRunAt) { this.lastRunAt = lastRunAt; }
    public String getLastStatus() { return lastStatus; }
    public void setLastStatus(String lastStatus) { this.lastStatus = lastStatus; }
    public Double getLastLatencyMs() { return lastLatencyMs; }
    public void setLastLatencyMs(Double lastLatencyMs) { this.lastLatencyMs = lastLatencyMs; }
    public String getLastError() { return lastError; }
    public void setLastError(String lastError) { this.lastError = lastError; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }
}
