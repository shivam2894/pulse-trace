package com.apm.platform.controlplane.service;

import com.apm.platform.controlplane.api.dto.SloAndReleaseDtos.*;
import com.apm.platform.controlplane.domain.AlertHistoryEntity;
import com.apm.platform.controlplane.domain.AlertInstanceEntity;
import com.apm.platform.controlplane.domain.AlertRuleEntity;
import com.apm.platform.controlplane.domain.SloEntity;
import com.apm.platform.controlplane.repository.AlertHistoryRepository;
import com.apm.platform.controlplane.repository.AlertInstanceRepository;
import com.apm.platform.controlplane.repository.AlertRuleRepository;
import com.apm.platform.controlplane.repository.ApplicationRepository;
import com.apm.platform.controlplane.repository.SloRepository;
import com.apm.platform.controlplane.security.TenantContext;
import com.apm.platform.shared.exception.ResourceNotFoundException;
import com.apm.platform.storage.clickhouse.ClickHouseSloAndReleaseService;
import com.apm.platform.storage.clickhouse.SloAndReleaseStorageDtos.SliWindowStats;
import com.apm.platform.storage.clickhouse.SloAndReleaseStorageDtos.SloHistoryBucket;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.*;

@Service
public class SloService {

    private static final Logger log = LoggerFactory.getLogger(SloService.class);

    private static final Set<String> ALLOWED_SLI_TYPES = Set.of(
            "AVAILABILITY", "REQUEST_SUCCESS_RATIO", "ERROR_RATIO",
            "LATENCY_COMPLIANCE", "THROUGHPUT_COMPLIANCE", "CUSTOM_METRIC");
    private static final Set<Integer> ALLOWED_WINDOWS = Set.of(7, 28, 30);
    private static final Set<String> ALLOWED_POLICIES = Set.of("MULTI_WINDOW_SRE", "FAST_BURN_ONLY", "DISABLED");
    private static final Set<String> ALLOWED_SEVERITIES = Set.of("INFO", "WARNING", "CRITICAL");

    private final SloRepository sloRepo;
    private final ApplicationRepository appRepo;
    private final AlertRuleRepository alertRuleRepo;
    private final AlertInstanceRepository alertInstanceRepo;
    private final AlertHistoryRepository alertHistoryRepo;
    private final NotificationDispatchService notificationService;
    private final ClickHouseSloAndReleaseService chSloService;
    private final AuditService auditService;

    public SloService(
            SloRepository sloRepo,
            ApplicationRepository appRepo,
            AlertRuleRepository alertRuleRepo,
            AlertInstanceRepository alertInstanceRepo,
            AlertHistoryRepository alertHistoryRepo,
            NotificationDispatchService notificationService,
            ClickHouseSloAndReleaseService chSloService,
            AuditService auditService
    ) {
        this.sloRepo = sloRepo;
        this.appRepo = appRepo;
        this.alertRuleRepo = alertRuleRepo;
        this.alertInstanceRepo = alertInstanceRepo;
        this.alertHistoryRepo = alertHistoryRepo;
        this.notificationService = notificationService;
        this.chSloService = chSloService;
        this.auditService = auditService;
    }

    public List<SloResponse> listSlos(UUID tenantId) {
        return sloRepo.findByTenantIdOrderByCreatedAtDesc(tenantId).stream()
                .map(this::toResponse)
                .toList();
    }

    public SloResponse getSlo(UUID tenantId, UUID id) {
        SloEntity entity = sloRepo.findByIdAndTenantId(id, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("SLO_NOT_FOUND", "SLO not found"));
        return toResponse(entity);
    }

