package com.apm.platform.controlplane.api;

import com.apm.platform.controlplane.security.TenantContext;

import com.apm.platform.controlplane.api.dto.SyntheticControlDtos.*;
import com.apm.platform.controlplane.service.AuditService;
import com.apm.platform.controlplane.service.SyntheticMonitorService;
import com.apm.platform.storage.clickhouse.ClickHouseSyntheticService;
import com.apm.platform.storage.clickhouse.SyntheticDtos.SyntheticMonitorStatsDto;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/synthetics")
public class SyntheticsController {

    private final SyntheticMonitorService monitorService;
    private final ClickHouseSyntheticService clickHouseSynthetic;

    public SyntheticsController(
            SyntheticMonitorService monitorService,
            ClickHouseSyntheticService clickHouseSynthetic) {
        this.monitorService = monitorService;
        this.clickHouseSynthetic = clickHouseSynthetic;
    }

    @GetMapping("/monitors")
    @PreAuthorize("@authz.hasPermission('SYNTHETIC_READ')")
    public List<SyntheticMonitorResponse> listMonitors() {
        return monitorService.list(TenantContext.requireTenantId());
    }

    @PostMapping("/monitors")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("@authz.hasPermission('SYNTHETIC_MANAGE')")
    public SyntheticMonitorResponse createMonitor(@Valid @RequestBody CreateSyntheticMonitorRequest req) {
        return monitorService.create(TenantContext.requireTenantId(), req);
    }

    @PutMapping("/monitors/{monitorId}")
    @PreAuthorize("@authz.hasPermission('SYNTHETIC_MANAGE')")
    public SyntheticMonitorResponse updateMonitor(
            @PathVariable UUID monitorId,
            @Valid @RequestBody UpdateSyntheticMonitorRequest req) {
        return monitorService.update(TenantContext.requireTenantId(), monitorId, req);
    }

    @DeleteMapping("/monitors/{monitorId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("@authz.hasPermission('SYNTHETIC_MANAGE')")
    public void deleteMonitor(@PathVariable UUID monitorId) {
        monitorService.delete(TenantContext.requireTenantId(), monitorId);
    }

    @PostMapping("/monitors/{monitorId}/run")
    @PreAuthorize("@authz.hasPermission('SYNTHETIC_MANAGE')")
    public SyntheticMonitorResponse runNow(@PathVariable UUID monitorId) {
        return monitorService.runNow(TenantContext.requireTenantId(), monitorId);
    }

    @GetMapping("/monitors/{monitorId}/runs")
    @PreAuthorize("@authz.hasPermission('SYNTHETIC_READ')")
    public SyntheticMonitorStatsDto getRuns(
            @PathVariable UUID monitorId,
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to,
            @RequestParam(defaultValue = "50") int limit) {
        return clickHouseSynthetic.getMonitorStats(TenantContext.requireTenantId(), monitorId.toString(), from, to, limit);
    }
}
