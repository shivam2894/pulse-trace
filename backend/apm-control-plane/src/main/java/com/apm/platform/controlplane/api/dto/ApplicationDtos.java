package com.apm.platform.controlplane.api.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class ApplicationDtos {
    private ApplicationDtos() {}

    public record RegisterApplicationRequest(
            @NotBlank @Size(min = 2, max = 100) String name,
            @NotBlank @Pattern(regexp = "^[a-z0-9][a-z0-9._-]{1,98}[a-z0-9]$",
                    message = "serviceName must be 3-100 lowercase alphanumeric, dot, underscore, or hyphen characters")
            String serviceName,
            @NotBlank @Pattern(regexp = "^(java|dotnet|nodejs|python|go|browser)$",
                    message = "language must be one of: java, dotnet, nodejs, python, go, browser")
            String language,
            @Pattern(regexp = "^[a-z0-9-]{2,64}$", message = "environment must be lowercase alphanumeric/hyphen")
            String environment,
            @Size(max = 500) String description
    ) {}

    public record UpdateApplicationRequest(
            @Size(min = 2, max = 100) String name,
            @Size(max = 500) String description
    ) {}

    public record AssociateEnvironmentRequest(
            @NotBlank @Pattern(regexp = "^[a-z0-9-]{2,64}$") String environmentName
    ) {}

    public record ApplicationResponse(
            UUID id,
            UUID tenantId,
            String name,
            String serviceName,
            String language,
            String description,
            String status,
            List<String> environments,
            Instant createdAt,
            Instant updatedAt
    ) {}

    public record CreateEnvironmentRequest(
            @NotBlank @Pattern(regexp = "^[a-z0-9-]{2,64}$",
                    message = "environment name must be 2-64 lowercase alphanumeric or hyphen characters")
            String name
    ) {}

    public record EnvironmentResponse(
            UUID id,
            String name,
            Instant createdAt
    ) {}
}
