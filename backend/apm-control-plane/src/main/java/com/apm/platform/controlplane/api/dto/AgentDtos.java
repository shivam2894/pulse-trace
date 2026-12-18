package com.apm.platform.controlplane.api.dto;

import jakarta.validation.constraints.*;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class AgentDtos {
    private AgentDtos() {}

    public record AgentHeartbeatRequest(
            @NotBlank @Size(min = 4, max = 128) String instanceId,
            @NotBlank String serviceName,
            @NotBlank String environment,
            @NotBlank String hostName,
            @NotBlank String agentVersion,
            @NotBlank String runtimeVersion
    ) {}

    public record AgentInstanceResponse(
            UUID id,
            String instanceId,
            String environmentName,
            String hostName,
            String agentVersion,
            String runtimeVersion,
            String status,
            Instant lastHeartbeatAt,
            Instant registeredAt
    ) {}

    public record UpdateAgentConfigRequest(
            @NotNull @DecimalMin("0.0") @DecimalMax("1.0") Double samplingRate,
            @NotNull @Min(1) Integer slowRequestThresholdMs,
            @NotNull Boolean captureSqlParameters,
            List<String> urlNormalizationRules
    ) {}

    public record AgentConfigResponse(
            String versionEtag,
            double samplingRate,
            int slowRequestThresholdMs,
            boolean captureSqlParameters,
            List<String> urlNormalizationRules
    ) {}
}
