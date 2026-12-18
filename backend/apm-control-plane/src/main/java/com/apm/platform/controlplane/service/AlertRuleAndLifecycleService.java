package com.apm.platform.controlplane.service;

import com.apm.platform.controlplane.api.dto.AlertingDtos.*;
import com.apm.platform.controlplane.domain.AlertHistoryEntity;
import com.apm.platform.controlplane.domain.AlertInstanceEntity;
import com.apm.platform.controlplane.domain.AlertRuleEntity;
import com.apm.platform.controlplane.repository.AlertHistoryRepository;
import com.apm.platform.controlplane.repository.AlertInstanceRepository;
import com.apm.platform.controlplane.repository.AlertRuleRepository;
import com.apm.platform.controlplane.service.BaselineMath.BaselineEvaluationResult;
import com.apm.platform.shared.exception.ResourceNotFoundException;
import com.apm.platform.storage.clickhouse.AlertStorageDtos.AlertMetricEvaluationData;
import com.apm.platform.storage.clickhouse.AlertStorageDtos.AlertSignalDefinition;
import com.apm.platform.storage.clickhouse.ClickHouseAlertQueryService;
import com.apm.platform.controlplane.security.TenantContext;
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
public class AlertRuleAndLifecycleService {

    private static final Logger log = LoggerFactory.getLogger(AlertRuleAndLifecycleService.class);

    private static final Set<String> ALLOWED_RULE_TYPES = Set.of("THRESHOLD", "BASELINE");
    private static final Set<String> ALLOWED_OPERATORS = Set.of("GT", "GTE", "LT", "LTE", "EQ", "NEQ");
    private static final Set<String> ALLOWED_SEVERITIES = Set.of("INFO", "WARNING", "CRITICAL");
    private static final Set<String> ALLOWED_BASELINE_METHODS = Set.of("EWMA", "Z_SCORE", "SEASONAL_HOURLY");

    private final AlertRuleRepository ruleRepo;
    private final AlertInstanceRepository instanceRepo;
    private final AlertHistoryRepository historyRepo;
    private final ClickHouseAlertQueryService alertQueryService;
    private final NotificationDispatchService notificationService;
    private final AuditService auditService;

    public AlertRuleAndLifecycleService(
            AlertRuleRepository ruleRepo,
            AlertInstanceRepository instanceRepo,
            AlertHistoryRepository historyRepo,
            ClickHouseAlertQueryService alertQueryService,
            NotificationDispatchService notificationService,
            AuditService auditService
    ) {
        this.ruleRepo = ruleRepo;
        this.instanceRepo = instanceRepo;
        this.historyRepo = historyRepo;
        this.alertQueryService = alertQueryService;
        this.notificationService = notificationService;
        this.auditService = auditService;
    }

    public List<AlertSignalDefinition> listSignals() {
        return alertQueryService.listSupportedSignals();
    }

    public List<AlertRuleResponse> listRules(UUID tenantId) {
        return ruleRepo.findByTenantIdOrderByCreatedAtDesc(tenantId).stream()
                .map(this::toRuleResponse)
                .toList();
    }

    @Transactional
    public AlertRuleResponse createRule(UUID tenantId, String username, AlertRuleCreateRequest req) {
        validateRuleRequest(req);
        if (ruleRepo.existsByTenantIdAndName(tenantId, req.name().trim())) {
            throw new IllegalArgumentException("Alert rule already exists: " + req.name());
        }
        AlertRuleEntity entity = new AlertRuleEntity();
        applyRuleFields(entity, tenantId, username, req);
        entity = ruleRepo.save(entity);
        auditService.record(tenantId, "ALERT_RULE_CREATED", "ALERT_RULE", entity.getId(), username,
                Map.of("name", entity.getName(), "ruleType", entity.getRuleType(), "severity", entity.getSeverity()));
        return toRuleResponse(entity);
    }

    @Transactional
    public AlertRuleResponse updateRule(UUID tenantId, UUID ruleId, AlertRuleCreateRequest req) {
        validateRuleRequest(req);
        AlertRuleEntity entity = ruleRepo.findByIdAndTenantId(ruleId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("ALERT_RULE_NOT_FOUND", "Alert rule not found"));
        applyRuleFields(entity, tenantId, entity.getCreatedBy(), req);
        entity.setUpdatedAt(Instant.now());
        entity = ruleRepo.save(entity);
        auditService.record(tenantId, "ALERT_RULE_UPDATED", "ALERT_RULE", entity.getId(), AuditService.currentActor(),
                Map.of("name", entity.getName(), "ruleType", entity.getRuleType(),
                        "severity", entity.getSeverity(), "enabled", entity.isEnabled()));
        return toRuleResponse(entity);
    }

