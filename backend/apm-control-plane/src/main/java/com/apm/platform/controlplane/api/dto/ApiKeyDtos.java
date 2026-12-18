package com.apm.platform.controlplane.api.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.util.UUID;

public final class ApiKeyDtos {
    private ApiKeyDtos() {}

    public record CreateApiKeyRequest(
            @NotBlank @Size(min = 2, max = 80) String label,
            @Pattern(regexp = "^[a-z0-9-]{2,64}$", message = "environmentName must be lowercase alphanumeric/hyphen")
            String environmentName,
            Instant expiresAt
    ) {}

    public record CreateApiKeyResponse(
            UUID id,
            String keyPrefix,
            String rawKey,
            String environmentName,
            String status,
            Instant expiresAt,
            Instant createdAt
    ) {}

    public record ApiKeySummaryResponse(
            UUID id,
            String label,
            String keyPrefix,
            String environmentName,
            String status,
            Instant createdAt,
            Instant lastUsedAt,
            Instant revokedAt,
            Instant expiresAt
    ) {}
}
