package com.apm.platform.controlplane.domain;

import jakarta.persistence.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Entity
@Table(name = "fleet_rollouts")
public class FleetRolloutEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "tenant_id", nullable = false)
    private UUID tenantId;

    @Column(name = "name", nullable = false, length = 160)
    private String name;

    @Column(name = "agent_type", length = 32)
    private String agentType;

    @Column(name = "environment_id")
    private UUID environmentId;

    @Column(name = "target_config_yaml", nullable = false)
    private String targetConfigYaml;

    @Column(name = "target_config_hash", nullable = false, length = 128)
    private String targetConfigHash;

    @Column(name = "status", nullable = false, length = 32)
    private String status = "DRAFT";

    @Column(name = "current_wave", nullable = false)
    private int currentWave = 0;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "wave_percentages", nullable = false, columnDefinition = "jsonb")
    private List<Integer> wavePercentages = List.of(10, 50, 100);

    @Column(name = "health_threshold_pct", nullable = false)
    private int healthThresholdPct = 100;

    @Column(name = "observation_seconds", nullable = false)
    private int observationSeconds = 30;

    @Column(name = "wave_started_at")
    private Instant waveStartedAt;

    @Column(name = "auto_rollback", nullable = false)
    private boolean autoRollback = true;

    @Column(name = "validation_error")
    private String validationError;

    @Column(name = "failure_reason")
    private String failureReason;

    @Column(name = "total_targets", nullable = false)
    private int totalTargets = 0;

    @Column(name = "created_by", nullable = false, length = 160)
    private String createdBy;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now();

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt = Instant.now();

    @Column(name = "completed_at")
    private Instant completedAt;

    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }
    public UUID getTenantId() { return tenantId; }
    public void setTenantId(UUID tenantId) { this.tenantId = tenantId; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public String getAgentType() { return agentType; }
    public void setAgentType(String agentType) { this.agentType = agentType; }
    public UUID getEnvironmentId() { return environmentId; }
    public void setEnvironmentId(UUID environmentId) { this.environmentId = environmentId; }
    public String getTargetConfigYaml() { return targetConfigYaml; }
    public void setTargetConfigYaml(String targetConfigYaml) { this.targetConfigYaml = targetConfigYaml; }
    public String getTargetConfigHash() { return targetConfigHash; }
    public void setTargetConfigHash(String targetConfigHash) { this.targetConfigHash = targetConfigHash; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public int getCurrentWave() { return currentWave; }
    public void setCurrentWave(int currentWave) { this.currentWave = currentWave; }
    public List<Integer> getWavePercentages() { return wavePercentages; }
    public void setWavePercentages(List<Integer> wavePercentages) { this.wavePercentages = wavePercentages; }
    public int getHealthThresholdPct() { return healthThresholdPct; }
    public void setHealthThresholdPct(int healthThresholdPct) { this.healthThresholdPct = healthThresholdPct; }
    public int getObservationSeconds() { return observationSeconds; }
    public void setObservationSeconds(int observationSeconds) { this.observationSeconds = observationSeconds; }
    public Instant getWaveStartedAt() { return waveStartedAt; }
    public void setWaveStartedAt(Instant waveStartedAt) { this.waveStartedAt = waveStartedAt; }
    public boolean isAutoRollback() { return autoRollback; }
    public void setAutoRollback(boolean autoRollback) { this.autoRollback = autoRollback; }
    public String getValidationError() { return validationError; }
    public void setValidationError(String validationError) { this.validationError = validationError; }
    public String getFailureReason() { return failureReason; }
    public void setFailureReason(String failureReason) { this.failureReason = failureReason; }
    public int getTotalTargets() { return totalTargets; }
    public void setTotalTargets(int totalTargets) { this.totalTargets = totalTargets; }
    public String getCreatedBy() { return createdBy; }
    public void setCreatedBy(String createdBy) { this.createdBy = createdBy; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }
    public Instant getCompletedAt() { return completedAt; }
    public void setCompletedAt(Instant completedAt) { this.completedAt = completedAt; }
}