    @Transactional
    public void deleteRule(UUID tenantId, UUID ruleId) {
        AlertRuleEntity entity = ruleRepo.findByIdAndTenantId(ruleId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("ALERT_RULE_NOT_FOUND", "Alert rule not found"));
        ruleRepo.delete(entity);
        auditService.record(tenantId, "ALERT_RULE_DELETED", "ALERT_RULE", entity.getId(), AuditService.currentActor(),
                Map.of("name", entity.getName(), "ruleType", entity.getRuleType()));
    }

    public List<AlertInstanceResponse> listInstances(UUID tenantId, String stateFilter) {
        Map<UUID, AlertRuleEntity> rulesById = new HashMap<>();
        for (AlertRuleEntity r : ruleRepo.findByTenantIdOrderByCreatedAtDesc(tenantId)) {
            rulesById.put(r.getId(), r);
        }
        List<AlertInstanceEntity> rows = (stateFilter != null && !stateFilter.isBlank())
                ? instanceRepo.findByTenantIdAndStateInOrderByUpdatedAtDesc(
                        tenantId, Arrays.stream(stateFilter.split(",")).map(String::trim).toList())
                : instanceRepo.findByTenantIdOrderByUpdatedAtDesc(tenantId);
        return rows.stream()
                .map(i -> toInstanceResponse(i, rulesById.get(i.getRuleId())))
                .toList();
    }

    public List<AlertHistoryResponse> listHistory(UUID tenantId, UUID instanceId) {
        List<AlertHistoryEntity> rows = instanceId != null
                ? historyRepo.findByTenantIdAndInstanceIdOrderByCreatedAtDesc(tenantId, instanceId)
                : historyRepo.findTop100ByTenantIdOrderByCreatedAtDesc(tenantId);
        return rows.stream()
                .map(h -> new AlertHistoryResponse(
                        h.getId(), h.getRuleId(), h.getInstanceId(), h.getEventType(),
                        h.getFromState(), h.getToState(), h.getActor(), h.getMessage(),
                        h.getObservedValue(), h.getExpectedBaseline(), h.getDeviation(), h.getCreatedAt()))
                .toList();
    }

    @Transactional
    public AlertInstanceResponse acknowledge(UUID tenantId, UUID instanceId, String actor, String note) {
        AlertInstanceEntity inst = instanceRepo.findByIdAndTenantId(instanceId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("ALERT_INSTANCE_NOT_FOUND", "Alert instance not found"));
        AlertRuleEntity rule = ruleRepo.findByIdAndTenantId(inst.getRuleId(), tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("ALERT_RULE_NOT_FOUND", "Alert rule not found"));
        String prev = inst.getState();
        if (!"FIRING".equals(prev) && !"PENDING".equals(prev)) {
            throw new IllegalArgumentException("Only FIRING or PENDING alerts can be acknowledged");
        }
        Instant now = Instant.now();
        inst.setState("ACKNOWLEDGED");
        inst.setAcknowledgedAt(now);
        inst.setAcknowledgedBy(actor);
        inst.setUpdatedAt(now);
        inst = instanceRepo.save(inst);
        recordHistory(inst, "ACKNOWLEDGED", prev, "ACKNOWLEDGED", actor,
                note != null && !note.isBlank() ? note : "Alert acknowledged");
        auditService.record(tenantId, "ALERT_ACKNOWLEDGED", "ALERT_INSTANCE", inst.getId(), actor,
                Map.of("ruleName", rule.getName(), "previousState", prev, "newState", "ACKNOWLEDGED"));
        return toInstanceResponse(inst, rule);
    }

