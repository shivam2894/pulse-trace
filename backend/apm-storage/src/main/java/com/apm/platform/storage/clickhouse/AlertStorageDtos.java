package com.apm.platform.storage.clickhouse;

import java.time.Instant;
import java.util.List;

public final class AlertStorageDtos {

    private AlertStorageDtos() {
    }

    public record AlertSignalDefinition(
            String id,
            String label,
            String unit,
            String category,
            String sourceTable,
            String description
    ) {
    }

    public record TimeBucketPoint(
            Instant bucket,
            double value,
            long sampleCount
    ) {
    }

    public record AlertMetricEvaluationData(
            String signal,
            Double currentValue,
            long currentSamples,
            List<TimeBucketPoint> historicalBuckets
    ) {
    }

    public record RcaNodeSignalSummary(
            String nodeId,
            String nodeType,
            String environment,
            Instant onsetTime,
            double baselineP95Ms,
            double peakP95Ms,
            double baselineErrorRatePct,
            double peakErrorRatePct,
            double peakPendingConnections,
            long totalRequests,
            long totalErrors,
            List<String> sampleTraceIds,
            List<String> sampleErrorFingerprints
    ) {
    }
}
