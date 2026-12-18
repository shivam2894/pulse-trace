package com.apm.platform.controlplane.api;

import com.apm.platform.controlplane.api.dto.FleetRolloutDtos.*;
import com.apm.platform.controlplane.security.TenantContext;
import com.apm.platform.controlplane.service.FleetRolloutService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/fleet/rollouts")
public class FleetRolloutController {

    private final FleetRolloutService rolloutService;

    public FleetRolloutController(FleetRolloutService rolloutService) {
        this.rolloutService = rolloutService;
    }

    @GetMapping
    @PreAuthorize("@authz.hasPermission('APPLICATION_READ')")
    public List<FleetRolloutSummaryDto> listRollouts() {
        return rolloutService.listRollouts(TenantContext.requireTenantId());
    }

    @GetMapping("/{rolloutId}")
    @PreAuthorize("@authz.hasPermission('APPLICATION_READ')")
    public FleetRolloutDetailDto getRollout(@PathVariable UUID rolloutId) {
        return rolloutService.getRollout(TenantContext.requireTenantId(), rolloutId);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("@authz.hasPermission('AGENT_CONFIG_MANAGE')")
    public FleetRolloutDetailDto createRollout(
            @Valid @RequestBody CreateFleetRolloutRequest req,
            Principal principal) {
        String actor = principal != null ? principal.getName() : "admin";
        return rolloutService.createRollout(TenantContext.requireTenantId(), req, actor);
    }

    @PostMapping("/{rolloutId}/start")
    @PreAuthorize("@authz.hasPermission('AGENT_CONFIG_MANAGE')")
    public FleetRolloutDetailDto startRollout(@PathVariable UUID rolloutId, Principal principal) {
        String actor = principal != null ? principal.getName() : "admin";
        return rolloutService.startRollout(TenantContext.requireTenantId(), rolloutId, actor);
    }

    @PostMapping("/{rolloutId}/pause")
    @PreAuthorize("@authz.hasPermission('AGENT_CONFIG_MANAGE')")
    public FleetRolloutDetailDto pauseRollout(@PathVariable UUID rolloutId, Principal principal) {
        String actor = principal != null ? principal.getName() : "admin";
        return rolloutService.pauseRollout(TenantContext.requireTenantId(), rolloutId, actor);
    }

    @PostMapping("/{rolloutId}/resume")
    @PreAuthorize("@authz.hasPermission('AGENT_CONFIG_MANAGE')")
    public FleetRolloutDetailDto resumeRollout(@PathVariable UUID rolloutId, Principal principal) {
        String actor = principal != null ? principal.getName() : "admin";
        return rolloutService.resumeRollout(TenantContext.requireTenantId(), rolloutId, actor);
    }

    @PostMapping("/{rolloutId}/cancel")
    @PreAuthorize("@authz.hasPermission('AGENT_CONFIG_MANAGE')")
    public FleetRolloutDetailDto cancelRollout(@PathVariable UUID rolloutId, Principal principal) {
        String actor = principal != null ? principal.getName() : "admin";
        return rolloutService.cancelRollout(TenantContext.requireTenantId(), rolloutId, actor);
    }

    @PostMapping("/{rolloutId}/rollback")
    @PreAuthorize("@authz.hasPermission('AGENT_CONFIG_MANAGE')")
    public FleetRolloutDetailDto rollbackRollout(
            @PathVariable UUID rolloutId,
            @RequestBody(required = false) Map<String, String> body,
            Principal principal) {
        String actor = principal != null ? principal.getName() : "admin";
        String reason = body != null ? body.get("reason") : null;
        return rolloutService.rollbackRollout(TenantContext.requireTenantId(), rolloutId, reason, actor);
    }

    @PostMapping("/{rolloutId}/evaluate")
    @PreAuthorize("@authz.hasPermission('AGENT_CONFIG_MANAGE')")
    public FleetRolloutDetailDto evaluateRollout(@PathVariable UUID rolloutId) {
        return rolloutService.evaluateRollout(TenantContext.requireTenantId(), rolloutId);
    }
}