    @Transactional
    public AlertInstanceResponse resolve(UUID tenantId, UUID instanceId, String actor, String note) {
        AlertInstanceEntity inst = instanceRepo.findByIdAndTenantId(instanceId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("ALERT_INSTANCE_NOT_FOUND", "Alert instance not found"));
        AlertRuleEntity rule = ruleRepo.findByIdAndTenantId(inst.getRuleId(), tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("ALERT_RULE_NOT_FOUND", "Alert rule not found"));
        String prev = inst.getState();
        Instant now = Instant.now();
        inst.setState("RESOLVED");
        inst.setResolvedAt(now);
        inst.setConsecutiveBreaches(0);
        inst.setUpdatedAt(now);
        inst = instanceRepo.save(inst);
        recordHistory(inst, "RESOLVED", prev, "RESOLVED", actor,
                note != null && !note.isBlank() ? note : "Manually resolved");
        auditService.record(tenantId, "ALERT_RESOLVED", "ALERT_INSTANCE", inst.getId(), actor,
                Map.of("ruleName", rule.getName(), "previousState", prev, "newState", "RESOLVED"));
        notificationService.dispatchAlert(tenantId, rule, inst, "RESOLVED");
        return toInstanceResponse(inst, rule);
    }

    @Transactional
    public AlertInstanceResponse silence(UUID tenantId, UUID instanceId, String actor, int durationMinutes, String reason) {
        if (durationMinutes <= 0 || durationMinutes > 10080) {
            throw new IllegalArgumentException("Silence duration must be between 1 and 10080 minutes");
        }
        AlertInstanceEntity inst = instanceRepo.findByIdAndTenantId(instanceId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("ALERT_INSTANCE_NOT_FOUND", "Alert instance not found"));
        AlertRuleEntity rule = ruleRepo.findByIdAndTenantId(inst.getRuleId(), tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("ALERT_RULE_NOT_FOUND", "Alert rule not found"));
        String prev = inst.getState();
        Instant now = Instant.now();
        inst.setState("SILENCED");
        inst.setSilencedUntil(now.plus(Duration.ofMinutes(durationMinutes)));
        inst.setUpdatedAt(now);
        inst = instanceRepo.save(inst);
        recordHistory(inst, "SILENCED", prev, "SILENCED", actor,
                "Silenced for " + durationMinutes + "m" + (reason != null && !reason.isBlank() ? ": " + reason : ""));
        auditService.record(tenantId, "ALERT_SILENCED", "ALERT_INSTANCE", inst.getId(), actor,
                Map.of("ruleName", rule.getName(), "durationMinutes", durationMinutes));
        return toInstanceResponse(inst, rule);
    }

    public BaselinePreviewResponse previewBaseline(
            UUID tenantId,
            String signal,
            String serviceName,
            String environment,
            String method,
            Double sensitivity,
            Integer windowHours,
            Integer minDataPoints
    ) {
        Instant now = Instant.now();
        int hours = windowHours != null && windowHours > 0 ? Math.min(168, windowHours) : 24;
        int minPts = minDataPoints != null && minDataPoints > 0 ? minDataPoints : 10;
        double sens = sensitivity != null && sensitivity > 0 ? sensitivity : 3.0;
        AlertMetricEvaluationData data = alertQueryService.fetchMetricData(
                tenantId, signal, serviceName, environment, 300, hours, now);

        double obs = data.currentValue() != null ? data.currentValue() : 0.0;
        BaselineEvaluationResult res = BaselineMath.evaluate(
                method, "GT", obs, sens, minPts, data.historicalBuckets(), now);

        List<BaselineChartPoint> chart = data.historicalBuckets().stream()
                .map(p -> new BaselineChartPoint(p.bucket(), p.value()))
                .toList();

        return new BaselinePreviewResponse(
                signal,
                serviceName,
                environment,
                res.warmingUp(),
                data.currentValue(),
                res.warmingUp() ? null : res.expectedBaseline(),
                res.warmingUp() ? null : res.upperBound(),
                res.warmingUp() ? null : res.lowerBound(),
                res.warmingUp() ? null : res.deviationSigma(),
                res.sampleCount(),
                res.detectionMethod(),
                res.confidence(),
                chart
        );
    }

    @Scheduled(fixedDelay = 15000, initialDelay = 20000)
    @SchedulerLock(name = "alert_scheduled_evaluation_loop", lockAtMostFor = "PT45S", lockAtLeastFor = "PT5S")
    public void scheduledEvaluationLoop() {
        List<AlertRuleEntity> enabledRules = ruleRepo.findByEnabledTrue();
        Instant now = Instant.now();
        for (AlertRuleEntity rule : enabledRules) {
            try {
                TenantContext.runWithTenant(rule.getTenantId(), () -> evaluateRuleInternal(rule, now));
            } catch (Exception e) {
                log.debug("Scheduled alert evaluation skipped for rule={}: {}", rule.getId(), e.getMessage());
            }
        }
    }

