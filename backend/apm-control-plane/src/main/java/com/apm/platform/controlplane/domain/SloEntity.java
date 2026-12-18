package com.apm.platform.controlplane.domain;

import jakarta.persistence.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Entity
@Table(name = "slos")
public class SloEntity {

    @Id
    private UUID id;

    @Column(name = "tenant_id", nullable = false)
    private UUID tenantId;

    @Column(name = "application_id")
    private UUID applicationId;

    @Column(nullable = false, length = 160)
    private String name;

    @Column(columnDefinition = "TEXT")
    private String description;

    @Column(name = "service_name", nullable = false, length = 160)
    private String serviceName;

    @Column(nullable = false, length = 80)
    private String environment = "default";

    @Column(name = "sli_type", nullable = false, length = 32)
    private String sliType;

    @Column(name = "evaluation_window_days", nullable = false)
    private int evaluationWindowDays = 30;

    @Column(name = "target_percentage", nullable = false)
    private double targetPercentage = 99.9;

    @Column(name = "latency_threshold_ms")
    private Double latencyThresholdMs;

    @Column(name = "throughput_min_rpm")
    private Double throughputMinRpm;

    @Column(name = "custom_metric_name", length = 160)
    private String customMetricName;

    @Column(name = "custom_metric_operator", length = 16)
    private String customMetricOperator;

    @Column(name = "custom_metric_threshold")
    private Double customMetricThreshold;

    @Column(name = "filter_http_route", length = 255)
    private String filterHttpRoute;

    @Column(name = "burn_rate_policy", nullable = false, length = 32)
    private String burnRatePolicy = "MULTI_WINDOW_SRE";

    @Column(name = "fast_burn_threshold", nullable = false)
    private double fastBurnThreshold = 14.4;

    @Column(name = "slow_burn_threshold", nullable = false)
    private double slowBurnThreshold = 6.0;

    @Column(name = "min_sample_requests", nullable = false)
    private int minSampleRequests = 20;

    @Column(nullable = false, length = 24)
    private String severity = "CRITICAL";

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "notification_channel_ids", nullable = false, columnDefinition = "jsonb")
    private List<UUID> notificationChannelIds = new ArrayList<>();

    @Column(name = "linked_alert_rule_id")
    private UUID linkedAlertRuleId;

    @Column(nullable = false)
    private boolean enabled = true;

    @Column(name = "created_by", nullable = false, length = 120)
    private String createdBy;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @PrePersist
    public void prePersist() {
        Instant now = Instant.now();
        if (id == null) id = UUID.randomUUID();
        if (createdAt == null) createdAt = now;
        if (updatedAt == null) updatedAt = now;
    }

    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }
    public UUID getTenantId() { return tenantId; }
    public void setTenantId(UUID tenantId) { this.tenantId = tenantId; }
    public UUID getApplicationId() { return applicationId; }
    public void setApplicationId(UUID applicationId) { this.applicationId = applicationId; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public String getDescription() { return description; }
    public void setDescription(String description) { this.description = description; }
    public String getServiceName() { return serviceName; }
    public void setServiceName(String serviceName) { this.serviceName = serviceName; }
    public String getEnvironment() { return environment; }
    public void setEnvironment(String environment) { this.environment = environment; }
    public String getSliType() { return sliType; }
    public void setSliType(String sliType) { this.sliType = sliType; }
    public int getEvaluationWindowDays() { return evaluationWindowDays; }
    public void setEvaluationWindowDays(int evaluationWindowDays) { this.evaluationWindowDays = evaluationWindowDays; }
    public double getTargetPercentage() { return targetPercentage; }
    public void setTargetPercentage(double targetPercentage) { this.targetPercentage = targetPercentage; }
    public Double getLatencyThresholdMs() { return latencyThresholdMs; }
    public void setLatencyThresholdMs(Double latencyThresholdMs) { this.latencyThresholdMs = latencyThresholdMs; }
    public Double getThroughputMinRpm() { return throughputMinRpm; }
    public void setThroughputMinRpm(Double throughputMinRpm) { this.throughputMinRpm = throughputMinRpm; }
    public String getCustomMetricName() { return customMetricName; }
    public void setCustomMetricName(String customMetricName) { this.customMetricName = customMetricName; }
    public String getCustomMetricOperator() { return customMetricOperator; }
    public void setCustomMetricOperator(String customMetricOperator) { this.customMetricOperator = customMetricOperator; }
    public Double getCustomMetricThreshold() { return customMetricThreshold; }
    public void setCustomMetricThreshold(Double customMetricThreshold) { this.customMetricThreshold = customMetricThreshold; }
    public String getFilterHttpRoute() { return filterHttpRoute; }
    public void setFilterHttpRoute(String filterHttpRoute) { this.filterHttpRoute = filterHttpRoute; }
    public String getBurnRatePolicy() { return burnRatePolicy; }
    public void setBurnRatePolicy(String burnRatePolicy) { this.burnRatePolicy = burnRatePolicy; }
    public double getFastBurnThreshold() { return fastBurnThreshold; }
    public void setFastBurnThreshold(double fastBurnThreshold) { this.fastBurnThreshold = fastBurnThreshold; }
    public double getSlowBurnThreshold() { return slowBurnThreshold; }
    public void setSlowBurnThreshold(double slowBurnThreshold) { this.slowBurnThreshold = slowBurnThreshold; }
    public int getMinSampleRequests() { return minSampleRequests; }
    public void setMinSampleRequests(int minSampleRequests) { this.minSampleRequests = minSampleRequests; }
    public String getSeverity() { return severity; }
    public void setSeverity(String severity) { this.severity = severity; }
    public List<UUID> getNotificationChannelIds() { return notificationChannelIds; }
    public void setNotificationChannelIds(List<UUID> notificationChannelIds) {
        this.notificationChannelIds = notificationChannelIds != null ? notificationChannelIds : new ArrayList<>();
    }
    public UUID getLinkedAlertRuleId() { return linkedAlertRuleId; }
    public void setLinkedAlertRuleId(UUID linkedAlertRuleId) { this.linkedAlertRuleId = linkedAlertRuleId; }
    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
    public String getCreatedBy() { return createdBy; }
    public void setCreatedBy(String createdBy) { this.createdBy = createdBy; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }
}
