package com.apm.platform.controlplane.api;

import com.apm.platform.controlplane.security.ApiKeyPrincipal;
import com.apm.platform.controlplane.service.ApiKeyService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Optional;

/**
 * Internal Envoy ext_authz endpoint for OTLP telemetry authentication.
 * Validates X-APM-API-Key (30s Caffeine cache) and returns authoritative
 * X-PulseTrace-Tenant-Id, X-PulseTrace-Application-Id, and X-PulseTrace-Environment-Id headers.
 * Never logs or echoes raw API keys.
 */
@RestController
public class InternalOtlpAuthController {

    public static final String HEADER_API_KEY = "X-APM-API-Key";
    public static final String HEADER_TENANT_ID = "X-PulseTrace-Tenant-Id";
    public static final String HEADER_APPLICATION_ID = "X-PulseTrace-Application-Id";
    public static final String HEADER_ENVIRONMENT_ID = "X-PulseTrace-Environment-Id";

    private final ApiKeyService apiKeyService;

    public InternalOtlpAuthController(ApiKeyService apiKeyService) {
        this.apiKeyService = apiKeyService;
    }

    @RequestMapping({"/api/v1/internal/auth/otlp", "/api/v1/internal/auth/otlp/**"})
    public ResponseEntity<Void> authorize(
            @RequestHeader(value = HEADER_API_KEY, required = false) String apiKey) {
        Optional<ApiKeyPrincipal> principal = apiKeyService.authenticateCachedForOtlp(apiKey);
        if (principal.isEmpty()) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        ApiKeyPrincipal p = principal.get();
        String envId = p.environmentId() != null ? p.environmentId().toString() : "unscoped";
        return ResponseEntity.ok()
                .header(HEADER_TENANT_ID, p.tenantId().toString())
                .header(HEADER_APPLICATION_ID, p.applicationId().toString())
                .header(HEADER_ENVIRONMENT_ID, envId)
                .build();
    }
}
