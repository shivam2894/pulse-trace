package com.apm.platform.controlplane.service;

import com.apm.platform.controlplane.api.dto.SloAndReleaseDtos.*;
import com.apm.platform.controlplane.domain.DeploymentMarkerEntity;
import com.apm.platform.controlplane.repository.ApplicationRepository;
import com.apm.platform.controlplane.repository.DeploymentMarkerRepository;
import com.apm.platform.shared.exception.ResourceNotFoundException;
import com.apm.platform.storage.clickhouse.ClickHouseSloAndReleaseService;
import com.apm.platform.storage.clickhouse.SloAndReleaseStorageDtos.WindowMetricsSummary;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.*;

@Service
public class DeploymentMarkerService {

    private static final Set<String> ALLOWED_STATUSES = Set.of("STARTED", "COMPLETED", "FAILED", "ROLLED_BACK");
    private static final Set<String> FORBIDDEN_METADATA_KEYS = Set.of(
            "password", "secret", "token", "api_key", "apikey", "authorization", "private_key", "credential");

    private final DeploymentMarkerRepository repo;
    private final ApplicationRepository appRepo;
    private final ClickHouseSloAndReleaseService chService;
    private final AuditService auditService;

    public DeploymentMarkerService(
            DeploymentMarkerRepository repo,
            ApplicationRepository appRepo,
            ClickHouseSloAndReleaseService chService,
            AuditService auditService
    ) {
        this.repo = repo;
        this.appRepo = appRepo;
        this.chService = chService;
        this.auditService = auditService;
    }

    @Transactional
    public DeploymentMarkerResponse recordDeployment(UUID tenantId, String actor, DeploymentMarkerRequest req) {
        String status = req.status().trim().toUpperCase(Locale.ROOT);
        if (!ALLOWED_STATUSES.contains(status)) {
            throw new IllegalArgumentException("Unsupported deployment status: " + req.status());
        }
        if (req.applicationId() != null) {
            appRepo.findByIdAndTenantId(req.applicationId(), tenantId)
                    .orElseThrow(() -> new ResourceNotFoundException("APPLICATION_NOT_FOUND",
                            "Application not found in tenant"));
        }

        String env = (req.environment() != null && !req.environment().isBlank()) ? req.environment().trim() : "default";
        String deploymentId = (req.deploymentId() != null && !req.deploymentId().isBlank())
                ? req.deploymentId().trim()
                : req.serviceName().trim() + "-" + req.version().trim() + "-" + status;
        String idempotencyKey = (req.idempotencyKey() != null && !req.idempotencyKey().isBlank())
                ? req.idempotencyKey().trim()
                : deploymentId + ":" + status;

        Optional<DeploymentMarkerEntity> existing = repo.findByTenantIdAndIdempotencyKey(tenantId, idempotencyKey);
        if (existing.isPresent()) {
            return toResponse(existing.get(), true);
        }

        Map<String, Object> safeMetadata = sanitizeMetadata(req.metadata());

        DeploymentMarkerEntity entity = new DeploymentMarkerEntity();
        entity.setTenantId(tenantId);
        entity.setApplicationId(req.applicationId());
        entity.setServiceName(req.serviceName().trim());
        entity.setEnvironment(env);
        entity.setVersion(req.version().trim());
        entity.setDeploymentId(deploymentId);
        entity.setIdempotencyKey(idempotencyKey);
        entity.setStatus(status);
        entity.setSource(req.source() != null && !req.source().isBlank() ? req.source().trim() : "ci-cd");
        entity.setCommitSha(req.commitSha());
        entity.setReleaseNotes(req.releaseNotes());
        entity.setMetadata(safeMetadata);
        entity.setDeployedAt(req.deployedAt() != null ? req.deployedAt() : Instant.now());
        entity.setCreatedBy(actor);
        entity = repo.save(entity);

        auditService.record(tenantId, "DEPLOYMENT_RECORDED", "DEPLOYMENT", entity.getId(), actor,
                Map.of("service", entity.getServiceName(), "environment", entity.getEnvironment(),
                        "version", entity.getVersion(), "status", entity.getStatus()));
        return toResponse(entity, false);
    }

    public List<DeploymentMarkerResponse> listDeployments(UUID tenantId, String serviceName, String environment, int limit) {
        int clamped = Math.max(1, Math.min(limit, 200));
        PageRequest page = PageRequest.of(0, clamped);
        List<DeploymentMarkerEntity> entities;
        if (serviceName != null && !serviceName.isBlank()) {
            String env = (environment != null && !environment.isBlank()) ? environment.trim() : "default";
            entities = repo.findByTenantIdAndServiceNameAndEnvironmentOrderByDeployedAtDesc(
                    tenantId, serviceName.trim(), env, page);
        } else {
            entities = repo.findByTenantIdOrderByDeployedAtDesc(tenantId, page);
        }
        return entities.stream().map(e -> toResponse(e, false)).toList();
    }

    public DeploymentMarkerResponse getDeployment(UUID tenantId, UUID id) {
        DeploymentMarkerEntity e = repo.findByIdAndTenantId(id, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("DEPLOYMENT_NOT_FOUND", "Deployment marker not found"));
        return toResponse(e, false);
    }

