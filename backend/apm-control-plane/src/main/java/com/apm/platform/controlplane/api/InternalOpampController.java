package com.apm.platform.controlplane.api;

import com.apm.platform.controlplane.api.dto.FleetDtos.*;
import com.apm.platform.controlplane.service.FleetService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

/**
 * Internal endpoints for pulsetrace-opamp-server, protected by InternalSharedSecretFilter.
 */
@RestController
@RequestMapping("/api/v1/internal/opamp")
public class InternalOpampController {

    private final FleetService fleetService;

    public InternalOpampController(FleetService fleetService) {
        this.fleetService = fleetService;
    }

    @PostMapping("/authenticate")
    public ResponseEntity<OpampAuthenticateResponse> authenticate(
            @Valid @RequestBody OpampAuthenticateRequest req) {
        return fleetService.authenticateOpampAgent(req.apiKey())
                .map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.status(HttpStatus.UNAUTHORIZED).build());
    }

    @PostMapping("/agents/report")
    public OpampDesiredConfigResponse reportAgentStatus(
            @Valid @RequestBody OpampStatusReportRequest req) {
        return fleetService.upsertOpampReport(req);
    }

    @GetMapping("/agents/{tenantId}/{instanceUid}/desired-config")
    public OpampDesiredConfigResponse getDesiredConfig(
            @PathVariable UUID tenantId,
            @PathVariable String instanceUid) {
        return fleetService.getDesiredConfigForInternal(tenantId, instanceUid);
    }
}