    @Transactional
    public SloResponse createSlo(UUID tenantId, String actor, SloCreateRequest req) {
        validateRequest(tenantId, req);
        if (sloRepo.existsByTenantIdAndName(tenantId, req.name().trim())) {
            throw new IllegalArgumentException("SLO already exists with name: " + req.name());
        }
        SloEntity entity = new SloEntity();
        entity.setTenantId(tenantId);
        entity.setCreatedBy(actor);
        applyFields(entity, req);
        AlertRuleEntity linkedRule = syncLinkedAlertRule(entity, null, actor);
        entity.setLinkedAlertRuleId(linkedRule != null ? linkedRule.getId() : null);
        entity = sloRepo.save(entity);
        auditService.record(tenantId, "SLO_CREATED", "SLO", entity.getId(), actor,
                Map.of("name", entity.getName(), "service", entity.getServiceName(), "target", entity.getTargetPercentage()));
        return toResponse(entity);
    }

    @Transactional
    public SloResponse updateSlo(UUID tenantId, UUID id, String actor, SloCreateRequest req) {
        validateRequest(tenantId, req);
        SloEntity entity = sloRepo.findByIdAndTenantId(id, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("SLO_NOT_FOUND", "SLO not found"));
        applyFields(entity, req);
        entity.setUpdatedAt(Instant.now());
        AlertRuleEntity linkedRule = syncLinkedAlertRule(entity, entity.getLinkedAlertRuleId(), actor);
        entity.setLinkedAlertRuleId(linkedRule != null ? linkedRule.getId() : null);
        entity = sloRepo.save(entity);
        auditService.record(tenantId, "SLO_UPDATED", "SLO", entity.getId(), actor,
                Map.of("name", entity.getName(), "target", entity.getTargetPercentage(), "enabled", entity.isEnabled()));
        return toResponse(entity);
    }

    @Transactional
    public void deleteSlo(UUID tenantId, UUID id, String actor) {
        SloEntity entity = sloRepo.findByIdAndTenantId(id, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("SLO_NOT_FOUND", "SLO not found"));
        UUID linkedRuleId = entity.getLinkedAlertRuleId();
        sloRepo.delete(entity);
        if (linkedRuleId != null) {
            alertRuleRepo.findByIdAndTenantId(linkedRuleId, tenantId).ifPresent(alertRuleRepo::delete);
        }
        auditService.record(tenantId, "SLO_DELETED", "SLO", id, actor, Map.of("name", entity.getName()));
    }

    public SloStatusResponse evaluateStatus(UUID tenantId, UUID id) {
        SloEntity slo = sloRepo.findByIdAndTenantId(id, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("SLO_NOT_FOUND", "SLO not found"));
        return computeSloStatus(slo, Instant.now(), false);
    }

    public SloHistoryResponse getHistory(UUID tenantId, UUID id) {
        SloEntity slo = sloRepo.findByIdAndTenantId(id, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("SLO_NOT_FOUND", "SLO not found"));
        Instant to = Instant.now();
        Instant from = to.minus(Duration.ofDays(slo.getEvaluationWindowDays()));
        List<SloHistoryBucket> buckets = chSloService.querySliHistory(
                tenantId, slo.getServiceName(), slo.getEnvironment(), slo.getTargetPercentage(), from, to);
        List<SloHistoryPointDto> points = buckets.stream()
                .map(b -> new SloHistoryPointDto(b.timestamp(), b.totalSamples(), b.badSamples(), b.sliPercent(), b.burnRate()))
                .toList();
        return new SloHistoryResponse(slo.getId(), slo.getEvaluationWindowDays(), points);
    }

    @Scheduled(fixedDelayString = "${apm.slos.evaluation-interval-ms:60000}")
    @SchedulerLock(name = "pulsetrace_slo_eval", lockAtMostFor = "PT45S", lockAtLeastFor = "PT5S")
    public void scheduledEvaluateAll() {
        List<SloEntity> enabled = sloRepo.findByEnabledTrue();
        Instant now = Instant.now();
        for (SloEntity slo : enabled) {
            try {
                TenantContext.runWithTenant(slo.getTenantId(), () -> computeSloStatus(slo, now, true));
            } catch (Exception e) {
                log.debug("Scheduled SLO evaluation skipped for slo={}: {}", slo.getId(), e.getMessage());
            }
        }
    }

