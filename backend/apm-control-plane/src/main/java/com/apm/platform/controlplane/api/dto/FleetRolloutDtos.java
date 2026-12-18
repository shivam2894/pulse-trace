package com.apm.platform.controlplane.api.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class FleetRolloutDtos {
    private FleetRolloutDtos() {}

    public record CreateFleetRolloutRequest(
            @NotBlank @Size(max = 160) String name,
            @Size(max = 32) String agentType,
            UUID environmentId,
            @NotBlank @Size(max = 131072) String configYaml,
            List<Integer> wavePercentages,
            @Min(1) @Max(100) Integer healthThresholdPct,
            @Min(1) @Max(3600) Integer observationSeconds,
            Boolean autoRollback,
            Boolean startImmediately
    ) {}

    public record FleetRolloutTargetDto(
            UUID id,
            UUID fleetAgentId,
            String instanceUid,
            int waveNumber,
            int cohortOrder,
            String previousConfigHash,
            String targetStatus,
            String lastError,
            Instant dispatchedAt,
            Instant verifiedAt,
            Instant rolledBackAt
    ) {}

    public record FleetRolloutSummaryDto(
            UUID id,
            String name,
            String agentType,
            UUID environmentId,
            String targetConfigHash,
            String status,
            int currentWave,
            List<Integer> wavePercentages,
            int healthThresholdPct,
            int observationSeconds,
            boolean autoRollback,
            int totalTargets,
            int healthyTargets,
            int failedTargets,
            int rolledBackTargets,
            String validationError,
            String failureReason,
            String createdBy,
            Instant waveStartedAt,
            Instant createdAt,
            Instant updatedAt,
            Instant completedAt
    ) {}

    public record FleetRolloutDetailDto(
            UUID id,
            String name,
            String agentType,
            UUID environmentId,
            String targetConfigYaml,
            String targetConfigHash,
            String status,
            int currentWave,
            List<Integer> wavePercentages,
            int healthThresholdPct,
            int observationSeconds,
            boolean autoRollback,
            int totalTargets,
            int healthyTargets,
            int failedTargets,
            int rolledBackTargets,
            String validationError,
            String failureReason,
            String createdBy,
            Instant waveStartedAt,
            Instant createdAt,
            Instant updatedAt,
            Instant completedAt,
            List<FleetRolloutTargetDto> targets
    ) {}
}
