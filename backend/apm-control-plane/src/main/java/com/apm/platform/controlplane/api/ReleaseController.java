package com.apm.platform.controlplane.api;

import com.apm.platform.controlplane.api.dto.SloAndReleaseDtos.DeploymentMarkerRequest;
import com.apm.platform.controlplane.api.dto.SloAndReleaseDtos.DeploymentMarkerResponse;
import com.apm.platform.controlplane.api.dto.SloAndReleaseDtos.DeploymentRegressionResponse;
import com.apm.platform.controlplane.security.ApiKeyPrincipal;
import com.apm.platform.controlplane.security.TenantContext;
import com.apm.platform.controlplane.service.DeploymentMarkerService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
public class ReleaseController {

    private final DeploymentMarkerService deploymentService;

    public ReleaseController(DeploymentMarkerService deploymentService) {
        this.deploymentService = deploymentService;
    }

    @PostMapping("/api/v1/releases/deployments")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAnyRole('ORG_ADMIN', 'OPERATOR', 'DEVELOPER', 'ADMIN')")
    public DeploymentMarkerResponse createDeployment(
            @Valid @RequestBody DeploymentMarkerRequest request,
            Authentication auth) {
        String actor = auth != null ? auth.getName() : "system";
        return deploymentService.recordDeployment(TenantContext.requireTenantId(), actor, request);
    }

    @PostMapping("/api/v1/agents/releases/deployments")
    @ResponseStatus(HttpStatus.CREATED)
    public DeploymentMarkerResponse ingestDeploymentWithApiKey(
            @Valid @RequestBody DeploymentMarkerRequest request,
            Authentication auth) {
        if (auth == null || !(auth.getPrincipal() instanceof ApiKeyPrincipal principal)) {
            throw new IllegalArgumentException("Valid API key principal required");
        }
        return deploymentService.recordDeployment(
                principal.tenantId(), "api-key:" + principal.keyPrefix(), request);
    }

    @GetMapping("/api/v1/releases/deployments")
    public List<DeploymentMarkerResponse> listDeployments(
            @RequestParam(required = false) String serviceName,
            @RequestParam(required = false) String environment,
            @RequestParam(defaultValue = "50") int limit) {
        return deploymentService.listDeployments(TenantContext.requireTenantId(), serviceName, environment, limit);
    }

    @GetMapping("/api/v1/releases/deployments/{id}")
    public DeploymentMarkerResponse getDeployment(@PathVariable UUID id) {
        return deploymentService.getDeployment(TenantContext.requireTenantId(), id);
    }

    @GetMapping("/api/v1/releases/deployments/{id}/regression")
    public DeploymentRegressionResponse analyzeRegression(
            @PathVariable UUID id,
            @RequestParam(defaultValue = "30") int windowMinutes) {
        return deploymentService.analyzeRegression(TenantContext.requireTenantId(), id, windowMinutes);
    }

    @GetMapping("/api/v1/releases/services/{serviceId}/history")
    public List<DeploymentMarkerResponse> getServiceHistory(
            @PathVariable String serviceId,
            @RequestParam(required = false) String environment,
            @RequestParam(defaultValue = "50") int limit) {
        return deploymentService.listDeployments(TenantContext.requireTenantId(), serviceId, environment, limit);
    }
}