    @Transactional
    public SloStatusResponse evaluateAndSyncAlert(UUID tenantId, UUID sloId) {
        SloEntity slo = sloRepo.findByIdAndTenantId(sloId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("SLO_NOT_FOUND", "SLO not found"));
        return computeSloStatus(slo, Instant.now(), true);
    }

    private SloStatusResponse computeSloStatus(SloEntity slo, Instant now, boolean syncAlertState) {
        if (!slo.isEnabled()) {
            double totalBudget = round4(100.0 - slo.getTargetPercentage());
            return new SloStatusResponse(
                    toResponse(slo), "DISABLED", "NONE",
                    new ErrorBudgetDto(totalBudget, null, null, null, 0, 0, 0, null, false),
                    null, List.of(), now, "SLO is disabled");
        }

        Instant windowStart = now.minus(Duration.ofDays(slo.getEvaluationWindowDays()));
        SliWindowStats fullStats = queryStats(slo, windowStart, now);

        double totalBudgetPct = round4(100.0 - slo.getTargetPercentage());
        double errorBudgetRatio = Math.max(1e-9, totalBudgetPct / 100.0);
        boolean sufficient = fullStats.totalSamples() >= slo.getMinSampleRequests();

        ErrorBudgetDto budget;
        if (!sufficient || fullStats.totalSamples() == 0) {
            budget = new ErrorBudgetDto(
                    totalBudgetPct, null, null, null,
                    fullStats.totalSamples(), fullStats.badSamples(), fullStats.goodSamples(),
                    fullStats.sliPercent(), false);
        } else {
            double badRatio = (double) fullStats.badSamples() / fullStats.totalSamples();
            double consumedPct = round4(badRatio * 100.0);
            double remainingPct = round4(totalBudgetPct - consumedPct);
            double consumptionRatioPct = round2((badRatio / errorBudgetRatio) * 100.0);
            budget = new ErrorBudgetDto(
                    totalBudgetPct, consumedPct, remainingPct, consumptionRatioPct,
                    fullStats.totalSamples(), fullStats.badSamples(), fullStats.goodSamples(),
                    fullStats.sliPercent(), true);
        }

        List<BurnRateWindowPairDto> pairs = evaluateBurnRatePairs(slo, errorBudgetRatio, now);
        BurnRateWindowPairDto primary = pairs.isEmpty() ? null : pairs.get(0);
        Double currentBurnRate = primary != null ? primary.longBurnRate() : null;
        boolean anyBreaching = !"DISABLED".equals(slo.getBurnRatePolicy())
                && pairs.stream().anyMatch(BurnRateWindowPairDto::breaching);

        String alertState = syncAlertState
                ? syncBurnAlertLifecycle(slo, anyBreaching, currentBurnRate, pairs, now)
                : currentAlertState(slo);

        String healthState;
        String explanation;
        if (!sufficient) {
            healthState = "INSUFFICIENT_DATA";
            explanation = "Observed " + fullStats.totalSamples() + " samples; minimum required is " + slo.getMinSampleRequests();
        } else if (budget.remainingBudgetPercent() != null && budget.remainingBudgetPercent() <= 0.0) {
            healthState = "BUDGET_EXHAUSTED";
            explanation = "Error budget exhausted (" + budget.budgetConsumptionRatioPercent() + "% consumed)";
        } else if (anyBreaching || (budget.budgetConsumptionRatioPercent() != null && budget.budgetConsumptionRatioPercent() >= 75.0)) {
            healthState = "BUDGET_AT_RISK";
            explanation = anyBreaching
                    ? "Multi-window burn-rate threshold breached (burnRate=" + currentBurnRate + "x)"
                    : "Error budget consumption >= 75%";
        } else {
            healthState = "HEALTHY";
            explanation = "SLI " + budget.currentSliPercent() + "% meets target " + slo.getTargetPercentage() + "%";
        }

        return new SloStatusResponse(
                toResponse(slo), healthState, alertState, budget, currentBurnRate, pairs, now, explanation);
    }

