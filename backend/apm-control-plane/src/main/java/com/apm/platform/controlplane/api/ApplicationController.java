package com.apm.platform.controlplane.api;

import com.apm.platform.controlplane.security.TenantContext;

import com.apm.platform.controlplane.api.dto.ApplicationDtos.*;
import com.apm.platform.controlplane.service.ApplicationService;
import com.apm.platform.controlplane.service.AuditService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/applications")
public class ApplicationController {

    private final ApplicationService applicationService;

    public ApplicationController(ApplicationService applicationService) {
        this.applicationService = applicationService;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("@authz.hasPermission('APPLICATION_MANAGE')")
    public ApplicationResponse register(@Valid @RequestBody RegisterApplicationRequest req, Principal principal) {
        return applicationService.register(TenantContext.requireTenantId(), req, actor(principal));
    }

    @GetMapping
    @PreAuthorize("@authz.hasPermission('APPLICATION_READ')")
    public List<ApplicationResponse> list(
            @RequestParam(required = false) String environment,
            @RequestParam(defaultValue = "false") boolean includeArchived) {
        return applicationService.list(TenantContext.requireTenantId(), environment, includeArchived);
    }

    @GetMapping("/{applicationId}")
    @PreAuthorize("@authz.hasPermission('APPLICATION_READ') and @authz.canAccessApplication(#applicationId)")
    public ApplicationResponse get(@PathVariable UUID applicationId) {
        return applicationService.get(TenantContext.requireTenantId(), applicationId);
    }

    @PatchMapping("/{applicationId}")
    @PreAuthorize("@authz.hasPermission('APPLICATION_MANAGE') and @authz.canAccessApplication(#applicationId)")
    public ApplicationResponse update(
            @PathVariable UUID applicationId,
            @Valid @RequestBody UpdateApplicationRequest req,
            Principal principal) {
        return applicationService.update(TenantContext.requireTenantId(), applicationId, req, actor(principal));
    }

    @DeleteMapping("/{applicationId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("@authz.hasPermission('APPLICATION_MANAGE') and @authz.canAccessApplication(#applicationId)")
    public void archive(@PathVariable UUID applicationId, Principal principal) {
        applicationService.archive(TenantContext.requireTenantId(), applicationId, actor(principal));
    }

    @PostMapping("/{applicationId}/environments")
    @PreAuthorize("@authz.hasPermission('APPLICATION_MANAGE') and @authz.canAccessApplication(#applicationId)")
    public ApplicationResponse associateEnvironment(
            @PathVariable UUID applicationId,
            @Valid @RequestBody AssociateEnvironmentRequest req,
            Principal principal) {
        return applicationService.associateEnvironment(
                TenantContext.requireTenantId(), applicationId, req.environmentName(), actor(principal));
    }

    private String actor(Principal principal) {
        return principal != null ? principal.getName() : "admin";
    }
}
