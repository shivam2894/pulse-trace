package com.apm.platform.controlplane.api.dto;

import jakarta.validation.constraints.*;
import java.time.Instant;
import java.util.UUID;

public final class DbmControlDtos {

    private DbmControlDtos() {
    }

    public record CreateDbTargetRequest(
            @NotBlank @Pattern(regexp = "^(POSTGRESQL|MYSQL|MARIADB|REDIS|ORACLE|SQLSERVER|MONGODB)$",
                    message = "engine must be POSTGRESQL, MYSQL, MARIADB, REDIS, ORACLE, SQLSERVER, or MONGODB")
            String engine,
            @NotBlank @Size(min = 2, max = 120) String displayName,
            @NotBlank @Size(max = 255) String host,
            @Min(1) @Max(65535) int port,
            @Size(max = 128) String databaseName,
            @Size(max = 128) String username,
            @Size(max = 512) String password,
            @Min(5) @Max(3600) Integer scrapeIntervalSec,
            Boolean enabled,
            Boolean tlsEnabled,
            Boolean profilingOptIn
    ) {
        public CreateDbTargetRequest(
                String engine, String displayName, String host, int port,
                String databaseName, String username, String password,
                Integer scrapeIntervalSec, Boolean enabled) {
            this(engine, displayName, host, port, databaseName, username, password, scrapeIntervalSec, enabled, false, false);
        }
    }

    public record UpdateDbTargetRequest(
            @Size(min = 2, max = 120) String displayName,
            @Size(max = 255) String host,
            @Min(1) @Max(65535) Integer port,
            @Size(max = 128) String databaseName,
            @Size(max = 128) String username,
            @Size(max = 512) String password,
            @Min(5) @Max(3600) Integer scrapeIntervalSec,
            Boolean enabled,
            Boolean tlsEnabled,
            Boolean profilingOptIn
    ) {
        public UpdateDbTargetRequest(
                String displayName, String host, Integer port, String databaseName,
                String username, String password, Integer scrapeIntervalSec, Boolean enabled) {
            this(displayName, host, port, databaseName, username, password, scrapeIntervalSec, enabled, null, null);
        }
    }

    public record DbTargetResponse(
            UUID id,
            String engine,
            String displayName,
            String host,
            int port,
            String databaseName,
            String username,
            boolean hasPassword,
            String targetMasked,
            int scrapeIntervalSec,
            boolean enabled,
            boolean tlsEnabled,
            boolean profilingOptIn,
            Instant lastScrapeAt,
            String lastScrapeStatus,
            String lastScrapeError,
            String permissionWarnings,
            Instant createdAt,
            Instant updatedAt
    ) {
    }

    public record DbConnectionTestResponse(
            boolean connected,
            String message,
            long latencyMs
    ) {
    }
}
