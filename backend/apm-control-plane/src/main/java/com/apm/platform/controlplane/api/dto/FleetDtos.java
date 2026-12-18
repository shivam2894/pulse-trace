package com.apm.platform.controlplane.api.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public final class FleetDtos {
    private FleetDtos() {}

    public record FleetOverviewResponse(
            int totalAgents,
            int onlineAgents,
            int staleAgents,
            int offlineAgents,
            int configFailures,
            Map<String, Integer> byType,
            Map<String, Integer> byProtocol
    ) {}

    public record UnifiedFleetAgentItem(
            UUID id,
            String instanceUid,
            String agentName,
            String agentType,
            String protocol,
            UUID applicationId,
            String applicationName,
            String serviceIdentity,
            String environmentName,
            String hostName,
            String agentVersion,
            String runtimePlatform,
            String connectionStatus,
            String healthStatus,
            String configStatus,
            String desiredConfigHash,
            String effectiveConfigHash,
            String lastConfigError,
            Instant lastSeenAt,
            Instant registeredAt
    ) {}

    public record UnifiedFleetAgentDetail(
            UUID id,
            String instanceUid,
            String agentName,
            String agentType,
            String protocol,
            UUID applicationId,
            String applicationName,
            String serviceIdentity,
            String environmentName,
            String hostName,
            String agentVersion,
            String runtimePlatform,
            String connectionStatus,
            String healthStatus,
            String healthDetail,
            Map<String, Object> capabilities,
            String desiredConfigYaml,
            String desiredConfigHash,
            String effectiveConfigYaml,
            String effectiveConfigHash,
            String configStatus,
            String lastConfigError,
            Instant lastSeenAt,
            Instant registeredAt,
            Instant updatedAt
    ) {}

    public record UnifiedFleetInventoryResponse(
            FleetOverviewResponse overview,
            List<UnifiedFleetAgentItem> agents
    ) {}

    public record UpdateFleetConfigRequest(
            @NotBlank @Size(max = 131072) String configYaml
    ) {}

    public record OpampAuthenticateRequest(
            @NotBlank String apiKey
    ) {}

    public record OpampAuthenticateResponse(
            UUID tenantId,
            UUID applicationId,
            UUID environmentId,
            String environmentName,
            String serviceName
    ) {}

    public record OpampStatusReportRequest(
            @NotNull UUID tenantId,
            UUID applicationId,
            UUID environmentId,
            @NotBlank @Size(max = 128) String instanceUid,
            @NotBlank @Size(max = 32) String agentType,
            @NotBlank @Size(max = 160) String agentName,
            @Size(max = 160) String serviceIdentity,
            @Size(max = 64) String agentVersion,
            @Size(max = 160) String runtimePlatform,
            @Size(max = 255) String hostName,
            @NotBlank @Size(max = 24) String connectionStatus,
            Map<String, Object> capabilities,
            @Size(max = 32) String healthStatus,
            String healthDetail,
            String effectiveConfigYaml,
            @Size(max = 128) String effectiveConfigHash,
            @Size(max = 32) String configStatus,
            String lastConfigError
    ) {}

    public record OpampDesiredConfigResponse(
            UUID id,
            UUID tenantId,
            String instanceUid,
            String desiredConfigYaml,
            String desiredConfigHash,
            String configStatus
    ) {}
}
