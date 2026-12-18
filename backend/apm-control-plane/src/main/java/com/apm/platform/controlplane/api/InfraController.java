package com.apm.platform.controlplane.api;

import com.apm.platform.controlplane.security.TenantContext;

import com.apm.platform.controlplane.service.AuditService;
import com.apm.platform.storage.clickhouse.ClickHouseInfraQueryService;
import com.apm.platform.storage.clickhouse.Phase8Dtos.*;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.List;

@RestController
@RequestMapping("/api/v1/infra")
public class InfraController {

    private final ClickHouseInfraQueryService infraQueryService;

    public InfraController(ClickHouseInfraQueryService infraQueryService) {
        this.infraQueryService = infraQueryService;
    }

    @GetMapping("/hosts")
    public List<HostSummaryDto> listHosts(
            @RequestParam(required = false) String search,
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to) {
        return infraQueryService.listHosts(TenantContext.requireTenantId(), search, from, to);
    }

    @GetMapping("/hosts/{hostName}/metrics")
    public List<InfraMetricPointDto> getHostMetrics(
            @PathVariable String hostName,
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to) {
        return infraQueryService.getHostMetrics(TenantContext.requireTenantId(), hostName, from, to);
    }

    @GetMapping("/containers")
    public List<ContainerSummaryDto> listContainers(
            @RequestParam(required = false) String hostName,
            @RequestParam(required = false) String search,
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to) {
        return infraQueryService.listContainers(TenantContext.requireTenantId(), hostName, search, from, to);
    }

    @GetMapping("/containers/{containerName}/metrics")
    public List<InfraMetricPointDto> getContainerMetrics(
            @PathVariable String containerName,
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to) {
        return infraQueryService.getContainerMetrics(TenantContext.requireTenantId(), containerName, from, to);
    }

    @GetMapping("/topology")
    public InfraTopologyDto getInfraTopology(
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to) {
        return infraQueryService.getInfraTopology(TenantContext.requireTenantId(), from, to);
    }
}
