package com.apm.platform.controlplane.domain;

import jakarta.persistence.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Entity
@Table(name = "alert_rules")
public class AlertRuleEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "tenant_id", nullable = false)
    private UUID tenantId;

    @Column(nullable = false, length = 160)
    private String name;

    @Column(columnDefinition = "TEXT")
    private String description;

    @Column(name = "rule_type", nullable = false, length = 24)
    private String ruleType;

    @Column(nullable = false, length = 64)
    private String metric;

    @Column(name = "service_name", length = 160)
    private String serviceName;

    @Column(length = 80)
    private String environment;

    @Column(name = "aggregation_window_seconds", nullable = false)
    private int aggregationWindowSeconds = 300;

    @Column(name = "evaluation_interval_seconds", nullable = false)
    private int evaluationIntervalSeconds = 60;

    @Column(nullable = false, length = 16)
    private String operator = "GT";

    @Column
    private Double threshold;

    @Column(name = "consecutive_breaches", nullable = false)
    private int consecutiveBreaches = 1;

    @Column(name = "baseline_method", length = 32)
    private String baselineMethod;

    @Column(name = "baseline_sensitivity")
    private Double baselineSensitivity = 3.0;

    @Column(name = "baseline_window_hours")
    private Integer baselineWindowHours = 24;

    @Column(name = "min_data_points")
    private Integer minDataPoints = 10;

    @Column(nullable = false, length = 24)
    private String severity = "WARNING";

    @Column(nullable = false)
    private boolean enabled = true;

    @Column(name = "cooldown_seconds", nullable = false)
    private int cooldownSeconds = 300;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "notification_channel_ids", nullable = false, columnDefinition = "jsonb")
    private List<String> notificationChannelIds = new ArrayList<>();

    @Column(name = "created_by", nullable = false, length = 120)
    private String createdBy;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt = Instant.now();

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt = Instant.now();

    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }
    public UUID getTenantId() { return tenantId; }
    public void setTenantId(UUID tenantId) { this.tenantId = tenantId; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public String getDescription() { return description; }
    public void setDescription(String description) { this.description = description; }
    public String getRuleType() { return ruleType; }
    public void setRuleType(String ruleType) { this.ruleType = ruleType; }
    public String getMetric() { return metric; }
    public void setMetric(String metric) { this.metric = metric; }
    public String getServiceName() { return serviceName; }
    public void setServiceName(String serviceName) { this.serviceName = serviceName; }
    public String getEnvironment() { return environment; }
    public void setEnvironment(String environment) { this.environment = environment; }
    public int getAggregationWindowSeconds() { return aggregationWindowSeconds; }
    public void setAggregationWindowSeconds(int aggregationWindowSeconds) { this.aggregationWindowSeconds = aggregationWindowSeconds; }
    public int getEvaluationIntervalSeconds() { return evaluationIntervalSeconds; }
    public void setEvaluationIntervalSeconds(int evaluationIntervalSeconds) { this.evaluationIntervalSeconds = evaluationIntervalSeconds; }
    public String getOperator() { return operator; }
    public void setOperator(String operator) { this.operator = operator; }
    public Double getThreshold() { return threshold; }
    public void setThreshold(Double threshold) { this.threshold = threshold; }
    public int getConsecutiveBreaches() { return consecutiveBreaches; }
    public void setConsecutiveBreaches(int consecutiveBreaches) { this.consecutiveBreaches = consecutiveBreaches; }
    public String getBaselineMethod() { return baselineMethod; }
    public void setBaselineMethod(String baselineMethod) { this.baselineMethod = baselineMethod; }
    public Double getBaselineSensitivity() { return baselineSensitivity; }
    public void setBaselineSensitivity(Double baselineSensitivity) { this.baselineSensitivity = baselineSensitivity; }
    public Integer getBaselineWindowHours() { return baselineWindowHours; }
    public void setBaselineWindowHours(Integer baselineWindowHours) { this.baselineWindowHours = baselineWindowHours; }
    public Integer getMinDataPoints() { return minDataPoints; }
    public void setMinDataPoints(Integer minDataPoints) { this.minDataPoints = minDataPoints; }
    public String getSeverity() { return severity; }
    public void setSeverity(String severity) { this.severity = severity; }
    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
    public int getCooldownSeconds() { return cooldownSeconds; }
    public void setCooldownSeconds(int cooldownSeconds) { this.cooldownSeconds = cooldownSeconds; }
    public List<String> getNotificationChannelIds() { return notificationChannelIds; }
    public void setNotificationChannelIds(List<String> notificationChannelIds) { this.notificationChannelIds = notificationChannelIds; }
    public String getCreatedBy() { return createdBy; }
    public void setCreatedBy(String createdBy) { this.createdBy = createdBy; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }
}
