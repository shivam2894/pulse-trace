package com.apm.platform.controlplane.api;

import com.apm.platform.controlplane.security.TenantContext;

import com.apm.platform.controlplane.api.dto.DashboardDtos.*;
import com.apm.platform.controlplane.service.AuditService;
import com.apm.platform.controlplane.service.DashboardService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/dashboards")
public class DashboardController {

    private final DashboardService dashboardService;

    public DashboardController(DashboardService dashboardService) {
        this.dashboardService = dashboardService;
    }

    @GetMapping
    public List<DashboardSummaryDto> list(Authentication auth) {
        return dashboardService.list(TenantContext.requireTenantId(), actor(auth));
    }

    @GetMapping("/{id}")
    public DashboardDto get(@PathVariable UUID id, Authentication auth) {
        return dashboardService.get(TenantContext.requireTenantId(), id, actor(auth));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public DashboardDto create(@Valid @RequestBody CreateDashboardRequest req, Authentication auth) {
        return dashboardService.create(TenantContext.requireTenantId(), req, actor(auth));
    }

    @PutMapping("/{id}")
    public DashboardDto update(
            @PathVariable UUID id,
            @Valid @RequestBody UpdateDashboardRequest req,
            Authentication auth) {
        return dashboardService.update(TenantContext.requireTenantId(), id, req, actor(auth));
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable UUID id, Authentication auth) {
        dashboardService.delete(TenantContext.requireTenantId(), id, actor(auth));
    }

    @PostMapping("/{id}/duplicate")
    @ResponseStatus(HttpStatus.CREATED)
    public DashboardDto duplicate(@PathVariable UUID id, Authentication auth) {
        return dashboardService.duplicate(TenantContext.requireTenantId(), id, actor(auth));
    }

    private static String actor(Authentication auth) {
        return auth != null ? auth.getName() : "admin";
    }
}