    public DeploymentRegressionResponse analyzeRegression(UUID tenantId, UUID id, int windowMinutes) {
        DeploymentMarkerEntity d = repo.findByIdAndTenantId(id, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("DEPLOYMENT_NOT_FOUND", "Deployment marker not found"));

        int win = Math.max(5, Math.min(windowMinutes, 240));
        Instant deployedAt = d.getDeployedAt();
        Instant beforeStart = deployedAt.minus(Duration.ofMinutes(win));
        Instant now = Instant.now();
        Instant afterEnd = deployedAt.plus(Duration.ofMinutes(win));
        if (afterEnd.isAfter(now)) {
            afterEnd = now;
        }
        if (!afterEnd.isAfter(deployedAt)) {
            afterEnd = deployedAt.plusSeconds(1);
        }

        WindowMetricsSummary before = chService.queryReleaseWindowMetrics(
                tenantId, d.getServiceName(), d.getEnvironment(), beforeStart, deployedAt);
        WindowMetricsSummary after = chService.queryReleaseWindowMetrics(
                tenantId, d.getServiceName(), d.getEnvironment(), deployedAt, afterEnd);

        List<DeploymentMarkerEntity> nearby = repo.findByTenantIdAndServiceNameAndDeployedAtBetweenOrderByDeployedAtDesc(
                tenantId, d.getServiceName(), beforeStart, afterEnd);
        boolean overlapping = nearby.stream().anyMatch(other -> !other.getId().equals(d.getId()));

        Double errDelta = round2(after.errorRatePct() - before.errorRatePct());
        Double p95Delta = (before.p95Ms() != null && after.p95Ms() != null)
                ? round2(after.p95Ms() - before.p95Ms()) : null;
        Double p99Delta = (before.p99Ms() != null && after.p99Ms() != null)
                ? round2(after.p99Ms() - before.p99Ms()) : null;
        Double rpmDelta = before.requestRateRpm() > 0
                ? round2(((after.requestRateRpm() - before.requestRateRpm()) / before.requestRateRpm()) * 100.0)
                : null;

        String classification;
        String summary;
        if (before.requestCount() < 5 || after.requestCount() < 5) {
            classification = "INSUFFICIENT_DATA";
            summary = "Insufficient request samples before (" + before.requestCount() + ") or after ("
                    + after.requestCount() + ") deployment " + d.getVersion() + ".";
        } else if (errDelta >= 2.0 || (p95Delta != null && p95Delta >= 50.0) || (p99Delta != null && p99Delta >= 100.0)) {
            classification = overlapping ? "POSSIBLE_DEPLOYMENT_CORRELATION" : "REGRESSION_OBSERVED";
            summary = "Post-deployment metrics degraded for " + d.getServiceName() + " v" + d.getVersion()
                    + " (errorRateDelta=" + errDelta + "%, p95Delta=" + p95Delta + "ms)"
                    + (overlapping ? " with overlapping deployments present." : ".");
        } else if (errDelta <= -1.0 || (p95Delta != null && p95Delta <= -30.0)) {
            classification = "IMPROVEMENT_OBSERVED";
            summary = "Post-deployment metrics improved for " + d.getServiceName() + " v" + d.getVersion() + ".";
        } else {
            classification = "NO_SIGNIFICANT_CHANGE";
            summary = "No significant latency or error-rate change observed after " + d.getVersion() + ".";
        }

        return new DeploymentRegressionResponse(
                toResponse(d, false),
                win,
                classification,
                summary,
                toWindowDto(before),
                toWindowDto(after),
                errDelta,
                p95Delta,
                p99Delta,
                rpmDelta,
                overlapping);
    }

    private Map<String, Object> sanitizeMetadata(Map<String, Object> raw) {
        if (raw == null || raw.isEmpty()) return Map.of();
        Map<String, Object> clean = new LinkedHashMap<>();
        int count = 0;
        for (Map.Entry<String, Object> entry : raw.entrySet()) {
            if (count++ >= 20) break;
            String k = entry.getKey();
            if (k == null || k.isBlank()) continue;
            String lower = k.trim().toLowerCase(Locale.ROOT);
            boolean sensitive = FORBIDDEN_METADATA_KEYS.stream().anyMatch(lower::contains);
            clean.put(k.trim(), sensitive ? "[REDACTED]" : entry.getValue());
        }
        return clean;
    }

    private WindowMetricsDto toWindowDto(WindowMetricsSummary w) {
        return new WindowMetricsDto(
                w.from(), w.to(), w.requestCount(), w.errorCount(),
                w.requestRateRpm(), w.errorRatePct(), w.p50Ms(), w.p95Ms(), w.p99Ms(), w.versions());
    }

    private DeploymentMarkerResponse toResponse(DeploymentMarkerEntity e, boolean deduplicated) {
        return new DeploymentMarkerResponse(
                e.getId(), e.getApplicationId(), e.getServiceName(), e.getEnvironment(),
                e.getVersion(), e.getDeploymentId(), e.getIdempotencyKey(), e.getStatus(),
                e.getSource(), e.getCommitSha(), e.getReleaseNotes(), e.getMetadata(),
                e.getDeployedAt(), e.getCreatedBy(), e.getCreatedAt(), deduplicated);
    }

    private static double round2(double v) { return Math.round(v * 100.0) / 100.0; }
}
