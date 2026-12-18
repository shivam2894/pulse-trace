package com.apm.platform.profiling;

import tools.jackson.databind.JsonNode;

import java.util.List;

public final class ProfilingDtos {

    private ProfilingDtos() {}

    public record ProfilingStatusResponse(
            boolean enabled,
            boolean available,
            String message
    ) {}

    public record HotspotItem(
            String functionName,
            long selfValue,
            long totalValue,
            double pctOfTotal
    ) {}

    public record ProfileMoverItem(
            String functionName,
            long baselineSelf,
            long comparisonSelf,
            long deltaSelf,
            double baselinePct,
            double comparisonPct,
            double deltaPctPoints,
            String direction
    ) {}

    public record TraceCorrelationResponse(
            String serviceName,
            String environment,
            String profileType,
            String traceId,
            String spanId,
            long fromMs,
            long toMs,
            String correlationMode,
            String correlationLabel,
            String explanation,
            long totalSamples,
            List<HotspotItem> topHotspots,
            JsonNode flamegraph
    ) {}

    public record ProfileComparisonResponse(
            String serviceName,
            String environment,
            String profileType,
            long baselineFromMs,
            long baselineToMs,
            long comparisonFromMs,
            long comparisonToMs,
            boolean baselineAvailable,
            boolean comparisonAvailable,
            long baselineTotal,
            long comparisonTotal,
            long deltaTotal,
            Double deltaPct,
            String explanation,
            List<ProfileMoverItem> topMovers,
            JsonNode diff
    ) {}

    public record DeploymentComparisonResponse(
            String serviceName,
            String environment,
            String profileType,
            String deployedAt,
            int windowMinutes,
            String classification,
            String disclaimer,
            ProfileComparisonResponse comparison
    ) {}
}
