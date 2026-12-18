package com.apm.platform.storage.clickhouse;

import java.time.Instant;
import java.util.List;

public final class SloAndReleaseStorageDtos {

    private SloAndReleaseStorageDtos() {}

    public record SliWindowStats(
            long totalSamples,
            long badSamples,
            long goodSamples,
            Double sliPercent,
            long bucketCount
    ) {}

    public record SloHistoryBucket(
            Instant timestamp,
            long totalSamples,
            long badSamples,
            Double sliPercent,
            Double burnRate
    ) {}

    public record WindowMetricsSummary(
            Instant from,
            Instant to,
            long requestCount,
            long errorCount,
            double requestRateRpm,
            double errorRatePct,
            Double p50Ms,
            Double p95Ms,
            Double p99Ms,
            List<String> versions
    ) {}
}