    @Transactional
    public AlertEvaluationResultResponse evaluateRuleById(UUID tenantId, UUID ruleId) {
        AlertRuleEntity rule = ruleRepo.findByIdAndTenantId(ruleId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("ALERT_RULE_NOT_FOUND", "Alert rule not found"));
        return evaluateRuleInternal(rule, Instant.now());
    }

    @Transactional
    public List<AlertEvaluationResultResponse> evaluateAllForTenant(UUID tenantId) {
        List<AlertRuleEntity> rules = ruleRepo.findByTenantIdOrderByCreatedAtDesc(tenantId);
        List<AlertEvaluationResultResponse> results = new ArrayList<>(rules.size());
        Instant now = Instant.now();
        for (AlertRuleEntity r : rules) {
            if (r.isEnabled()) {
                results.add(evaluateRuleInternal(r, now));
            }
        }
        return results;
    }

    @Transactional
    public AlertEvaluationResultResponse evaluateRuleInternal(AlertRuleEntity rule, Instant now) {
        long t0 = System.currentTimeMillis();
        int historyHours = "BASELINE".equals(rule.getRuleType())
                ? (rule.getBaselineWindowHours() != null ? rule.getBaselineWindowHours() : 24)
                : 0;

        AlertMetricEvaluationData metricData = alertQueryService.fetchMetricData(
                rule.getTenantId(),
                rule.getMetric(),
                rule.getServiceName(),
                rule.getEnvironment(),
                rule.getAggregationWindowSeconds(),
                historyHours,
                now
        );

        String fingerprint = (rule.getServiceName() != null && !rule.getServiceName().isBlank() ? rule.getServiceName() : "*")
                + ":" + (rule.getEnvironment() != null && !rule.getEnvironment().isBlank() ? rule.getEnvironment() : "*");

        if (metricData.currentValue() == null || metricData.currentSamples() <= 0) {
            return new AlertEvaluationResultResponse(
                    rule.getId(), rule.getName(), "NO_DATA", null, null, null, null,
                    rule.getRuleType(), null, 0, System.currentTimeMillis() - t0,
                    "No telemetry samples in the evaluation window");
        }

        double observed = metricData.currentValue();
        boolean breached;
        Double expectedBaseline = null;
        Double deviation = null;
        String detectionMethod = rule.getRuleType();
        String confidence = null;
        int sampleCount = (int) metricData.currentSamples();

        if ("BASELINE".equals(rule.getRuleType())) {
            int minPts = rule.getMinDataPoints() != null ? rule.getMinDataPoints() : 10;
            double sens = rule.getBaselineSensitivity() != null ? rule.getBaselineSensitivity() : 3.0;
            BaselineEvaluationResult res = BaselineMath.evaluate(
                    rule.getBaselineMethod(), rule.getOperator(), observed, sens, minPts,
                    metricData.historicalBuckets(), now);
            sampleCount = res.sampleCount();
            detectionMethod = res.detectionMethod();
            if (res.warmingUp()) {
                return new AlertEvaluationResultResponse(
                        rule.getId(), rule.getName(), "WARMING_UP", null, observed, null, null,
                        detectionMethod, null, sampleCount, System.currentTimeMillis() - t0,
                        "Baseline warming up (" + sampleCount + "/" + minPts + " historical buckets)");
            }
            expectedBaseline = res.expectedBaseline();
            deviation = res.deviationSigma();
            confidence = res.confidence();
            breached = res.breached();
        } else {
            double threshold = rule.getThreshold() != null ? rule.getThreshold() : 0.0;
            expectedBaseline = threshold;
            deviation = observed - threshold;
            breached = BaselineMath.evaluateThreshold(rule.getOperator(), observed, threshold);
        }

        Optional<AlertInstanceEntity> existingOpt = instanceRepo.findByTenantIdAndRuleIdAndFingerprint(
                rule.getTenantId(), rule.getId(), fingerprint);

        if (!breached) {
            if (existingOpt.isPresent()) {
                AlertInstanceEntity inst = existingOpt.get();
                String prevState = inst.getState();
                inst.setObservedValue(observed);
                inst.setExpectedBaseline(expectedBaseline);
                inst.setDeviation(deviation);
                inst.setLastEvaluatedAt(now);
                inst.setConsecutiveBreaches(0);
                if ("FIRING".equals(prevState) || "ACKNOWLEDGED".equals(prevState) || "PENDING".equals(prevState)) {
                    inst.setState("RESOLVED");
                    inst.setResolvedAt(now);
                    inst.setSummary(buildSummary(rule, observed, expectedBaseline, deviation, false));
                    inst.setUpdatedAt(now);
                    inst = instanceRepo.save(inst);
                    recordHistory(inst, "RESOLVED", prevState, "RESOLVED", "system",
                            "Metric returned within expected range");
                    if ("FIRING".equals(prevState) || "ACKNOWLEDGED".equals(prevState)) {
                        notificationService.dispatchAlert(rule.getTenantId(), rule, inst, "RESOLVED");
                    }
                    return new AlertEvaluationResultResponse(
                            rule.getId(), rule.getName(), "RESOLVED", "RESOLVED", observed, expectedBaseline,
                            deviation, detectionMethod, confidence, sampleCount, System.currentTimeMillis() - t0,
                            "Alert resolved");
                }
                inst.setUpdatedAt(now);
                instanceRepo.save(inst);
                return new AlertEvaluationResultResponse(
                        rule.getId(), rule.getName(), "OK", inst.getState(), observed, expectedBaseline,
                        deviation, detectionMethod, confidence, sampleCount, System.currentTimeMillis() - t0,
                        "Metric within threshold");
            }
            return new AlertEvaluationResultResponse(
                    rule.getId(), rule.getName(), "OK", null, observed, expectedBaseline,
                    deviation, detectionMethod, confidence, sampleCount, System.currentTimeMillis() - t0,
                    "Metric within threshold");
        }

        // Breached!
        AlertInstanceEntity inst = existingOpt.orElseGet(() -> {
            AlertInstanceEntity created = new AlertInstanceEntity();
            created.setTenantId(rule.getTenantId());
            created.setRuleId(rule.getId());
            created.setFingerprint(fingerprint);
            created.setServiceName(rule.getServiceName());
            created.setEnvironment(rule.getEnvironment());
            created.setState("PENDING");
            created.setSeverity(rule.getSeverity());
            created.setConsecutiveBreaches(0);
            created.setReopenCount(0);
            return created;
        });

        String prevState = inst.getState();
        if ("SILENCED".equals(prevState) && inst.getSilencedUntil() != null && inst.getSilencedUntil().isAfter(now)) {
            inst.setObservedValue(observed);
            inst.setExpectedBaseline(expectedBaseline);
            inst.setDeviation(deviation);
            inst.setLastEvaluatedAt(now);
            inst.setUpdatedAt(now);
            instanceRepo.save(inst);
            return new AlertEvaluationResultResponse(
                    rule.getId(), rule.getName(), "SILENCED", "SILENCED", observed, expectedBaseline,
                    deviation, detectionMethod, confidence, sampleCount, System.currentTimeMillis() - t0,
                    "Alert silenced until " + inst.getSilencedUntil());
        }

        int nextBreaches = inst.getConsecutiveBreaches() + 1;
        inst.setConsecutiveBreaches(nextBreaches);
        inst.setObservedValue(observed);
        inst.setExpectedBaseline(expectedBaseline);
        inst.setDeviation(deviation);
        inst.setDetectionMethod(detectionMethod);
        inst.setConfidence(confidence);
        inst.setSeverity(rule.getSeverity());
        inst.setLastEvaluatedAt(now);
        inst.setSummary(buildSummary(rule, observed, expectedBaseline, deviation, true));
        inst.setUpdatedAt(now);

        boolean shouldFire = nextBreaches >= Math.max(1, rule.getConsecutiveBreaches());
        if (shouldFire) {
            boolean transitionedToFiring = !"FIRING".equals(prevState) && !"ACKNOWLEDGED".equals(prevState);
            if ("RESOLVED".equals(prevState)) {
                inst.setReopenCount(inst.getReopenCount() + 1);
            }
            if (!"ACKNOWLEDGED".equals(prevState)) {
                inst.setState("FIRING");
                if (inst.getFiredAt() == null || "RESOLVED".equals(prevState)) {
                    inst.setFiredAt(now);
                }
            }
            inst = instanceRepo.save(inst);
            if (transitionedToFiring) {
                String evt = "RESOLVED".equals(prevState) ? "REOPENED" : "FIRING";
                recordHistory(inst, evt, prevState, inst.getState(), "system", inst.getSummary());
            }

            boolean cooldownElapsed = inst.getLastNotifiedAt() == null
                    || Duration.between(inst.getLastNotifiedAt(), now).getSeconds() >= rule.getCooldownSeconds();
            if (!"ACKNOWLEDGED".equals(inst.getState()) && (transitionedToFiring || cooldownElapsed)) {
                notificationService.dispatchAlert(rule.getTenantId(), rule, inst, "FIRING");
                inst.setLastNotifiedAt(now);
                inst = instanceRepo.save(inst);
            }
        } else {
            inst.setState("PENDING");
            boolean isNew = inst.getId() == null;
            inst = instanceRepo.save(inst);
            if (isNew || "RESOLVED".equals(prevState)) {
                recordHistory(inst, "PENDING", prevState, "PENDING", "system",
                        "Breach " + nextBreaches + "/" + rule.getConsecutiveBreaches() + ": " + inst.getSummary());
            }
        }

        return new AlertEvaluationResultResponse(
                rule.getId(), rule.getName(), inst.getState(), inst.getState(), observed, expectedBaseline,
                deviation, detectionMethod, confidence, sampleCount, System.currentTimeMillis() - t0,
                inst.getSummary());
    }

