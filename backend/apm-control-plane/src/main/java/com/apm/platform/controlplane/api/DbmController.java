package com.apm.platform.controlplane.api;

import com.apm.platform.controlplane.security.TenantContext;

import com.apm.platform.controlplane.api.dto.DbmControlDtos.*;
import com.apm.platform.controlplane.service.AuditService;
import com.apm.platform.controlplane.service.DbmTargetService;
import com.apm.platform.storage.clickhouse.ClickHouseDbmService;
import com.apm.platform.storage.clickhouse.DbmDtos.*;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/dbm")
public class DbmController {

    private final DbmTargetService targetService;
    private final ClickHouseDbmService clickHouseDbm;

    public DbmController(DbmTargetService targetService, ClickHouseDbmService clickHouseDbm) {
        this.targetService = targetService;
        this.clickHouseDbm = clickHouseDbm;
    }

    @GetMapping("/targets")
    @PreAuthorize("@authz.hasPermission('DBM_READ')")
    public List<DbTargetResponse> listTargets() {
        return targetService.list(TenantContext.requireTenantId());
    }

    @PostMapping("/targets")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("@authz.hasPermission('DBM_MANAGE')")
    public DbTargetResponse createTarget(@Valid @RequestBody CreateDbTargetRequest req) {
        return targetService.create(TenantContext.requireTenantId(), req);
    }

    @PutMapping("/targets/{targetId}")
    @PreAuthorize("@authz.hasPermission('DBM_MANAGE')")
    public DbTargetResponse updateTarget(
            @PathVariable UUID targetId,
            @Valid @RequestBody UpdateDbTargetRequest req) {
        return targetService.update(TenantContext.requireTenantId(), targetId, req);
    }

    @DeleteMapping("/targets/{targetId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("@authz.hasPermission('DBM_MANAGE')")
    public void deleteTarget(@PathVariable UUID targetId) {
        targetService.delete(TenantContext.requireTenantId(), targetId);
    }

    @PostMapping("/targets/{targetId}/test")
    @PreAuthorize("@authz.hasPermission('DBM_MANAGE')")
    public DbConnectionTestResponse testTarget(@PathVariable UUID targetId) {
        return targetService.testConnection(TenantContext.requireTenantId(), targetId);
    }

    @PostMapping("/targets/{targetId}/scrape")
    @PreAuthorize("@authz.hasPermission('DBM_MANAGE')")
    public DbTargetResponse scrapeTargetNow(@PathVariable UUID targetId) {
        return targetService.scrapeNow(TenantContext.requireTenantId(), targetId);
    }

    @GetMapping("/targets/{targetId}/overview")
    @PreAuthorize("@authz.hasPermission('DBM_READ')")
    public DbmOverviewDto getOverview(
            @PathVariable UUID targetId,
            @RequestParam(required = false) String engine,
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to) {
        UUID tenantId = TenantContext.requireTenantId();
        targetService.requireOwned(tenantId, targetId);
        return clickHouseDbm.getOverview(tenantId, targetId.toString(), engine, from, to);
    }

    @GetMapping("/targets/{targetId}/queries")
    @PreAuthorize("@authz.hasPermission('DBM_READ')")
    public List<DbmQuerySummaryDto> getTopQueries(
            @PathVariable UUID targetId,
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to,
            @RequestParam(defaultValue = "25") int limit) {
        UUID tenantId = TenantContext.requireTenantId();
        targetService.requireOwned(tenantId, targetId);
        return clickHouseDbm.getTopQueries(tenantId, targetId.toString(), from, to, limit);
    }

    @GetMapping("/targets/{targetId}/sessions")
    @PreAuthorize("@authz.hasPermission('DBM_READ')")
    public List<DbmSessionDto> getRecentSessions(
            @PathVariable UUID targetId,
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to,
            @RequestParam(defaultValue = "50") int limit) {
        UUID tenantId = TenantContext.requireTenantId();
        targetService.requireOwned(tenantId, targetId);
        return clickHouseDbm.getRecentSessions(tenantId, targetId.toString(), from, to, limit);
    }
}
