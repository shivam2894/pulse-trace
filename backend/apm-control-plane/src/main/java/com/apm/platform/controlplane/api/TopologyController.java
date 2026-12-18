package com.apm.platform.controlplane.api;

import com.apm.platform.controlplane.security.TenantContext;

import com.apm.platform.controlplane.service.AuditService;
import com.apm.platform.storage.clickhouse.ClickHouseTopologyService;
import com.apm.platform.storage.clickhouse.TelemetryDtos.TraceSummaryDto;
import com.apm.platform.storage.clickhouse.TopologyDtos.TopologyGraphDto;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.List;

@RestController
@RequestMapping("/api/v1/topology")
public class TopologyController {

    private final ClickHouseTopologyService topologyService;

    public TopologyController(ClickHouseTopologyService topologyService) {
        this.topologyService = topologyService;
    }

    @GetMapping
    public TopologyGraphDto getTopology(
            @RequestParam(required = false) String environment,
            @RequestParam(required = false) String focusService,
            @RequestParam(defaultValue = "0") int depth,
            @RequestParam(required = false) String dependencyType,
            @RequestParam(required = false) String healthStatus,
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to) {
        return topologyService.getTopology(
                TenantContext.requireTenantId(),
                environment,
                focusService,
                depth,
                dependencyType,
                healthStatus,
                from,
                to);
    }

    @GetMapping("/traces")
    public List<TraceSummaryDto> getRelatedTraces(
            @RequestParam(required = false) String source,
            @RequestParam(required = false) String target,
            @RequestParam(required = false) String environment,
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to,
            @RequestParam(defaultValue = "10") int limit) {
        return topologyService.getRelatedTraces(
                TenantContext.requireTenantId(),
                source,
                target,
                environment,
                from,
                to,
                limit);
    }
}