    private void recordHistory(
            AlertInstanceEntity inst, String eventType, String fromState, String toState, String actor, String msg
    ) {
        AlertHistoryEntity h = new AlertHistoryEntity();
        h.setTenantId(inst.getTenantId());
        h.setRuleId(inst.getRuleId());
        h.setInstanceId(inst.getId());
        h.setEventType(eventType);
        h.setFromState(fromState);
        h.setToState(toState);
        h.setActor(actor);
        h.setMessage(msg);
        h.setObservedValue(inst.getObservedValue());
        h.setExpectedBaseline(inst.getExpectedBaseline());
        h.setDeviation(inst.getDeviation());
        historyRepo.save(h);
    }

    private static String buildSummary(
            AlertRuleEntity rule, double observed, Double baseline, Double deviation, boolean breached
    ) {
        String scope = (rule.getServiceName() != null && !rule.getServiceName().isBlank()) ? rule.getServiceName() : "all services";
        if (!breached) {
            return String.format(Locale.US, "%s on %s recovered (observed=%.2f)", rule.getMetric(), scope, observed);
        }
        if ("BASELINE".equals(rule.getRuleType()) && baseline != null && deviation != null) {
            return String.format(Locale.US, "%s on %s = %.2f (expected=%.2f, deviation=%.2fσ)",
                    rule.getMetric(), scope, observed, baseline, deviation);
        }
        return String.format(Locale.US, "%s on %s = %.2f (%s %.2f)",
                rule.getMetric(), scope, observed, rule.getOperator(), rule.getThreshold() != null ? rule.getThreshold() : 0.0);
    }

