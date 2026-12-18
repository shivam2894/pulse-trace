package com.apm.platform.controlplane.domain;

import jakarta.persistence.*;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(
        name = "fleet_rollout_targets",
        uniqueConstraints = {
                @UniqueConstraint(name = "uq_rollout_target", columnNames = {"rollout_id", "fleet_agent_id"})
        }
)
public class FleetRolloutTargetEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "rollout_id", nullable = false)
    private UUID rolloutId;

    @Column(name = "tenant_id", nullable = false)
    private UUID tenantId;

    @Column(name = "fleet_agent_id", nullable = false)
    private UUID fleetAgentId;

    @Column(name = "instance_uid", nullable = false, length = 128)
    private String instanceUid;

    @Column(name = "wave_number", nullable = false)
    private int waveNumber;

    @Column(name = "cohort_order", nullable = false)
    private int cohortOrder;

    @Column(name = "previous_config_yaml")
    private String previousConfigYaml;

    @Column(name = "previous_config_hash", length = 128)
    private String previousConfigHash;

    @Column(name = "target_status", nullable = false, length = 32)
    private String targetStatus = "PENDING";

    @Column(name = "last_error")
    private String lastError;

    @Column(name = "dispatched_at")
    private Instant dispatchedAt;

    @Column(name = "verified_at")
    private Instant verifiedAt;

    @Column(name = "rolled_back_at")
    private Instant rolledBackAt;

    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }
    public UUID getRolloutId() { return rolloutId; }
    public void setRolloutId(UUID rolloutId) { this.rolloutId = rolloutId; }
    public UUID getTenantId() { return tenantId; }
    public void setTenantId(UUID tenantId) { this.tenantId = tenantId; }
    public UUID getFleetAgentId() { return fleetAgentId; }
    public void setFleetAgentId(UUID fleetAgentId) { this.fleetAgentId = fleetAgentId; }
    public String getInstanceUid() { return instanceUid; }
    public void setInstanceUid(String instanceUid) { this.instanceUid = instanceUid; }
    public int getWaveNumber() { return waveNumber; }
    public void setWaveNumber(int waveNumber) { this.waveNumber = waveNumber; }
    public int getCohortOrder() { return cohortOrder; }
    public void setCohortOrder(int cohortOrder) { this.cohortOrder = cohortOrder; }
    public String getPreviousConfigYaml() { return previousConfigYaml; }
    public void setPreviousConfigYaml(String previousConfigYaml) { this.previousConfigYaml = previousConfigYaml; }
    public String getPreviousConfigHash() { return previousConfigHash; }
    public void setPreviousConfigHash(String previousConfigHash) { this.previousConfigHash = previousConfigHash; }
    public String getTargetStatus() { return targetStatus; }
    public void setTargetStatus(String targetStatus) { this.targetStatus = targetStatus; }
    public String getLastError() { return lastError; }
    public void setLastError(String lastError) { this.lastError = lastError; }
    public Instant getDispatchedAt() { return dispatchedAt; }
    public void setDispatchedAt(Instant dispatchedAt) { this.dispatchedAt = dispatchedAt; }
    public Instant getVerifiedAt() { return verifiedAt; }
    public void setVerifiedAt(Instant verifiedAt) { this.verifiedAt = verifiedAt; }
    public Instant getRolledBackAt() { return rolledBackAt; }
    public void setRolledBackAt(Instant rolledBackAt) { this.rolledBackAt = rolledBackAt; }
}
