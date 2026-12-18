package com.apm.platform.controlplane.domain;

import jakarta.persistence.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

@Entity
@Table(
        name = "fleet_agents",
        uniqueConstraints = {
                @UniqueConstraint(name = "uq_fleet_agent_tenant_uid", columnNames = {"tenant_id", "instance_uid"})
        }
)
public class FleetAgentEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "tenant_id", nullable = false)
    private UUID tenantId;

    @Column(name = "application_id")
    private UUID applicationId;

    @Column(name = "environment_id")
    private UUID environmentId;

    @Column(name = "instance_uid", nullable = false, length = 128)
    private String instanceUid;

    @Column(name = "agent_type", nullable = false, length = 32)
    private String agentType = "OTEL_COLLECTOR";

    @Column(name = "protocol", nullable = false, length = 16)
    private String protocol = "OPAMP";

    @Column(name = "agent_name", nullable = false, length = 160)
    private String agentName;

    @Column(name = "service_identity", length = 160)
    private String serviceIdentity;

    @Column(name = "agent_version", nullable = false, length = 64)
    private String agentVersion = "unknown";

    @Column(name = "runtime_platform", length = 160)
    private String runtimePlatform;

    @Column(name = "host_name", length = 255)
    private String hostName;

    @Column(name = "connection_status", nullable = false, length = 24)
    private String connectionStatus = "OFFLINE";

    @Column(name = "last_seen_at", nullable = false)
    private Instant lastSeenAt = Instant.now();

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "capabilities", nullable = false, columnDefinition = "jsonb")
    private Map<String, Object> capabilities = new LinkedHashMap<>();

    @Column(name = "health_status", nullable = false, length = 32)
    private String healthStatus = "UNKNOWN";

    @Column(name = "health_detail")
    private String healthDetail;

    @Column(name = "desired_config_yaml")
    private String desiredConfigYaml;

    @Column(name = "desired_config_hash", length = 128)
    private String desiredConfigHash;

    @Column(name = "effective_config_yaml")
    private String effectiveConfigYaml;

    @Column(name = "effective_config_hash", length = 128)
    private String effectiveConfigHash;

    @Column(name = "config_status", nullable = false, length = 32)
    private String configStatus = "UNSET";

    @Column(name = "last_config_error")
    private String lastConfigError;

    @Column(name = "registered_at", nullable = false, updatable = false)
    private Instant registeredAt = Instant.now();

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt = Instant.now();

    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }
    public UUID getTenantId() { return tenantId; }
    public void setTenantId(UUID tenantId) { this.tenantId = tenantId; }
    public UUID getApplicationId() { return applicationId; }
    public void setApplicationId(UUID applicationId) { this.applicationId = applicationId; }
    public UUID getEnvironmentId() { return environmentId; }
    public void setEnvironmentId(UUID environmentId) { this.environmentId = environmentId; }
    public String getInstanceUid() { return instanceUid; }
    public void setInstanceUid(String instanceUid) { this.instanceUid = instanceUid; }
    public String getAgentType() { return agentType; }
    public void setAgentType(String agentType) { this.agentType = agentType; }
    public String getProtocol() { return protocol; }
    public void setProtocol(String protocol) { this.protocol = protocol; }
    public String getAgentName() { return agentName; }
    public void setAgentName(String agentName) { this.agentName = agentName; }
    public String getServiceIdentity() { return serviceIdentity; }
    public void setServiceIdentity(String serviceIdentity) { this.serviceIdentity = serviceIdentity; }
    public String getAgentVersion() { return agentVersion; }
    public void setAgentVersion(String agentVersion) { this.agentVersion = agentVersion; }
    public String getRuntimePlatform() { return runtimePlatform; }
    public void setRuntimePlatform(String runtimePlatform) { this.runtimePlatform = runtimePlatform; }
    public String getHostName() { return hostName; }
    public void setHostName(String hostName) { this.hostName = hostName; }
    public String getConnectionStatus() { return connectionStatus; }
    public void setConnectionStatus(String connectionStatus) { this.connectionStatus = connectionStatus; }
    public Instant getLastSeenAt() { return lastSeenAt; }
    public void setLastSeenAt(Instant lastSeenAt) { this.lastSeenAt = lastSeenAt; }
    public Map<String, Object> getCapabilities() { return capabilities; }
    public void setCapabilities(Map<String, Object> capabilities) { this.capabilities = capabilities; }
    public String getHealthStatus() { return healthStatus; }
    public void setHealthStatus(String healthStatus) { this.healthStatus = healthStatus; }
    public String getHealthDetail() { return healthDetail; }
    public void setHealthDetail(String healthDetail) { this.healthDetail = healthDetail; }
    public String getDesiredConfigYaml() { return desiredConfigYaml; }
    public void setDesiredConfigYaml(String desiredConfigYaml) { this.desiredConfigYaml = desiredConfigYaml; }
    public String getDesiredConfigHash() { return desiredConfigHash; }
    public void setDesiredConfigHash(String desiredConfigHash) { this.desiredConfigHash = desiredConfigHash; }
    public String getEffectiveConfigYaml() { return effectiveConfigYaml; }
    public void setEffectiveConfigYaml(String effectiveConfigYaml) { this.effectiveConfigYaml = effectiveConfigYaml; }
    public String getEffectiveConfigHash() { return effectiveConfigHash; }
    public void setEffectiveConfigHash(String effectiveConfigHash) { this.effectiveConfigHash = effectiveConfigHash; }
    public String getConfigStatus() { return configStatus; }
    public void setConfigStatus(String configStatus) { this.configStatus = configStatus; }
    public String getLastConfigError() { return lastConfigError; }
    public void setLastConfigError(String lastConfigError) { this.lastConfigError = lastConfigError; }
    public Instant getRegisteredAt() { return registeredAt; }
    public void setRegisteredAt(Instant registeredAt) { this.registeredAt = registeredAt; }
    public Instant getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }
}