    private void validateRuleRequest(AlertRuleCreateRequest req) {
        String rt = req.ruleType().trim().toUpperCase(Locale.ROOT);
        if (!ALLOWED_RULE_TYPES.contains(rt)) {
            throw new IllegalArgumentException("Unsupported ruleType: " + req.ruleType());
        }
        if (!alertQueryService.isSupportedSignal(req.metric())) {
            throw new IllegalArgumentException("Unsupported metric signal: " + req.metric());
        }
        String op = req.operator().trim().toUpperCase(Locale.ROOT);
        if (!ALLOWED_OPERATORS.contains(op)) {
            throw new IllegalArgumentException("Unsupported operator: " + req.operator());
        }
        String sev = req.severity().trim().toUpperCase(Locale.ROOT);
        if (!ALLOWED_SEVERITIES.contains(sev)) {
            throw new IllegalArgumentException("Unsupported severity: " + req.severity());
        }
        if ("THRESHOLD".equals(rt) && req.threshold() == null) {
            throw new IllegalArgumentException("Threshold value is required for THRESHOLD rules");
        }
        if ("BASELINE".equals(rt) && req.baselineMethod() != null
                && !ALLOWED_BASELINE_METHODS.contains(req.baselineMethod().trim().toUpperCase(Locale.ROOT))) {
            throw new IllegalArgumentException("Unsupported baselineMethod: " + req.baselineMethod());
        }
    }

