package com.apm.platform.storage.clickhouse;

import java.util.List;
import java.util.Map;

public final class TelemetryDtos {
    private TelemetryDtos() {}

    public record ServiceComparisonDto(
            long previousRequestCount,
            long previousErrorCount,
            double previousErrorRate,
            double previousAvgLatencyMs,
            double previousP95LatencyMs,
            Double requestCountDeltaPct,
            Double avgLatencyDeltaPct,
            Double p95LatencyDeltaPct,
            Double errorRateDeltaPctPoints,
            boolean available
    ) {}

    public record SamplingMetadataDto(
            String metricPopulation,
            String metricSource,
            String traceRetentionPolicy,
            boolean headSampledPossible,
            boolean inverseMultiplierApplied,
            String resolutionUsed
    ) {}

    public record ServiceSummaryDto(
            String serviceName,
            String environment,
            long requestCount,
            long errorCount,
            double errorRate,
            double avgLatencyMs,
            double p95LatencyMs,
            List<Long> throughputSeries,
            ServiceComparisonDto dayBefore,
            SamplingMetadataDto sampling
    ) {}

    public record ServiceTimeSeriesPointDto(
            String timestamp,
            long requestCount,
            long errorCount,
            double errorRate,
            double avgLatencyMs,
            double p95LatencyMs
    ) {}

    public record ServiceTimeSeriesDto(
            String serviceName,
            String environment,
            long bucketSeconds,
            List<ServiceTimeSeriesPointDto> points,
            List<ServiceTimeSeriesPointDto> dayBeforePoints,
            SamplingMetadataDto sampling
    ) {}

    public record TraceSummaryDto(
            String traceId,
            String rootServiceName,
            String rootSpanName,
            String environment,
            String startTime,
            double durationMs,
            long spanCount,
            long errorCount,
            String httpMethod,
            String httpRoute,
            String httpStatusCode
    ) {}

    public record TraceSearchResponse(
            List<TraceSummaryDto> items,
            int limit,
            int offset
    ) {}

    public record SpanEventDto(
            String timestamp,
            String name,
            Map<String, String> attributes
    ) {}

    public record SpanDto(
            String spanId,
            String parentSpanId,
            String serviceName,
            String spanName,
            String spanKind,
            String startTime,
            double offsetMs,
            double durationMs,
            String statusCode,
            String statusMessage,
            Map<String, String> resourceAttributes,
            Map<String, String> spanAttributes,
            List<SpanEventDto> events
    ) {}

    public record TraceDetailDto(
            String traceId,
            String rootServiceName,
            String rootSpanName,
            String startTime,
            double totalDurationMs,
            int spanCount,
            long errorCount,
            List<SpanDto> spans
    ) {}

    public record StackFrameDto(
            String raw,
            String className,
            String methodName,
            String fileName,
            Integer lineNumber,
            boolean libraryFrame,
            boolean culprit
    ) {}

    public record ErrorOccurrenceDto(
            String traceId,
            String spanId,
            String timestamp,
            String serviceName,
            String environment,
            String spanName,
            String message,
            String httpMethod,
            String httpRoute,
            String httpStatusCode
    ) {}

    public record ErrorGroupSummaryDto(
            String fingerprint,
            String serviceName,
            String environment,
            String exceptionType,
            String normalizedMessage,
            String sampleMessage,
            String culprit,
            String culpritStatus,
            long occurrenceCount,
            long rollupErrorCount,
            long affectedTracesCount,
            String firstSeen,
            String lastSeen,
            String latestTraceId,
            List<Long> trendSeries
    ) {}

    public record ErrorGroupSearchResponse(
            List<ErrorGroupSummaryDto> items,
            int limit,
            int offset,
            boolean rawScanCapped,
            long totalRollupErrors
    ) {}

    public record ErrorGroupDetailDto(
            String fingerprint,
            String serviceName,
            String environment,
            String exceptionType,
            String normalizedMessage,
            String sampleMessage,
            String culprit,
            String culpritStatus,
            long occurrenceCount,
            long affectedTracesCount,
            String firstSeen,
            String lastSeen,
            String rawStacktrace,
            List<StackFrameDto> stackFrames,
            List<Long> trendSeries,
            List<ErrorOccurrenceDto> occurrences
    ) {}
}
