package com.apm.platform.controlplane.api;

import com.apm.platform.controlplane.security.TenantContext;

import com.apm.platform.controlplane.service.AuditService;
import com.apm.platform.storage.clickhouse.ClickHouseJvmQueryService;
import com.apm.platform.storage.clickhouse.JvmDtos.*;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.List;

@RestController
@RequestMapping("/api/v1/jvm")
public class JvmController {

    private final ClickHouseJvmQueryService jvmQueryService;

    public JvmController(ClickHouseJvmQueryService jvmQueryService) {
        this.jvmQueryService = jvmQueryService;
    }

    @GetMapping("/services")
    public List<JvmServiceOptionDto> listServices(
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to) {
        return jvmQueryService.listJvmServices(TenantContext.requireTenantId(), from, to);
    }

    @GetMapping("/overview")
    public JvmOverviewDto getOverview(
            @RequestParam(required = false) String serviceName,
            @RequestParam(required = false) String environment,
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to) {
        return jvmQueryService.getOverview(TenantContext.requireTenantId(), serviceName, environment, from, to);
    }
}