    private void applyRuleFields(AlertRuleEntity entity, UUID tenantId, String username, AlertRuleCreateRequest req) {
        entity.setTenantId(tenantId);
        entity.setName(req.name().trim());
        entity.setDescription(req.description());
        entity.setRuleType(req.ruleType().trim().toUpperCase(Locale.ROOT));
        entity.setMetric(req.metric().trim());
        entity.setServiceName(req.serviceName() != null && !req.serviceName().isBlank() ? req.serviceName().trim() : null);
        entity.setEnvironment(req.environment() != null && !req.environment().isBlank() ? req.environment().trim() : null);
        entity.setAggregationWindowSeconds(req.aggregationWindowSeconds() != null && req.aggregationWindowSeconds() >= 60 ? req.aggregationWindowSeconds() : 300);
        entity.setEvaluationIntervalSeconds(req.evaluationIntervalSeconds() != null && req.evaluationIntervalSeconds() >= 15 ? req.evaluationIntervalSeconds() : 60);
        entity.setOperator(req.operator().trim().toUpperCase(Locale.ROOT));
        entity.setThreshold(req.threshold());
        entity.setConsecutiveBreaches(req.consecutiveBreaches() != null && req.consecutiveBreaches() >= 1 ? req.consecutiveBreaches() : 1);
        entity.setBaselineMethod(req.baselineMethod() != null ? req.baselineMethod().trim().toUpperCase(Locale.ROOT) : "EWMA");
        entity.setBaselineSensitivity(req.baselineSensitivity() != null && req.baselineSensitivity() > 0 ? req.baselineSensitivity() : 3.0);
        entity.setBaselineWindowHours(req.baselineWindowHours() != null && req.baselineWindowHours() > 0 ? req.baselineWindowHours() : 24);
        entity.setMinDataPoints(req.minDataPoints() != null && req.minDataPoints() >= 5 ? req.minDataPoints() : 10);
        entity.setSeverity(req.severity().trim().toUpperCase(Locale.ROOT));
        entity.setEnabled(req.enabled() == null || req.enabled());
        entity.setCooldownSeconds(req.cooldownSeconds() != null && req.cooldownSeconds() >= 0 ? req.cooldownSeconds() : 300);
        entity.setNotificationChannelIds(req.notificationChannelIds() == null
                ? List.of()
                : req.notificationChannelIds().stream().map(UUID::toString).toList());
        entity.setCreatedBy(username);
    }

    private AlertRuleResponse toRuleResponse(AlertRuleEntity e) {
        List<UUID> chIds = e.getNotificationChannelIds() == null ? List.of() :
                e.getNotificationChannelIds().stream().map(UUID::fromString).toList();
        return new AlertRuleResponse(
                e.getId(), e.getName(), e.getDescription(), e.getRuleType(), e.getMetric(),
                e.getServiceName(), e.getEnvironment(), e.getAggregationWindowSeconds(),
                e.getEvaluationIntervalSeconds(), e.getOperator(), e.getThreshold(),
                e.getConsecutiveBreaches(), e.getBaselineMethod(), e.getBaselineSensitivity(),
                e.getBaselineWindowHours(), e.getMinDataPoints(), e.getSeverity(),
                e.isEnabled(), e.getCooldownSeconds(), chIds, e.getCreatedBy(),
                e.getCreatedAt(), e.getUpdatedAt());
    }

    private AlertInstanceResponse toInstanceResponse(AlertInstanceEntity i, AlertRuleEntity r) {
        return new AlertInstanceResponse(
                i.getId(), i.getRuleId(),
                r != null ? r.getName() : "Deleted rule",
                r != null ? r.getRuleType() : "THRESHOLD",
                r != null ? r.getMetric() : "",
                i.getFingerprint(), i.getServiceName(), i.getEnvironment(),
                i.getState(), i.getSeverity(), i.getConsecutiveBreaches(),
                i.getObservedValue(), i.getExpectedBaseline(), i.getDeviation(),
                i.getDetectionMethod(), i.getConfidence(), i.getSummary(),
                i.getFiredAt(), i.getAcknowledgedAt(), i.getAcknowledgedBy(),
                i.getResolvedAt(), i.getSilencedUntil(), i.getLastEvaluatedAt(),
                i.getLastNotifiedAt(), i.getReopenCount());
    }
}
