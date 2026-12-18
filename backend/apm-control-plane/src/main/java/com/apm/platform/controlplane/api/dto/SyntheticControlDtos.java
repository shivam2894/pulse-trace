package com.apm.platform.controlplane.api.dto;

import jakarta.validation.constraints.*;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

public final class SyntheticControlDtos {

    private SyntheticControlDtos() {
    }

    public record CreateSyntheticMonitorRequest(
            @NotBlank @Size(min = 2, max = 120) String name,
            @NotBlank @Pattern(regexp = "^(HTTP|BROWSER)$", message = "monitorType must be HTTP or BROWSER")
            String monitorType,
            @NotBlank @Size(max = 2048) String targetUrl,
            @Pattern(regexp = "^(GET|POST)$", message = "httpMethod must be GET or POST")
            String httpMethod,
            Map<String, String> headers,
            @Size(max = 8192) String requestBody,
            @Min(15) @Max(86400) Integer scheduleIntervalSec,
            @Min(1000) @Max(30000) Integer timeoutMs,
            Map<String, Object> assertions,
            Boolean enabled
    ) {
    }

    public record UpdateSyntheticMonitorRequest(
            @Size(min = 2, max = 120) String name,
            @Size(max = 2048) String targetUrl,
            @Pattern(regexp = "^(GET|POST)$") String httpMethod,
            Map<String, String> headers,
            @Size(max = 8192) String requestBody,
            @Min(15) @Max(86400) Integer scheduleIntervalSec,
            @Min(1000) @Max(30000) Integer timeoutMs,
            Map<String, Object> assertions,
            Boolean enabled
    ) {
    }

    public record SyntheticMonitorResponse(
            UUID id,
            String name,
            String monitorType,
            String targetUrl,
            String httpMethod,
            boolean hasCustomHeaders,
            int scheduleIntervalSec,
            int timeoutMs,
            Map<String, Object> assertions,
            boolean enabled,
            Instant lastRunAt,
            String lastStatus,
            Double lastLatencyMs,
            String lastError,
            Instant createdAt,
            Instant updatedAt
    ) {
    }
}
