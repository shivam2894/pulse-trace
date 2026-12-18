package com.apm.platform.controlplane.api.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

public final class DashboardDtos {
    private DashboardDtos() {}

    public record CreateDashboardRequest(
            @NotBlank @Size(max = 160) String name,
            @Size(max = 1000) String description,
            @Pattern(regexp = "PRIVATE|TENANT") String visibility,
            Map<String, Object> config
    ) {}

    public record UpdateDashboardRequest(
            @NotBlank @Size(max = 160) String name,
            @Size(max = 1000) String description,
            @Pattern(regexp = "PRIVATE|TENANT") String visibility,
            Map<String, Object> config
    ) {}

    public record DashboardSummaryDto(
            UUID id,
            String name,
            String description,
            String ownerUsername,
            String visibility,
            int schemaVersion,
            int panelCount,
            Instant createdAt,
            Instant updatedAt
    ) {}

    public record DashboardDto(
            UUID id,
            UUID tenantId,
            String name,
            String description,
            String ownerUsername,
            String visibility,
            int schemaVersion,
            Map<String, Object> config,
            Instant createdAt,
            Instant updatedAt
    ) {}
}
