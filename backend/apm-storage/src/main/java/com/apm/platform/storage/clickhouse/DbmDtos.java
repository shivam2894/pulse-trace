package com.apm.platform.storage.clickhouse;

import java.time.Instant;
import java.util.List;
import java.util.Map;

public final class DbmDtos {

    private DbmDtos() {
    }

    public record DbmMetricSample(
            String tenantId,
            String targetId,
            String targetName,
            String engine,
            String metricName,
            Instant bucket1m,
            double value
    ) {
    }

    public record DbmQuerySample(
            String tenantId,
            String targetId,
            String targetName,
            String engine,
            String queryId,
            String normalizedSql,
            long calls,
            double totalTimeMs,
            double meanTimeMs,
            long rowsAffected,
            Instant timestamp
    ) {
    }

    public record DbmSessionSample(
            String tenantId,
            String targetId,
            String targetName,
            String engine,
            String pid,
            String username,
            String state,
            String waitEvent,
            String blockingPid,
            double durationMs,
            String queryId,
            String normalizedSql,
            String traceId,
            Instant timestamp
    ) {
    }

    public record DbmTimeseriesPointDto(
            Instant timestamp,
            String metricName,
            double value
    ) {
    }

    public record DbmOverviewDto(
            String targetId,
            String engine,
            Map<String, Double> latestMetrics,
            List<DbmTimeseriesPointDto> timeseries
    ) {
    }

    public record DbmQuerySummaryDto(
            String queryId,
            String normalizedSql,
            long totalCalls,
            double totalTimeMs,
            double meanTimeMs,
            long totalRows,
            Instant lastSeen
    ) {
    }

    public record DbmSessionDto(
            String pid,
            String username,
            String state,
            String waitEvent,
            String blockingPid,
            double durationMs,
            String queryId,
            String normalizedSql,
            String traceId,
            Instant timestamp
    ) {
    }

    public record DbmTraceSpanLinkDto(
            String traceId,
            String spanId,
            String serviceName,
            String spanName,
            String dbSystem,
            String dbStatement,
            double durationMs,
            String correlationType,
            Instant timestamp
    ) {
    }

    public record DbmWaitEvidenceDto(
            long blockedSessions,
            double maxWaitMs,
            String topWaitEvent,
            String sampleBlockerPid,
            String sampleQueryId
    ) {
    }
}
