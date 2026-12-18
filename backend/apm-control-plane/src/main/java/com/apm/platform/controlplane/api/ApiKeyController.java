package com.apm.platform.controlplane.api;

import com.apm.platform.controlplane.security.TenantContext;

import com.apm.platform.controlplane.api.dto.ApiKeyDtos.*;
import com.apm.platform.controlplane.service.ApiKeyService;
import com.apm.platform.controlplane.service.AuditService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1")
public class ApiKeyController {

    private final ApiKeyService apiKeyService;

    public ApiKeyController(ApiKeyService apiKeyService) {
        this.apiKeyService = apiKeyService;
    }

    @GetMapping("/applications/{applicationId}/api-keys")
    @PreAuthorize("@authz.hasPermission('API_KEY_MANAGE')")
    public List<ApiKeySummaryResponse> list(@PathVariable UUID applicationId) {
        return apiKeyService.list(TenantContext.requireTenantId(), applicationId);
    }

    @PostMapping("/applications/{applicationId}/api-keys")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("@authz.hasPermission('API_KEY_MANAGE')")
    public CreateApiKeyResponse create(
            @PathVariable UUID applicationId,
            @Valid @RequestBody CreateApiKeyRequest req,
            Principal principal) {
        return apiKeyService.create(TenantContext.requireTenantId(), applicationId, req, actor(principal));
    }

    @PostMapping("/api-keys/{keyId}/revoke")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("@authz.hasPermission('API_KEY_MANAGE')")
    public void revoke(@PathVariable UUID keyId, Principal principal) {
        apiKeyService.revoke(TenantContext.requireTenantId(), keyId, actor(principal));
    }

    private String actor(Principal principal) {
        return principal != null ? principal.getName() : "admin";
    }
}
