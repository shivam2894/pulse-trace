package com.apm.platform.controlplane.api;

import com.apm.platform.controlplane.security.TenantContext;
import com.apm.platform.controlplane.service.AuditService;
import com.apm.platform.controlplane.service.ScimTokenService;
import com.apm.platform.controlplane.service.ScimTokenService.*;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/identity/scim/tokens")
@PreAuthorize("@authz.hasPermission('USER_MANAGE')")
public class ScimAdminController {

    private final ScimTokenService scimTokenService;

    public ScimAdminController(ScimTokenService scimTokenService) {
        this.scimTokenService = scimTokenService;
    }

    @GetMapping
    public List<ScimTokenResponse> listTokens() {
        return scimTokenService.listTokens(TenantContext.requireTenantId());
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public CreatedScimTokenResponse createToken(@Valid @RequestBody CreateScimTokenRequest req) {
        return scimTokenService.createToken(TenantContext.requireTenantId(), AuditService.currentActor(), req);
    }

    @PostMapping("/{tokenId}/rotate")
    public CreatedScimTokenResponse rotateToken(@PathVariable UUID tokenId) {
        return scimTokenService.rotateToken(TenantContext.requireTenantId(), tokenId, AuditService.currentActor());
    }

    @PostMapping("/{tokenId}/revoke")
    public ScimTokenResponse revokeToken(@PathVariable UUID tokenId) {
        return scimTokenService.revokeToken(TenantContext.requireTenantId(), tokenId, AuditService.currentActor());
    }
}
