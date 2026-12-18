package com.apm.platform.controlplane.api.dto;

import jakarta.validation.constraints.*;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public final class SloAndReleaseDtos {

    private SloAndReleaseDtos() {}

    public record SloCreateRequest(
            @NotBlank @Size(max = 160) String name,
            @Size(max = 2000) String description,
            UUID applicationId,
            @NotBlank @Size(max = 160) String serviceName,
            @Size(max = 80) String environment,
            @NotBlank String sliType,
            @Min(7) @Max(30) Integer evaluationWindowDays,
            @NotNull @DecimalMin("50.0") @DecimalMax("99.999") Double targetPercentage,
            Double latencyThresholdMs,
            Double throughputMinRpm,
            String customMetricName,
            String customMetricOperator,
            Double customMetricThreshold,
            @Size(max = 255) String filterHttpRoute,
            String burnRatePolicy,
            Double fastBurnThreshold,
            Double slowBurnThreshold,
            @Min(1) @Max(100000) Integer minSampleRequests,
            String severity,
            List<UUID> notificationChannelIds,
            Boolean enabled
    ) {}

    public record SloResponse(
            UUID id,
            UUID applicationId,
            String name,
            String description,
            String serviceName,
            String environment,
            String sliType,
            int evaluationWindowDays,
            double targetPercentage,
            Double latencyThresholdMs,
            Double throughputMinRpm,
            String customMetricName,
            String customMetricOperator,
            Double customMetricThreshold,
            String filterHttpRoute,
            String burnRatePolicy,
            double fastBurnThreshold,
            double slowBurnThreshold,
            int minSampleRequests,
            String severity,
            List<UUID> notificationChannelIds,
            UUID linkedAlertRuleId,
            boolean enabled,
            String createdBy,
            Instant createdAt,
            Instant updatedAt
    ) {}

    public record ErrorBudgetDto(
            double totalBudgetPercent,
            Double consumedBudgetPercent,
            Double remainingBudgetPercent,
            Double budgetConsumptionRatioPercent,
            long totalSamples,
            long badSamples,
            long goodSamples,
            Double currentSliPercent,
            boolean sufficientData
    ) {}

    public record BurnRateWindowPairDto(
            String label,
            int shortWindowMinutes,
            int longWindowMinutes,
            Double shortBurnRate,
            Double longBurnRate,
            double threshold,
            boolean breaching,
            long shortSamples,
            long longSamples
    ) {}

    public record SloStatusResponse(
            SloResponse slo,
            String healthState,
            String alertState,
            ErrorBudgetDto errorBudget,
            Double currentBurnRate,
            List<BurnRateWindowPairDto> burnWindows,
            Instant evaluatedAt,
            String explanation
    ) {}

    public record SloHistoryPointDto(
            Instant timestamp,
            long totalSamples,
            long badSamples,
            Double sliPercent,
            Double burnRate
    ) {}

    public record SloHistoryResponse(
            UUID sloId,
            int windowDays,
            List<SloHistoryPointDto> points
    ) {}

    public record DeploymentMarkerRequest(
            UUID applicationId,
            @NotBlank @Size(max = 160) String serviceName,
            @Size(max = 80) String environment,
            @NotBlank @Size(max = 120) String version,
            @Size(max = 160) String deploymentId,
            @Size(max = 200) String idempotencyKey,
            @NotBlank String status,
            @Size(max = 80) String source,
            @Size(max = 64) String commitSha,
            @Size(max = 4000) String releaseNotes,
            Map<String, Object> metadata,
            Instant deployedAt
    ) {}

    public record DeploymentMarkerResponse(
            UUID id,
            UUID applicationId,
            String serviceName,
            String environment,
            String version,
            String deploymentId,
            String idempotencyKey,
            String status,
            String source,
            String commitSha,
            String releaseNotes,
            Map<String, Object> metadata,
            Instant deployedAt,
            String createdBy,
            Instant createdAt,
            boolean deduplicated
    ) {}

    public record WindowMetricsDto(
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

    public record DeploymentRegressionResponse(
            DeploymentMarkerResponse deployment,
            int comparisonWindowMinutes,
            String classification,
            String summary,
            WindowMetricsDto before,
            WindowMetricsDto after,
            Double errorRateDeltaPct,
            Double p95DeltaMs,
            Double p99DeltaMs,
            Double requestRateDeltaPct,
            boolean overlappingDeploymentsDetected
    ) {}
}
