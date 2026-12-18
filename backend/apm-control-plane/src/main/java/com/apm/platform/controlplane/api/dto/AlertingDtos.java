package com.apm.platform.controlplane.api.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public final class AlertingDtos {

    private AlertingDtos() {
    }

    public record AlertRuleCreateRequest(
            @NotBlank @Size(max = 160) String name,
            String description,
            @NotBlank String ruleType,
            @NotBlank String metric,
            String serviceName,
            String environment,
            Integer aggregationWindowSeconds,
            Integer evaluationIntervalSeconds,
            @NotBlank String operator,
            Double threshold,
            Integer consecutiveBreaches,
            String baselineMethod,
            Double baselineSensitivity,
            Integer baselineWindowHours,
            Integer minDataPoints,
            @NotBlank String severity,
            Boolean enabled,
            Integer cooldownSeconds,
            List<UUID> notificationChannelIds
    ) {
    }

    public record AlertRuleResponse(
            UUID id,
            String name,
            String description,
            String ruleType,
            String metric,
            String serviceName,
            String environment,
            int aggregationWindowSeconds,
            int evaluationIntervalSeconds,
            String operator,
            Double threshold,
            int consecutiveBreaches,
            String baselineMethod,
            Double baselineSensitivity,
            Integer baselineWindowHours,
            Integer minDataPoints,
            String severity,
            boolean enabled,
            int cooldownSeconds,
            List<UUID> notificationChannelIds,
            String createdBy,
            Instant createdAt,
            Instant updatedAt
    ) {
    }

    public record AlertInstanceResponse(
            UUID id,
            UUID ruleId,
            String ruleName,
            String ruleType,
            String metric,
            String fingerprint,
            String serviceName,
            String environment,
            String state,
            String severity,
            int consecutiveBreaches,
            Double observedValue,
            Double expectedBaseline,
            Double deviation,
            String detectionMethod,
            String confidence,
            String summary,
            Instant firedAt,
            Instant acknowledgedAt,
            String acknowledgedBy,
            Instant resolvedAt,
            Instant silencedUntil,
            Instant lastEvaluatedAt,
            Instant lastNotifiedAt,
            int reopenCount
    ) {
    }

    public record AlertHistoryResponse(
            UUID id,
            UUID ruleId,
            UUID instanceId,
            String eventType,
            String fromState,
            String toState,
            String actor,
            String message,
            Double observedValue,
            Double expectedBaseline,
            Double deviation,
            Instant createdAt
    ) {
    }

    public record AlertEvaluationResultResponse(
            UUID ruleId,
            String ruleName,
            String status,
            String instanceState,
            Double observedValue,
            Double expectedBaseline,
            Double deviation,
            String detectionMethod,
            String confidence,
            int sampleCount,
            long evaluationMs,
            String message
    ) {
    }

    public record SilenceRequest(
            @NotNull Integer durationMinutes,
            String reason
    ) {
    }

    public record ActionNoteRequest(
            String note
    ) {
    }

    public record BaselinePreviewResponse(
            String signal,
            String serviceName,
            String environment,
            boolean warmingUp,
            Double observedValue,
            Double expectedBaseline,
            Double upperBound,
            Double lowerBound,
            Double deviationSigma,
            int sampleCount,
            String detectionMethod,
            String confidence,
            List<BaselineChartPoint> series
    ) {
    }

    public record BaselineChartPoint(
            Instant timestamp,
            double value
    ) {
    }

    public record NotificationChannelCreateRequest(
            @NotBlank @Size(max = 120) String name,
            @NotBlank String channelType,
            @NotNull Map<String, String> config,
            Boolean enabled,
            Integer rateLimitPerHour
    ) {
    }

    public record NotificationChannelResponse(
            UUID id,
            String name,
            String channelType,
            String targetMasked,
            boolean enabled,
            int rateLimitPerHour,
            String createdBy,
            Instant createdAt,
            Instant updatedAt
    ) {
    }

    public record NotificationDeliveryResponse(
            UUID id,
            UUID instanceId,
            UUID channelId,
            String channelType,
            String status,
            int attemptCount,
            Integer httpStatus,
            String errorMessage,
            String payloadSummary,
            Instant createdAt
    ) {
    }

    public record RcaDeploymentCorrelationDto(
            UUID deploymentId,
            String serviceName,
            String environment,
            String version,
            String status,
            Instant deployedAt,
            String classification,
            String summary
    ) {
    }

    public record RcaProfilingHotspotDto(
            String functionName,
            long selfValue,
            long totalValue,
            double pctOfTotal
    ) {
    }

    public record RcaProfilingEvidenceDto(
            String serviceName,
            String profileType,
            long totalSamples,
            long fromMs,
            long toMs,
            String correlationStrength,
            String summary,
            String limitations,
            List<RcaProfilingHotspotDto> topHotspots
    ) {
    }

    public record RcaAnalysisResponse(
            String targetService,
            String environment,
            Instant from,
            Instant to,
            String causalChainSummary,
            List<RcaCandidateDto> candidates,
            int totalNodesAnalyzed,
            int firingAlertsCorrelated,
            long analysisMs,
            List<RcaDeploymentCorrelationDto> deploymentCorrelations,
            List<RcaProfilingEvidenceDto> profilingEvidence
    ) {
        public RcaAnalysisResponse(
                String targetService,
                String environment,
                Instant from,
                Instant to,
                String causalChainSummary,
                List<RcaCandidateDto> candidates,
                int totalNodesAnalyzed,
                int firingAlertsCorrelated,
                long analysisMs
        ) {
            this(targetService, environment, from, to, causalChainSummary, candidates,
                    totalNodesAnalyzed, firingAlertsCorrelated, analysisMs, List.of(), List.of());
        }

        public RcaAnalysisResponse(
                String targetService,
                String environment,
                Instant from,
                Instant to,
                String causalChainSummary,
                List<RcaCandidateDto> candidates,
                int totalNodesAnalyzed,
                int firingAlertsCorrelated,
                long analysisMs,
                List<RcaDeploymentCorrelationDto> deploymentCorrelations
        ) {
            this(targetService, environment, from, to, causalChainSummary, candidates,
                    totalNodesAnalyzed, firingAlertsCorrelated, analysisMs, deploymentCorrelations, List.of());
        }
    }

    public record RcaCandidateDto(
            String nodeId,
            String nodeType,
            String classification,
            int evidenceScore,
            Instant onsetTime,
            double baselineP95Ms,
            double peakP95Ms,
            double baselineErrorRatePct,
            double peakErrorRatePct,
            double peakPendingConnections,
            List<String> evidenceBullets,
            List<String> traceIds,
            List<String> errorGroupFingerprints,
            List<UUID> firingAlertIds
    ) {
    }
}
