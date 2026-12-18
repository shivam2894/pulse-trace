package com.apm.platform.controlplane.security;

import org.springframework.security.core.AuthenticatedPrincipal;

import java.util.Set;
import java.util.UUID;

public class PulseTraceSamlPrincipal extends PulseTraceUserPrincipal implements AuthenticatedPrincipal {

    private final String registrationId;

    public PulseTraceSamlPrincipal(
            UUID userId,
            UUID tenantId,
            String username,
            String displayName,
            String authProvider,
            boolean active,
            long authVersion,
            Set<String> roles,
            String registrationId
    ) {
        super(userId, tenantId, username, displayName, null, authProvider, active, authVersion, roles);
        this.registrationId = registrationId;
    }

    public String getRegistrationId() {
        return registrationId;
    }

    @Override
    public String getName() {
        return getUsername();
    }
}
