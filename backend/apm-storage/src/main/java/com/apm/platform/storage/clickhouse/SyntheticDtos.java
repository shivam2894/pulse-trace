package com.apm.platform.storage.clickhouse;

import java.time.Instant;
import java.util.List;

public final class SyntheticDtos {

    private SyntheticDtos() {
    }

    public record SyntheticRunRecord(
            String tenantId,
            String monitorId,
            String monitorName,
            String monitorType,
            String targetUrl,
            String runId,
            String status,
            String failureCategory,
            double latencyMs,
            int httpStatus,
            String stepDiagnostics,
            String consoleErrors,
            String traceId,
            Instant timestamp
    ) {
    }

    public record SyntheticRunDto(
            String runId,
            String monitorId,
            String monitorName,
            String monitorType,
            String targetUrl,
            String status,
            String failureCategory,
            double latencyMs,
            int httpStatus,
            String stepDiagnostics,
            String consoleErrors,
            String traceId,
            Instant timestamp
    ) {
    }

    public record SyntheticMonitorStatsDto(
            String monitorId,
            long totalRuns,
            long passedRuns,
            long failedRuns,
            Double uptimePct,
            Double p95LatencyMs,
            List<SyntheticRunDto> recentRuns
    ) {
    }
}