    private List<BurnRateWindowPairDto> evaluateBurnRatePairs(SloEntity slo, double errorBudgetRatio, Instant now) {
        List<int[]> windows = "FAST_BURN_ONLY".equals(slo.getBurnRatePolicy())
                ? List.of(new int[]{5, 60})
                : List.of(
                        new int[]{5, 60},
                        new int[]{30, 360},
                        new int[]{120, 1440},
                        new int[]{360, 4320});

        List<BurnRateWindowPairDto> result = new ArrayList<>(windows.size());
        for (int[] pair : windows) {
            int shortMin = pair[0];
            int longMin = pair[1];
            double thr = switch (longMin) {
                case 60 -> slo.getFastBurnThreshold();
                case 360 -> slo.getSlowBurnThreshold();
                case 1440 -> Math.max(1.0, slo.getSlowBurnThreshold() / 2.0);
                default -> 1.0;
            };
            SliWindowStats shortStats = queryStats(slo, now.minus(Duration.ofMinutes(shortMin)), now);
            SliWindowStats longStats = queryStats(slo, now.minus(Duration.ofMinutes(longMin)), now);

            Double shortBurn = shortStats.totalSamples() > 0
                    ? round2(((double) shortStats.badSamples() / shortStats.totalSamples()) / errorBudgetRatio)
                    : null;
            Double longBurn = longStats.totalSamples() > 0
                    ? round2(((double) longStats.badSamples() / longStats.totalSamples()) / errorBudgetRatio)
                    : null;

            boolean enoughSamples = shortStats.totalSamples() >= Math.max(5, slo.getMinSampleRequests() / 2)
                    && longStats.totalSamples() >= slo.getMinSampleRequests();
            boolean breaching = enoughSamples
                    && shortBurn != null && longBurn != null
                    && shortBurn >= thr && longBurn >= thr;

            String label = (shortMin >= 60 ? (shortMin / 60) + "h" : shortMin + "m")
                    + " / " + (longMin >= 60 ? (longMin / 60) + "h" : longMin + "m");
            result.add(new BurnRateWindowPairDto(
                    label, shortMin, longMin, shortBurn, longBurn, thr, breaching,
                    shortStats.totalSamples(), longStats.totalSamples()));
        }
        return result;
    }

    private SliWindowStats queryStats(SloEntity slo, Instant from, Instant to) {
        return chSloService.querySliWindow(
                slo.getTenantId(),
                slo.getServiceName(),
                slo.getEnvironment(),
                slo.getSliType(),
                slo.getLatencyThresholdMs(),
                slo.getThroughputMinRpm(),
                slo.getCustomMetricName(),
                slo.getCustomMetricOperator(),
                slo.getCustomMetricThreshold(),
                slo.getFilterHttpRoute(),
                from,
                to);
    }

    private String currentAlertState(SloEntity slo) {
        if (slo.getLinkedAlertRuleId() == null) return "NONE";
        String fp = slo.getServiceName() + ":" + slo.getEnvironment() + ":slo";
        return alertInstanceRepo.findByTenantIdAndRuleIdAndFingerprint(slo.getTenantId(), slo.getLinkedAlertRuleId(), fp)
                .map(AlertInstanceEntity::getState)
                .orElse("NONE");
    }

