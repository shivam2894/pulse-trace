package com.apm.platform.controlplane.api;

import com.apm.platform.controlplane.security.TenantContext;

import com.apm.platform.controlplane.api.dto.AgentDtos.*;
import com.apm.platform.controlplane.service.AgentService;
import com.apm.platform.controlplane.service.AuditService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/applications/{applicationId}")
public class AdminAgentController {

    private final AgentService agentService;

    public AdminAgentController(AgentService agentService) {
        this.agentService = agentService;
    }

    @GetMapping("/agents")
    public List<AgentInstanceResponse> listAgents(
            @PathVariable UUID applicationId,
            @RequestParam(required = false) String environment) {
        return agentService.listAgents(TenantContext.requireTenantId(), applicationId, environment);
    }

    @GetMapping("/environments/{environment}/config")
    public AgentConfigResponse getConfig(
            @PathVariable UUID applicationId,
            @PathVariable String environment) {
        return agentService.getConfigForAdmin(TenantContext.requireTenantId(), applicationId, environment);
    }

    @PutMapping("/environments/{environment}/config")
    public AgentConfigResponse updateConfig(
            @PathVariable UUID applicationId,
            @PathVariable String environment,
            @Valid @RequestBody UpdateAgentConfigRequest req,
            Principal principal) {
        String actor = principal != null ? principal.getName() : "admin";
        return agentService.updateConfig(TenantContext.requireTenantId(), applicationId, environment, req, actor);
    }
}
