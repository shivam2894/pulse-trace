package com.apm.platform.controlplane.api;

import com.apm.platform.controlplane.api.dto.AgentDtos.AgentConfigResponse;
import com.apm.platform.controlplane.api.dto.AgentDtos.AgentHeartbeatRequest;
import com.apm.platform.controlplane.security.ApiKeyPrincipal;
import com.apm.platform.controlplane.service.AgentService;
import jakarta.validation.Valid;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.concurrent.TimeUnit;

@RestController
@RequestMapping("/api/v1/agents")
public class AgentController {

    private final AgentService agentService;

    public AgentController(AgentService agentService) {
        this.agentService = agentService;
    }

    @PostMapping("/heartbeat")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void heartbeat(@Valid @RequestBody AgentHeartbeatRequest req, Authentication authentication) {
        ApiKeyPrincipal principal = (ApiKeyPrincipal) authentication.getPrincipal();
        agentService.recordHeartbeat(principal, req);
    }

    @GetMapping("/config")
    public ResponseEntity<AgentConfigResponse> getConfig(
            @RequestParam String serviceName,
            @RequestParam String environment,
            @RequestHeader(value = "If-None-Match", required = false) String ifNoneMatch,
            Authentication authentication) {
        ApiKeyPrincipal principal = (ApiKeyPrincipal) authentication.getPrincipal();
        AgentConfigResponse cfg = agentService.getConfigForAgent(principal, serviceName, environment);

        CacheControl cc = CacheControl.maxAge(30, TimeUnit.SECONDS).mustRevalidate();
        String quotedEtag = "\"" + cfg.versionEtag() + "\"";
        if (ifNoneMatch != null) {
            String normalized = ifNoneMatch.trim().replace("\"", "");
            if (normalized.equals(cfg.versionEtag())) {
                return ResponseEntity.status(HttpStatus.NOT_MODIFIED)
                        .eTag(cfg.versionEtag())
                        .cacheControl(cc)
                        .build();
            }
        }
        return ResponseEntity.ok()
                .eTag(cfg.versionEtag())
                .cacheControl(cc)
                .body(cfg);
    }
}