    private String syncBurnAlertLifecycle(
            SloEntity slo,
            boolean breaching,
            Double burnRate,
            List<BurnRateWindowPairDto> pairs,
            Instant now
    ) {
        if (slo.getLinkedAlertRuleId() == null || "DISABLED".equals(slo.getBurnRatePolicy())) {
            return "NONE";
        }
        AlertRuleEntity rule = alertRuleRepo.findByIdAndTenantId(slo.getLinkedAlertRuleId(), slo.getTenantId()).orElse(null);
        if (rule == null) return "NONE";

        String fp = slo.getServiceName() + ":" + slo.getEnvironment() + ":slo";
        Optional<AlertInstanceEntity> existingOpt = alertInstanceRepo.findByTenantIdAndRuleIdAndFingerprint(
                slo.getTenantId(), rule.getId(), fp);

        if (!breaching) {
            if (existingOpt.isPresent()) {
                AlertInstanceEntity inst = existingOpt.get();
                String prev = inst.getState();
                inst.setObservedValue(burnRate);
                inst.setLastEvaluatedAt(now);
                inst.setConsecutiveBreaches(0);
                if ("FIRING".equals(prev) || "ACKNOWLEDGED".equals(prev) || "PENDING".equals(prev)) {
                    inst.setState("RESOLVED");
                    inst.setResolvedAt(now);
                    inst.setSummary("SLO burn rate recovered below multi-window thresholds");
                    inst.setUpdatedAt(now);
                    alertInstanceRepo.save(inst);
                    recordHistory(slo.getTenantId(), rule.getId(), inst.getId(), "RESOLVED", prev, "RESOLVED",
                            "slo-evaluator", inst.getSummary(), burnRate, slo.getFastBurnThreshold());
                } else {
                    inst.setUpdatedAt(now);
                    alertInstanceRepo.save(inst);
                }
                return inst.getState();
            }
            return "OK";
        }

        if (existingOpt.isPresent() && "SILENCED".equals(existingOpt.get().getState())
                && existingOpt.get().getSilencedUntil() != null
                && existingOpt.get().getSilencedUntil().isAfter(now)) {
            return "SILENCED";
        }

        AlertInstanceEntity inst = existingOpt.orElseGet(() -> {
            AlertInstanceEntity a = new AlertInstanceEntity();
            a.setTenantId(slo.getTenantId());
            a.setRuleId(rule.getId());
            a.setFingerprint(fp);
            a.setServiceName(slo.getServiceName());
            a.setEnvironment(slo.getEnvironment());
            a.setState("PENDING");
            a.setSeverity(slo.getSeverity());
            return a;
        });

        String prevState = inst.getState();
        boolean reopened = "RESOLVED".equals(prevState);
        inst.setState("FIRING");
        inst.setSeverity(slo.getSeverity());
        inst.setObservedValue(burnRate);
        inst.setExpectedBaseline(slo.getFastBurnThreshold());
        inst.setDeviation(burnRate != null ? round2(burnRate - slo.getFastBurnThreshold()) : null);
        inst.setDetectionMethod("SLO_MULTI_WINDOW_BURN");
        inst.setConfidence("HIGH");
        inst.setConsecutiveBreaches(inst.getConsecutiveBreaches() + 1);
        if (inst.getFiredAt() == null || reopened) inst.setFiredAt(now);
        if (reopened) inst.setReopenCount(inst.getReopenCount() + 1);
        inst.setResolvedAt(null);
        inst.setLastEvaluatedAt(now);
        inst.setUpdatedAt(now);
        String breachingLabels = pairs.stream().filter(BurnRateWindowPairDto::breaching)
                .map(BurnRateWindowPairDto::label).reduce((a, b) -> a + ", " + b).orElse("5m/1h");
        inst.setSummary("SLO '" + slo.getName() + "' burning budget (" + breachingLabels + ", burnRate=" + burnRate + "x)");
        inst = alertInstanceRepo.save(inst);

        if (!"FIRING".equals(prevState)) {
            recordHistory(slo.getTenantId(), rule.getId(), inst.getId(),
                    reopened ? "REOPENED" : "FIRED", prevState, "FIRING",
                    "slo-evaluator", inst.getSummary(), burnRate, slo.getFastBurnThreshold());
        }
        if (inst.getLastNotifiedAt() == null || Duration.between(inst.getLastNotifiedAt(), now).getSeconds() >= 300) {
            notificationService.dispatchAlert(rule.getTenantId(), rule, inst, "FIRING");
            inst.setLastNotifiedAt(now);
            alertInstanceRepo.save(inst);
        }
        return inst.getState();
    }

