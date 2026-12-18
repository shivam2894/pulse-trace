package com.apm.platform.controlplane.api;

import com.apm.platform.controlplane.security.TenantContext;
import com.apm.platform.controlplane.service.AuditService;
import com.apm.platform.controlplane.service.SamlAdminService;
import com.apm.platform.controlplane.service.SamlAdminService.*;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/identity/saml/providers")
@PreAuthorize("@authz.hasPermission('USER_MANAGE')")
public class SamlAdminController {

    private final SamlAdminService samlAdminService;

    public SamlAdminController(SamlAdminService samlAdminService) {
        this.samlAdminService = samlAdminService;
    }

    @GetMapping
    public List<SamlIdpResponse> listProviders() {
        return samlAdminService.list(TenantContext.requireTenantId());
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public SamlIdpResponse createProvider(@Valid @RequestBody SamlIdpRequest req) {
        return samlAdminService.create(TenantContext.requireTenantId(), AuditService.currentActor(), req);
    }

    @PutMapping("/{id}")
    public SamlIdpResponse updateProvider(@PathVariable UUID id, @RequestBody SamlIdpRequest req) {
        return samlAdminService.update(TenantContext.requireTenantId(), id, AuditService.currentActor(), req);
    }

    @PostMapping("/{id}/rotate-certificate")
    public SamlIdpResponse rotateCertificate(@PathVariable UUID id, @RequestBody RotateCertRequest req) {
        return samlAdminService.rotateCertificate(TenantContext.requireTenantId(), id, AuditService.currentActor(), req);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteProvider(@PathVariable UUID id) {
        samlAdminService.delete(TenantContext.requireTenantId(), id, AuditService.currentActor());
    }
}
