package com.apm.platform.controlplane.security;

import java.util.UUID;

public record ApiKeyPrincipal(
        UUID keyId,
        UUID tenantId,
        UUID applicationId,
        UUID environmentId,
        String keyPrefix
) {
}