    private AlertRuleEntity syncLinkedAlertRule(SloEntity slo, UUID existingRuleId, String actor) {
        if ("DISABLED".equals(slo.getBurnRatePolicy())) {
            if (existingRuleId != null) {
                alertRuleRepo.findByIdAndTenantId(existingRuleId, slo.getTenantId()).ifPresent(r -> {
                    r.setEnabled(false);
                    alertRuleRepo.save(r);
                });
            }
            return null;
        }
        AlertRuleEntity rule = existingRuleId != null
                ? alertRuleRepo.findByIdAndTenantId(existingRuleId, slo.getTenantId()).orElse(new AlertRuleEntity())
                : new AlertRuleEntity();
        if (rule.getId() == null) {
            rule.setTenantId(slo.getTenantId());
            rule.setCreatedBy(actor);
        }
        rule.setName("SLO Burn: " + slo.getName());
        rule.setDescription("Auto-managed multi-window burn-rate rule for SLO " + slo.getName());
        rule.setRuleType("THRESHOLD");
        rule.setMetric("error_rate_pct");
        rule.setServiceName(slo.getServiceName());
        rule.setEnvironment(slo.getEnvironment());
        rule.setAggregationWindowSeconds(300);
        rule.setEvaluationIntervalSeconds(60);
        rule.setOperator("GTE");
        rule.setThreshold(slo.getFastBurnThreshold());
        rule.setConsecutiveBreaches(1);
        rule.setSeverity(slo.getSeverity());
        rule.setEnabled(slo.isEnabled());
        rule.setCooldownSeconds(300);
        rule.setNotificationChannelIds(slo.getNotificationChannelIds().stream().map(UUID::toString).toList());
        rule.setUpdatedAt(Instant.now());
        return alertRuleRepo.save(rule);
    }

    private void recordHistory(UUID tenantId, UUID ruleId, UUID instanceId, String eventType,
                               String fromState, String toState, String actor, String msg,
                               Double observed, Double expected) {
        AlertHistoryEntity h = new AlertHistoryEntity();
        h.setTenantId(tenantId);
        h.setRuleId(ruleId);
        h.setInstanceId(instanceId);
        h.setEventType(eventType);
        h.setFromState(fromState);
        h.setToState(toState);
        h.setActor(actor);
        h.setMessage(msg);
        h.setObservedValue(observed);
        h.setExpectedBaseline(expected);
        alertHistoryRepo.save(h);
    }

    private void validateRequest(UUID tenantId, SloCreateRequest req) {
        if (!ALLOWED_SLI_TYPES.contains(req.sliType().trim().toUpperCase(Locale.ROOT))) {
            throw new IllegalArgumentException("Unsupported sliType: " + req.sliType());
        }
        int window = req.evaluationWindowDays() != null ? req.evaluationWindowDays() : 30;
        if (!ALLOWED_WINDOWS.contains(window)) {
            throw new IllegalArgumentException("evaluationWindowDays must be 7, 28, or 30");
        }
        if (req.applicationId() != null) {
            appRepo.findByIdAndTenantId(req.applicationId(), tenantId)
                    .orElseThrow(() -> new ResourceNotFoundException("APPLICATION_NOT_FOUND",
                            "Application not found in tenant"));
        }
        if ("LATENCY_COMPLIANCE".equalsIgnoreCase(req.sliType())
                && (req.latencyThresholdMs() == null || req.latencyThresholdMs() <= 0)) {
            throw new IllegalArgumentException("latencyThresholdMs > 0 is required for LATENCY_COMPLIANCE");
        }
        if ("CUSTOM_METRIC".equalsIgnoreCase(req.sliType())
                && (req.customMetricName() == null || req.customMetricName().isBlank())) {
            throw new IllegalArgumentException("customMetricName is required for CUSTOM_METRIC");
        }
        if (req.burnRatePolicy() != null && !ALLOWED_POLICIES.contains(req.burnRatePolicy().trim().toUpperCase(Locale.ROOT))) {
            throw new IllegalArgumentException("Unsupported burnRatePolicy: " + req.burnRatePolicy());
        }
        if (req.severity() != null && !ALLOWED_SEVERITIES.contains(req.severity().trim().toUpperCase(Locale.ROOT))) {
            throw new IllegalArgumentException("Unsupported severity: " + req.severity());
        }
    }

