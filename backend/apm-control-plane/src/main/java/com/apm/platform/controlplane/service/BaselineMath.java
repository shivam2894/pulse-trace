package com.apm.platform.controlplane.service;

import com.apm.platform.storage.clickhouse.AlertStorageDtos.TimeBucketPoint;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

/**
 * Interpretable statistical baseline calculator (EWMA, Z_SCORE, SEASONAL_HOURLY).
 * Never fabricates confidence when sample count is below minDataPoints.
 */
public final class BaselineMath {

    private static final double EWMA_ALPHA = 0.25;
    private static final double MIN_STDDEV_FLOOR = 1e-3;

    private BaselineMath() {
    }

    public record BaselineEvaluationResult(
            boolean warmingUp,
            double expectedBaseline,
            double stddev,
            double upperBound,
            double lowerBound,
            double deviationSigma,
            int sampleCount,
            String detectionMethod,
            String confidence,
            boolean breached
    ) {
    }

    public static BaselineEvaluationResult evaluate(
            String method,
            String operator,
            double observedValue,
            double sensitivitySigma,
            int minDataPoints,
            List<TimeBucketPoint> historicalBuckets,
            Instant evalTime
    ) {
        String effectiveMethod = (method == null || method.isBlank()) ? "EWMA" : method;
        int minPts = Math.max(5, minDataPoints);
        double sensitivity = Math.max(0.5, sensitivitySigma);

        List<TimeBucketPoint> series = historicalBuckets == null ? List.of() : historicalBuckets;
        if ("SEASONAL_HOURLY".equalsIgnoreCase(effectiveMethod) && evalTime != null) {
            int targetHour = evalTime.atZone(ZoneOffset.UTC).getHour();
            List<TimeBucketPoint> seasonal = series.stream()
                    .filter(p -> {
                        int h = p.bucket().atZone(ZoneOffset.UTC).getHour();
                        int diff = Math.abs(h - targetHour);
                        return diff <= 1 || diff == 23;
                    })
                    .toList();
            if (seasonal.size() >= minPts) {
                series = seasonal;
            } else {
                effectiveMethod = "Z_SCORE";
            }
        }

        if (series.size() < minPts) {
            return new BaselineEvaluationResult(
                    true,
                    0.0,
                    0.0,
                    0.0,
                    0.0,
                    0.0,
                    series.size(),
                    effectiveMethod,
                    null,
                    false
            );
        }

        double expected;
        double stddev;
        if ("EWMA".equalsIgnoreCase(effectiveMethod)) {
            double mean = series.get(0).value();
            double variance = 0.0;
            for (int i = 1; i < series.size(); i++) {
                double x = series.get(i).value();
                double diff = x - mean;
                mean = EWMA_ALPHA * x + (1.0 - EWMA_ALPHA) * mean;
                variance = (1.0 - EWMA_ALPHA) * variance + EWMA_ALPHA * diff * diff;
            }
            expected = mean;
            stddev = Math.max(Math.sqrt(variance), Math.max(Math.abs(expected) * 0.02, MIN_STDDEV_FLOOR));
        } else {
            double sum = 0.0;
            for (TimeBucketPoint p : series) {
                sum += p.value();
            }
            expected = sum / series.size();
            double sqSum = 0.0;
            for (TimeBucketPoint p : series) {
                double d = p.value() - expected;
                sqSum += d * d;
            }
            double variance = series.size() > 1 ? sqSum / (series.size() - 1) : 0.0;
            stddev = Math.max(Math.sqrt(variance), Math.max(Math.abs(expected) * 0.02, MIN_STDDEV_FLOOR));
        }

        double upper = expected + sensitivity * stddev;
        double lower = expected - sensitivity * stddev;
        double zScore = (observedValue - expected) / stddev;

        boolean breached = switch (operator == null ? "GT" : operator) {
            case "LT", "LTE" -> observedValue < lower;
            case "NEQ" -> observedValue > upper || observedValue < lower;
            default -> observedValue > upper;
        };

        String confidence;
        if (series.size() >= 120) {
            confidence = "HIGH";
        } else if (series.size() >= 30) {
            confidence = "MEDIUM";
        } else {
            confidence = "LOW";
        }

        return new BaselineEvaluationResult(
                false,
                expected,
                stddev,
                upper,
                lower,
                zScore,
                series.size(),
                effectiveMethod,
                confidence,
                breached
        );
    }

    public static boolean evaluateThreshold(String operator, double observed, double threshold) {
        return switch (operator == null ? "GT" : operator) {
            case "GTE" -> observed >= threshold;
            case "LT" -> observed < threshold;
            case "LTE" -> observed <= threshold;
            case "EQ" -> Math.abs(observed - threshold) < 1e-6;
            case "NEQ" -> Math.abs(observed - threshold) >= 1e-6;
            default -> observed > threshold;
        };
    }
}
