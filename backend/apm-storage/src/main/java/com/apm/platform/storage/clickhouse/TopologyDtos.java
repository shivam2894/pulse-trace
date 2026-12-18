package com.apm.platform.storage.clickhouse;

import com.apm.platform.storage.clickhouse.TelemetryDtos.SamplingMetadataDto;

import java.util.List;

public final class TopologyDtos {
    private TopologyDtos() {}

    public record TopologyNodeDto(
            String id,
            String label,
            String nodeType,      // SERVICE | DATABASE | CACHE | MESSAGING | EXTERNAL
            String environment,
            long requestCount,
            long errorCount,
            double errorRate,
            double rpm,
            double avgLatencyMs,
            double p95LatencyMs,
            String health         // HEALTHY | DEGRADED | ERROR | UNKNOWN
    ) {}

    public record TopologyEdgeDto(
            String id,
            String source,
            String target,
            String environment,
            String dependencyType, // SERVICE | DATABASE | CACHE | MESSAGING | EXTERNAL
            String protocol,
            long requestCount,
            long errorCount,
            double errorRate,
            double rpm,
            double avgLatencyMs,
            double p95LatencyMs,
            String health
    ) {}

    public record TopologyGraphDto(
            List<TopologyNodeDto> nodes,
            List<TopologyEdgeDto> edges,
            String healthThresholds,
            SamplingMetadataDto sampling
    ) {}
}
