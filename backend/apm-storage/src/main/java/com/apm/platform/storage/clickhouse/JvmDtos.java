package com.apm.platform.storage.clickhouse;

import java.time.Instant;
import java.util.List;

public final class JvmDtos {

    private JvmDtos() {
    }

    public record JvmServiceOptionDto(
            String serviceName,
            List<String> environments
    ) {
    }

    public record JvmSummaryDto(
            Double heapUsedBytes,
            Double heapCommittedBytes,
            Double heapMaxBytes,
            Double nonHeapUsedBytes,
            Double memoryUtilizationPct,
            Long gcPauseCount,
            Double gcPauseAvgMs,
            Double gcPauseP95Ms,
            Long liveThreads,
            Long daemonThreads,
            Long nonDaemonThreads,
            Double processCpuUtilizationPct,
            Long cpuCount,
            Long loadedClasses,
            Double hikariActiveConnections,
            Double hikariIdleConnections,
            Double hikariPendingThreads,
            Double hikariConnectionTimeouts,
            Double tomcatBusyThreads,
            Double tomcatCurrentThreads,
            Double tomcatMaxThreads,
            Double tomcatCurrentConnections
    ) {
    }

    public record JvmTimeseriesPointDto(
            Instant timestamp,
            Double heapUsedMb,
            Double heapCommittedMb,
            Double nonHeapUsedMb,
            Double gcPauseAvgMs,
            Long gcCount,
            Long liveThreads,
            Double cpuPct,
            Double hikariActive,
            Double hikariIdle,
            Double hikariPending,
            Double tomcatBusy,
            Double tomcatCurrent
    ) {
    }

    public record JvmOverviewDto(
            String serviceName,
            String environment,
            long sampleCount,
            JvmSummaryDto summary,
            List<JvmTimeseriesPointDto> timeseries
    ) {
    }
}
