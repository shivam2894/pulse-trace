package com.apm.platform.controlplane.api;

import com.apm.platform.controlplane.api.dto.FleetDtos.*;
import com.apm.platform.controlplane.security.TenantContext;
import com.apm.platform.controlplane.service.FleetService;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/fleet/agents")
public class FleetController {

    private final FleetService fleetService;

    public FleetController(FleetService fleetService) {
        this.fleetService = fleetService;
    }

    @GetMapping
    @PreAuthorize("@authz.hasPermission('APPLICATION_READ')")
    public UnifiedFleetInventoryResponse listFleetAgents(
            @RequestParam(required = false) String search,
            @RequestParam(required = false) String agentType,
            @RequestParam(required = false) String status) {
        return fleetService.listUnifiedFleet(TenantContext.requireTenantId(), search, agentType, status);
    }

    @GetMapping("/{agentId}")
    @PreAuthorize("@authz.hasPermission('APPLICATION_READ')")
    public UnifiedFleetAgentDetail getFleetAgent(@PathVariable UUID agentId) {
        return fleetService.getAgentDetail(TenantContext.requireTenantId(), agentId);
    }

    @PutMapping("/{agentId}/config")
    @PreAuthorize("@authz.hasPermission('AGENT_CONFIG_MANAGE')")
    public UnifiedFleetAgentDetail updateFleetAgentConfig(
            @PathVariable UUID agentId,
            @Valid @RequestBody UpdateFleetConfigRequest req,
            Principal principal) {
        String actor = principal != null ? principal.getName() : "admin";
        return fleetService.updateDesiredConfig(TenantContext.requireTenantId(), agentId, req, actor);
    }
}
