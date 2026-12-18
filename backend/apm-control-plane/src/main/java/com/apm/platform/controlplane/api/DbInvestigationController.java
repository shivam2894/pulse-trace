package com.apm.platform.controlplane.api;

import com.apm.platform.controlplane.api.dto.DbInvestigationDtos.*;
import com.apm.platform.controlplane.security.TenantContext;
import com.apm.platform.controlplane.service.DbInvestigationService;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/dbm/investigation")
public class DbInvestigationController {

    private final DbInvestigationService investigationService;

    public DbInvestigationController(DbInvestigationService investigationService) {
        this.investigationService = investigationService;
    }

    @GetMapping("/targets/{targetId}/locks-and-waits")
    @PreAuthorize("@authz.hasPermission('DBM_READ')")
    public DbLockAndWaitInvestigationResponse getLocksAndWaits(
            @PathVariable UUID targetId,
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to) {
        return investigationService.getLockAndWaitInvestigation(TenantContext.requireTenantId(), targetId, from, to);
    }

    @GetMapping("/targets/{targetId}/trace-links")
    @PreAuthorize("@authz.hasPermission('DBM_READ')")
    public TraceToSqlCorrelationResponse getTraceLinks(
            @PathVariable UUID targetId,
            @RequestParam(required = false) String queryId,
            @RequestParam(required = false) String normalizedSql,
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to) {
        return investigationService.correlateQueryToTraces(
                TenantContext.requireTenantId(), targetId, queryId, normalizedSql, from, to);
    }

    @PatchMapping("/targets/{targetId}/explain-opt-in")
    @PreAuthorize("@authz.hasPermission('DBM_MANAGE')")
    public Map<String, Object> setExplainOptIn(
            @PathVariable UUID targetId,
            @RequestBody ExplainOptInRequest req,
            Principal principal) {
        String actor = principal != null ? principal.getName() : "admin";
        investigationService.setExplainOptIn(TenantContext.requireTenantId(), targetId, req.enabled(), actor);
        return Map.of("targetId", targetId, "explainOptIn", req.enabled());
    }

    @PostMapping("/targets/{targetId}/explain")
    @PreAuthorize("@authz.hasPermission('DBM_MANAGE')")
    public SafeExplainResponse runSafeExplain(
            @PathVariable UUID targetId,
            @Valid @RequestBody SafeExplainRequest req,
            Principal principal) {
        String actor = principal != null ? principal.getName() : "admin";
        return investigationService.executeSafeExplain(TenantContext.requireTenantId(), targetId, req.sql(), actor);
    }
}