    private void applyFields(SloEntity e, SloCreateRequest req) {
        e.setApplicationId(req.applicationId());
        e.setName(req.name().trim());
        e.setDescription(req.description());
        e.setServiceName(req.serviceName().trim());
        e.setEnvironment(req.environment() != null && !req.environment().isBlank() ? req.environment().trim() : "default");
        e.setSliType(req.sliType().trim().toUpperCase(Locale.ROOT));
        e.setEvaluationWindowDays(req.evaluationWindowDays() != null ? req.evaluationWindowDays() : 30);
        e.setTargetPercentage(req.targetPercentage());
        e.setLatencyThresholdMs(req.latencyThresholdMs());
        e.setThroughputMinRpm(req.throughputMinRpm());
        e.setCustomMetricName(req.customMetricName());
        e.setCustomMetricOperator(req.customMetricOperator());
        e.setCustomMetricThreshold(req.customMetricThreshold());
        e.setFilterHttpRoute(req.filterHttpRoute());
        e.setBurnRatePolicy(req.burnRatePolicy() != null ? req.burnRatePolicy().trim().toUpperCase(Locale.ROOT) : "MULTI_WINDOW_SRE");
        e.setFastBurnThreshold(req.fastBurnThreshold() != null && req.fastBurnThreshold() > 0 ? req.fastBurnThreshold() : 14.4);
        e.setSlowBurnThreshold(req.slowBurnThreshold() != null && req.slowBurnThreshold() > 0 ? req.slowBurnThreshold() : 6.0);
        e.setMinSampleRequests(req.minSampleRequests() != null ? req.minSampleRequests() : 20);
        e.setSeverity(req.severity() != null ? req.severity().trim().toUpperCase(Locale.ROOT) : "CRITICAL");
        e.setNotificationChannelIds(req.notificationChannelIds() != null ? req.notificationChannelIds() : List.of());
        e.setEnabled(req.enabled() == null || req.enabled());
    }

    private SloResponse toResponse(SloEntity e) {
        return new SloResponse(
                e.getId(), e.getApplicationId(), e.getName(), e.getDescription(),
                e.getServiceName(), e.getEnvironment(), e.getSliType(), e.getEvaluationWindowDays(),
                e.getTargetPercentage(), e.getLatencyThresholdMs(), e.getThroughputMinRpm(),
                e.getCustomMetricName(), e.getCustomMetricOperator(), e.getCustomMetricThreshold(),
                e.getFilterHttpRoute(), e.getBurnRatePolicy(), e.getFastBurnThreshold(), e.getSlowBurnThreshold(),
                e.getMinSampleRequests(), e.getSeverity(), e.getNotificationChannelIds(),
                e.getLinkedAlertRuleId(), e.isEnabled(), e.getCreatedBy(), e.getCreatedAt(), e.getUpdatedAt());
    }

    private static double round2(double v) { return Math.round(v * 100.0) / 100.0; }
    private static double round4(double v) { return Math.round(v * 10000.0) / 10000.0; }
}
