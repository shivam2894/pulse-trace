package com.apm.platform.storage.clickhouse;

import java.time.Instant;
import java.util.List;
import java.util.Map;

public final class Phase8Dtos {

    private Phase8Dtos() {
    }

    // ---- Infrastructure DTOs ----
    public record HostSummaryDto(
            String hostName,
            double cpuUtilizationPct,
            double memoryUtilizationPct,
            double load1m,
            double load5m,
            double load15m,
            double diskIoBytes,
            double networkIoBytes,
            long networkErrors,
            Long processCount,
            long containerCount,
            List<String> services,
            Instant lastSeen
    ) {
    }

    public record InfraMetricPointDto(
            Instant timestamp,
            String metricName,
            double avgValue,
            double minValue,
            double maxValue
    ) {
    }

    public record ContainerSummaryDto(
            String containerId,
            String containerName,
            String hostName,
            String imageName,
            double cpuUtilizationPct,
            double memoryPercent,
            double memoryUsageBytes,
            double memoryLimitBytes,
            double rxBytes,
            double txBytes,
            long droppedPackets,
            String serviceName,
            Instant lastSeen
    ) {
    }

    public record InfraServiceLinkDto(
            String serviceName,
            String hostName,
            String containerId,
            String containerName
    ) {
    }

    public record InfraTopologyDto(
            List<HostSummaryDto> hosts,
            List<ContainerSummaryDto> containers,
            List<InfraServiceLinkDto> serviceLinks
    ) {
    }

    // ---- Log Management DTOs ----
    public record LogRecordDto(
            Instant timestamp,
            String traceId,
            String spanId,
            String severityText,
            int severityNumber,
            String serviceName,
            String environment,
            String hostName,
            String containerName,
            String body,
            Map<String, String> resourceAttributes,
            Map<String, String> logAttributes
    ) {
    }

    public record LogSearchResponseDto(
            List<LogRecordDto> logs,
            long totalCount,
            int nextOffset,
            boolean hasMore
    ) {
    }

    public record LogHistogramBucketDto(
            Instant bucket,
            long traceCount,
            long debugCount,
            long infoCount,
            long warnCount,
            long errorCount,
            long fatalCount
    ) {
    }

    // ---- Browser RUM DTOs ----
    public record RumIngestEventDto(
            String eventType,
            String route,
            String urlPath,
            String vitalName,
            Double vitalValue,
            String vitalRating,
            Double ttfbMs,
            Double fcpMs,
            Double domLoadMs,
            String errorMessage,
            String errorStack,
            String browserName,
            String osName,
            String deviceType,
            String sessionId,
            String traceId,
            String spanId,
            Instant timestamp
    ) {
    }

    public record RumIngestBatchRequestDto(
            String appName,
            String environment,
            List<RumIngestEventDto> events
    ) {
    }

    public record RumVitalSummaryDto(
            String vitalName,
            double p75Value,
            double avgValue,
            long sampleCount,
            double goodPct,
            double poorPct,
            String rating
    ) {
    }

    public record RumTimeseriesPointDto(
            Instant bucket,
            long pageViews,
            long jsErrors,
            double lcpP75Ms,
            double inpP75Ms,
            double clsP75
    ) {
    }

    public record RumBreakdownDto(
            String name,
            long count,
            double sharePct
    ) {
    }

    public record RumOverviewDto(
            String appName,
            String environment,
            long pageViews,
            long jsErrors,
            double jsErrorRatePct,
            List<RumVitalSummaryDto> vitals,
            List<RumTimeseriesPointDto> timeseries,
            List<RumBreakdownDto> browsers,
            List<RumBreakdownDto> devices
    ) {
    }

    public record RumRoutePerformanceDto(
            String route,
            long pageViews,
            double lcpP75Ms,
            double inpP75Ms,
            double clsP75,
            double ttfbAvgMs,
            long jsErrors
    ) {
    }

    public record RumErrorSummaryDto(
            String errorMessage,
            String route,
            String browserName,
            long occurrences,
            Instant lastSeen,
            String sampleTraceId
    ) {
    }
}
