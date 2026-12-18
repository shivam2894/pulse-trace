package com.apm.platform.controlplane.service;

import com.apm.platform.controlplane.api.dto.FleetRolloutDtos.*;
import com.apm.platform.controlplane.domain.FleetAgentEntity;
import com.apm.platform.controlplane.domain.FleetRolloutEntity;
import com.apm.platform.controlplane.domain.FleetRolloutTargetEntity;
import com.apm.platform.controlplane.repository.FleetAgentRepository;
import com.apm.platform.controlplane.repository.FleetRolloutRepository;
import com.apm.platform.controlplane.repository.FleetRolloutTargetRepository;
import com.apm.platform.shared.exception.ConflictException;
import com.apm.platform.shared.exception.ResourceNotFoundException;
import io.micrometer.core.instrument.MeterRegistry;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.yaml.snakeyaml.Yaml;

import java.time.Instant;
import java.util.*;

@Service
public class FleetRolloutService {

    private static final Logger log = LoggerFactory.getLogger(FleetRolloutService.class);
    private static final List<Integer> DEFAULT_WAVES = List.of(10, 50, 100);
    private static final List<String> ACTIVE_ROLLOUT_STATUSES = List.of("RUNNING", "PAUSED", "ROLLING_BACK");

    private final FleetRolloutRepository rolloutRepository;
    private final FleetRolloutTargetRepository targetRepository;
    private final FleetAgentRepository fleetAgentRepository;
    private final AuditService auditService;
    private final MeterRegistry meterRegistry;

    public FleetRolloutService(
            FleetRolloutRepository rolloutRepository,
            FleetRolloutTargetRepository targetRepository,
            FleetAgentRepository fleetAgentRepository,
            AuditService auditService,
            MeterRegistry meterRegistry
    ) {
        this.rolloutRepository = rolloutRepository;
        this.targetRepository = targetRepository;
        this.fleetAgentRepository = fleetAgentRepository;
        this.auditService = auditService;
        this.meterRegistry = meterRegistry;
    }

    @Transactional(readOnly = true)
    public List<FleetRolloutSummaryDto> listRollouts(UUID tenantId) {
        return rolloutRepository.findAllByTenantIdOrderByCreatedAtDesc(tenantId).stream()
                .map(r -> toSummary(r, targetRepository.findAllByRolloutIdOrderByCohortOrderAsc(r.getId())))
                .toList();
    }

    @Transactional(readOnly = true)
    public FleetRolloutDetailDto getRollout(UUID tenantId, UUID rolloutId) {
        FleetRolloutEntity rollout = requireOwned(tenantId, rolloutId);
        List<FleetRolloutTargetEntity> targets = targetRepository.findAllByRolloutIdOrderByCohortOrderAsc(rolloutId);
        return toDetail(rollout, targets);
    }

    @Transactional
    public FleetRolloutDetailDto createRollout(UUID tenantId, CreateFleetRolloutRequest req, String actor) {
        String yaml = req.configYaml().trim();
        String hash = ApiKeyService.sha256Hex(yaml);
        List<Integer> waves = normalizeWaves(req.wavePercentages());
        int threshold = req.healthThresholdPct() != null ? req.healthThresholdPct() : 100;
        int observationSec = req.observationSeconds() != null ? req.observationSeconds() : 30;
        boolean autoRollback = req.autoRollback() == null || req.autoRollback();

        FleetRolloutEntity rollout = new FleetRolloutEntity();
        rollout.setTenantId(tenantId);
        rollout.setName(req.name().trim());
        rollout.setAgentType(req.agentType() != null && !req.agentType().isBlank() ? req.agentType().trim() : null);
        rollout.setEnvironmentId(req.environmentId());
        rollout.setTargetConfigYaml(yaml);
        rollout.setTargetConfigHash(hash);
        rollout.setWavePercentages(waves);
        rollout.setHealthThresholdPct(threshold);
        rollout.setObservationSeconds(observationSec);
        rollout.setAutoRollback(autoRollback);
        rollout.setCreatedBy(actor != null && !actor.isBlank() ? actor : "system");
        rollout.setStatus("VALIDATING");

        String validationError = validateYaml(yaml, rollout.getAgentType());
        if (validationError != null) {
            rollout.setStatus("FAILED");
            rollout.setValidationError(validationError);
            rollout.setFailureReason("Configuration validation failed: " + validationError);
            rollout.setCompletedAt(Instant.now());
            FleetRolloutEntity saved = rolloutRepository.save(rollout);
            auditService.record(tenantId, "FLEET_ROLLOUT_VALIDATION_FAILED", "FLEET_ROLLOUT", saved.getId(),
                    rollout.getCreatedBy(), Map.of("name", saved.getName(), "error", validationError));
            return toDetail(saved, List.of());
        }

        List<FleetAgentEntity> matchingAgents = findMatchingAgents(tenantId, rollout.getAgentType(), rollout.getEnvironmentId());
        if (matchingAgents.isEmpty()) {
            rollout.setStatus("FAILED");
            rollout.setValidationError("No matching OpAMP fleet agents found for rollout target scope");
            rollout.setFailureReason(rollout.getValidationError());
            rollout.setCompletedAt(Instant.now());
            FleetRolloutEntity saved = rolloutRepository.save(rollout);
            return toDetail(saved, List.of());
        }

        rollout.setStatus("READY");
        rollout.setTotalTargets(matchingAgents.size());
        FleetRolloutEntity saved = rolloutRepository.save(rollout);

        List<FleetRolloutTargetEntity> targets = buildDeterministicWaveTargets(saved, matchingAgents, waves);
        targetRepository.saveAll(targets);

        auditService.record(tenantId, "FLEET_ROLLOUT_CREATED", "FLEET_ROLLOUT", saved.getId(),
                saved.getCreatedBy(), Map.of(
                        "name", saved.getName(),
                        "totalTargets", targets.size(),
                        "targetConfigHash", hash,
                        "waves", waves
                ));

        if (Boolean.TRUE.equals(req.startImmediately())) {
            return startRollout(tenantId, saved.getId(), saved.getCreatedBy());
        }
        return toDetail(saved, targets);
    }

    @Transactional
    public FleetRolloutDetailDto startRollout(UUID tenantId, UUID rolloutId, String actor) {
        FleetRolloutEntity rollout = requireOwned(tenantId, rolloutId);
        if (!"READY".equals(rollout.getStatus()) && !"DRAFT".equals(rollout.getStatus())) {
            throw new ConflictException("ROLLOUT_NOT_READY", "Rollout is in state " + rollout.getStatus() + " and cannot be started");
        }
        if (rolloutRepository.existsByTenantIdAndStatusInAndIdNot(tenantId, ACTIVE_ROLLOUT_STATUSES, rolloutId)) {
            throw new ConflictException("ROLLOUT_CONFLICT", "Another active fleet rollout is already in progress for this tenant");
        }

        List<FleetRolloutTargetEntity> targets = targetRepository.findAllByRolloutIdOrderByCohortOrderAsc(rolloutId);
        if (targets.isEmpty()) {
            throw new ConflictException("ROLLOUT_NO_TARGETS", "Rollout has no target agents");
        }

        rollout.setStatus("RUNNING");
        rollout.setCurrentWave(1);
        rollout.setWaveStartedAt(Instant.now());
        rollout.setUpdatedAt(Instant.now());
        rolloutRepository.save(rollout);

        dispatchWave(rollout, 1);
        auditService.record(tenantId, "FLEET_ROLLOUT_STARTED", "FLEET_ROLLOUT", rolloutId, actor,
                Map.of("name", rollout.getName(), "wave", 1, "totalTargets", targets.size()));
        meterRegistry.counter("pulsetrace_fleet_rollouts_started_total").increment();
        return toDetail(rollout, targetRepository.findAllByRolloutIdOrderByCohortOrderAsc(rolloutId));
    }

    @Transactional
    public FleetRolloutDetailDto pauseRollout(UUID tenantId, UUID rolloutId, String actor) {
        FleetRolloutEntity rollout = requireOwned(tenantId, rolloutId);
        if (!"RUNNING".equals(rollout.getStatus())) {
            throw new ConflictException("ROLLOUT_NOT_RUNNING", "Only RUNNING rollouts can be paused");
        }
        rollout.setStatus("PAUSED");
        rollout.setUpdatedAt(Instant.now());
        rolloutRepository.save(rollout);
        auditService.record(tenantId, "FLEET_ROLLOUT_PAUSED", "FLEET_ROLLOUT", rolloutId, actor,
                Map.of("currentWave", rollout.getCurrentWave()));
        return toDetail(rollout, targetRepository.findAllByRolloutIdOrderByCohortOrderAsc(rolloutId));
    }

    @Transactional
    public FleetRolloutDetailDto resumeRollout(UUID tenantId, UUID rolloutId, String actor) {
        FleetRolloutEntity rollout = requireOwned(tenantId, rolloutId);
        if (!"PAUSED".equals(rollout.getStatus())) {
            throw new ConflictException("ROLLOUT_NOT_PAUSED", "Only PAUSED rollouts can be resumed");
        }
        rollout.setStatus("RUNNING");
        rollout.setWaveStartedAt(Instant.now());
        rollout.setUpdatedAt(Instant.now());
        rolloutRepository.save(rollout);
        auditService.record(tenantId, "FLEET_ROLLOUT_RESUMED", "FLEET_ROLLOUT", rolloutId, actor,
                Map.of("currentWave", rollout.getCurrentWave()));
        return toDetail(rollout, targetRepository.findAllByRolloutIdOrderByCohortOrderAsc(rolloutId));
    }

    @Transactional
    public FleetRolloutDetailDto cancelRollout(UUID tenantId, UUID rolloutId, String actor) {
        FleetRolloutEntity rollout = requireOwned(tenantId, rolloutId);
        if (!List.of("READY", "DRAFT", "RUNNING", "PAUSED").contains(rollout.getStatus())) {
            throw new ConflictException("ROLLOUT_TERMINAL", "Rollout is already in terminal state " + rollout.getStatus());
        }
        List<FleetRolloutTargetEntity> targets = targetRepository.findAllByRolloutIdOrderByCohortOrderAsc(rolloutId);
        for (FleetRolloutTargetEntity target : targets) {
            if ("PENDING".equals(target.getTargetStatus())) {
                target.setTargetStatus("SKIPPED");
            }
        }
        targetRepository.saveAll(targets);
        rollout.setStatus("CANCELLED");
        rollout.setCompletedAt(Instant.now());
        rollout.setUpdatedAt(Instant.now());
        rolloutRepository.save(rollout);
        auditService.record(tenantId, "FLEET_ROLLOUT_CANCELLED", "FLEET_ROLLOUT", rolloutId, actor,
                Map.of("currentWave", rollout.getCurrentWave()));
        return toDetail(rollout, targets);
    }

    @Transactional
    public FleetRolloutDetailDto rollbackRollout(UUID tenantId, UUID rolloutId, String reason, String actor) {
        FleetRolloutEntity rollout = requireOwned(tenantId, rolloutId);
        if (List.of("ROLLED_BACK", "CANCELLED").contains(rollout.getStatus())) {
            throw new ConflictException("ROLLOUT_ALREADY_ROLLED_BACK", "Rollout is already " + rollout.getStatus());
        }
        String effectiveReason = (reason != null && !reason.isBlank()) ? reason.trim() : "Manual rollback requested by " + actor;
        executeRollback(rollout, effectiveReason, actor, false);
        return toDetail(rollout, targetRepository.findAllByRolloutIdOrderByCohortOrderAsc(rolloutId));
    }

    @Scheduled(fixedDelay = 5000)
    @SchedulerLock(name = "fleet_rollout_evaluate_loop", lockAtMostFor = "PT45S", lockAtLeastFor = "PT2S")
    @Transactional
    public void scheduledEvaluateActiveRollouts() {
        evaluateActiveRollouts();
    }

    @Transactional
    public void evaluateActiveRollouts() {
        List<FleetRolloutEntity> running = rolloutRepository.findAllByStatusIn(List.of("RUNNING"));
        for (FleetRolloutEntity rollout : running) {
            try {
                evaluateSingleRollout(rollout);
            } catch (Exception ex) {
                log.warn("Error evaluating fleet rollout {}: {}", rollout.getId(), ex.getMessage());
            }
        }
    }

    @Transactional
    public FleetRolloutDetailDto evaluateRollout(UUID tenantId, UUID rolloutId) {
        FleetRolloutEntity rollout = requireOwned(tenantId, rolloutId);
        if ("RUNNING".equals(rollout.getStatus())) {
            evaluateSingleRollout(rollout);
        }
        return toDetail(rollout, targetRepository.findAllByRolloutIdOrderByCohortOrderAsc(rolloutId));
    }

    private void evaluateSingleRollout(FleetRolloutEntity rollout) {
        Instant now = Instant.now();
        List<FleetRolloutTargetEntity> waveTargets = targetRepository
                .findAllByRolloutIdAndWaveNumberOrderByCohortOrderAsc(rollout.getId(), rollout.getCurrentWave());

        if (waveTargets.isEmpty()) {
            advanceOrCompleteWave(rollout, now);
            return;
        }

        boolean timedOut = rollout.getWaveStartedAt() != null
                && now.isAfter(rollout.getWaveStartedAt().plusSeconds(rollout.getObservationSeconds()));

        int healthyCount = 0;
        int failedCount = 0;
        int pendingCount = 0;
        String firstError = null;

        for (FleetRolloutTargetEntity target : waveTargets) {
            FleetAgentEntity agent = fleetAgentRepository.findById(target.getFleetAgentId()).orElse(null);
            if (agent == null) {
                target.setTargetStatus("FAILED");
                target.setLastError("Target fleet agent no longer exists");
                failedCount++;
                if (firstError == null) firstError = target.getLastError();
                continue;
            }

            boolean hashMatched = rollout.getTargetConfigHash().equals(agent.getEffectiveConfigHash());
            String configStatus = agent.getConfigStatus();
            String healthStatus = agent.getHealthStatus();

            if ("FAILED".equalsIgnoreCase(configStatus) || "UNHEALTHY".equalsIgnoreCase(healthStatus)) {
                target.setTargetStatus("FAILED");
                String err = agent.getLastConfigError() != null && !agent.getLastConfigError().isBlank()
                        ? agent.getLastConfigError()
                        : ("UNHEALTHY".equalsIgnoreCase(healthStatus) ? "Agent reported UNHEALTHY status" : "Agent reported config FAILED");
                target.setLastError(err);
                failedCount++;
                if (firstError == null) firstError = err;
            } else if ("APPLIED".equalsIgnoreCase(configStatus) && hashMatched) {
                target.setTargetStatus("HEALTHY");
                target.setVerifiedAt(now);
                healthyCount++;
            } else if (timedOut) {
                target.setTargetStatus("FAILED");
                target.setLastError("Timed out after " + rollout.getObservationSeconds()
                        + "s waiting for effective config hash match (status=" + configStatus + ")");
                failedCount++;
                if (firstError == null) firstError = target.getLastError();
            } else {
                pendingCount++;
            }
        }
        targetRepository.saveAll(waveTargets);

        int totalInWave = waveTargets.size();
        int maxAllowedFailures = (int) Math.floor(totalInWave * (100 - rollout.getHealthThresholdPct()) / 100.0);
        if (failedCount > maxAllowedFailures) {
            String reason = "Wave " + rollout.getCurrentWave() + " failed (" + failedCount + "/" + totalInWave
                    + " failed): " + (firstError != null ? firstError : "health threshold violated");
            if (rollout.isAutoRollback()) {
                executeRollback(rollout, reason, "system-auto-rollback", true);
            } else {
                rollout.setStatus("FAILED");
                rollout.setFailureReason(reason);
                rollout.setCompletedAt(now);
                rollout.setUpdatedAt(now);
                rolloutRepository.save(rollout);
                meterRegistry.counter("pulsetrace_fleet_rollouts_total", "outcome", "failed").increment();
            }
            return;
        }

        if (pendingCount == 0 && healthyCount + failedCount == totalInWave) {
            advanceOrCompleteWave(rollout, now);
        }
    }

    private void advanceOrCompleteWave(FleetRolloutEntity rollout, Instant now) {
        int nextWave = rollout.getCurrentWave() + 1;
        int maxWaves = rollout.getWavePercentages() != null ? rollout.getWavePercentages().size() : 3;
        while (nextWave <= maxWaves) {
            List<FleetRolloutTargetEntity> nextTargets = targetRepository
                    .findAllByRolloutIdAndWaveNumberOrderByCohortOrderAsc(rollout.getId(), nextWave);
            if (!nextTargets.isEmpty()) {
                rollout.setCurrentWave(nextWave);
                rollout.setWaveStartedAt(now);
                rollout.setUpdatedAt(now);
                rolloutRepository.save(rollout);
                dispatchWave(rollout, nextWave);
                auditService.record(rollout.getTenantId(), "FLEET_ROLLOUT_WAVE_ADVANCED", "FLEET_ROLLOUT",
                        rollout.getId(), "system", Map.of("wave", nextWave, "targets", nextTargets.size()));
                return;
            }
            nextWave++;
        }

        rollout.setStatus("SUCCEEDED");
        rollout.setCompletedAt(now);
        rollout.setUpdatedAt(now);
        rolloutRepository.save(rollout);
        auditService.record(rollout.getTenantId(), "FLEET_ROLLOUT_SUCCEEDED", "FLEET_ROLLOUT",
                rollout.getId(), "system", Map.of("name", rollout.getName(), "totalTargets", rollout.getTotalTargets()));
        meterRegistry.counter("pulsetrace_fleet_rollouts_total", "outcome", "succeeded").increment();
    }

    private void dispatchWave(FleetRolloutEntity rollout, int waveNumber) {
        Instant now = Instant.now();
        List<FleetRolloutTargetEntity> targets = targetRepository
                .findAllByRolloutIdAndWaveNumberOrderByCohortOrderAsc(rollout.getId(), waveNumber);
        for (FleetRolloutTargetEntity target : targets) {
            FleetAgentEntity agent = fleetAgentRepository.findById(target.getFleetAgentId()).orElse(null);
            if (agent == null) {
                target.setTargetStatus("FAILED");
                target.setLastError("Fleet agent not found at dispatch");
                continue;
            }
            agent.setDesiredConfigYaml(rollout.getTargetConfigYaml());
            agent.setDesiredConfigHash(rollout.getTargetConfigHash());
            agent.setConfigStatus("APPLYING");
            agent.setLastConfigError(null);
            agent.setUpdatedAt(now);
            fleetAgentRepository.save(agent);

            target.setTargetStatus("DISPATCHED");
            target.setDispatchedAt(now);
        }
        targetRepository.saveAll(targets);
    }

    private void executeRollback(FleetRolloutEntity rollout, String reason, String actor, boolean automatic) {
        Instant now = Instant.now();
        rollout.setStatus("ROLLING_BACK");
        rollout.setFailureReason(reason);
        rollout.setUpdatedAt(now);
        rolloutRepository.save(rollout);

        List<FleetRolloutTargetEntity> targets = targetRepository.findAllByRolloutIdOrderByCohortOrderAsc(rollout.getId());
        for (FleetRolloutTargetEntity target : targets) {
            if ("PENDING".equals(target.getTargetStatus())) {
                target.setTargetStatus("SKIPPED");
                continue;
            }
            FleetAgentEntity agent = fleetAgentRepository.findById(target.getFleetAgentId()).orElse(null);
            if (agent != null) {
                agent.setDesiredConfigYaml(target.getPreviousConfigYaml());
                agent.setDesiredConfigHash(target.getPreviousConfigHash());
                agent.setConfigStatus(target.getPreviousConfigYaml() != null ? "APPLYING" : "UNSET");
                agent.setLastConfigError(null);
                agent.setUpdatedAt(now);
                fleetAgentRepository.save(agent);
            }
            target.setTargetStatus("ROLLED_BACK");
            target.setRolledBackAt(now);
        }
        targetRepository.saveAll(targets);

        rollout.setStatus("ROLLED_BACK");
        rollout.setCompletedAt(now);
        rollout.setUpdatedAt(now);
        rolloutRepository.save(rollout);

        auditService.record(
                rollout.getTenantId(),
                automatic ? "FLEET_ROLLOUT_AUTO_ROLLED_BACK" : "FLEET_ROLLOUT_MANUAL_ROLLED_BACK",
                "FLEET_ROLLOUT",
                rollout.getId(),
                actor,
                Map.of("name", rollout.getName(), "reason", reason)
        );
        meterRegistry.counter("pulsetrace_fleet_rollouts_total", "outcome", "rolled_back").increment();
    }

    private List<FleetAgentEntity> findMatchingAgents(UUID tenantId, String agentType, UUID environmentId) {
        return fleetAgentRepository.findAllByTenantIdOrderByLastSeenAtDesc(tenantId).stream()
                .filter(a -> agentType == null || agentType.equalsIgnoreCase(a.getAgentType()))
                .filter(a -> environmentId == null || environmentId.equals(a.getEnvironmentId()))
                .sorted(Comparator.comparing(FleetAgentEntity::getInstanceUid))
                .toList();
    }

    private List<FleetRolloutTargetEntity> buildDeterministicWaveTargets(
            FleetRolloutEntity rollout, List<FleetAgentEntity> agents, List<Integer> waves) {
        int n = agents.size();
        int w1Pct = waves.get(0);
        int w2Pct = waves.size() > 1 ? waves.get(1) : 100;

        int w1End = Math.max(1, (int) Math.ceil(n * (w1Pct / 100.0)));
        int w2End = Math.max(w1End, (int) Math.ceil(n * (w2Pct / 100.0)));
        if (w1End > n) w1End = n;
        if (w2End > n) w2End = n;

        List<FleetRolloutTargetEntity> targets = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            FleetAgentEntity agent = agents.get(i);
            int waveNumber = (i < w1End) ? 1 : (i < w2End ? 2 : 3);
            FleetRolloutTargetEntity t = new FleetRolloutTargetEntity();
            t.setRolloutId(rollout.getId());
            t.setTenantId(rollout.getTenantId());
            t.setFleetAgentId(agent.getId());
            t.setInstanceUid(agent.getInstanceUid());
            t.setWaveNumber(waveNumber);
            t.setCohortOrder(i + 1);
            t.setPreviousConfigYaml(agent.getEffectiveConfigYaml() != null
                    ? agent.getEffectiveConfigYaml()
                    : agent.getDesiredConfigYaml());
            t.setPreviousConfigHash(agent.getEffectiveConfigHash() != null
                    ? agent.getEffectiveConfigHash()
                    : agent.getDesiredConfigHash());
            t.setTargetStatus("PENDING");
            targets.add(t);
        }
        return targets;
    }

    static String validateYaml(String yamlText, String agentType) {
        if (yamlText == null || yamlText.isBlank()) {
            return "Configuration YAML must not be empty";
        }
        try {
            Yaml yaml = new Yaml();
            Object parsed = yaml.load(yamlText);
            if (!(parsed instanceof Map<?, ?> map) || map.isEmpty()) {
                return "Configuration YAML must be a non-empty YAML mapping";
            }
            if (agentType == null || "OTEL_COLLECTOR".equalsIgnoreCase(agentType) || "OTEL_SUPERVISOR".equalsIgnoreCase(agentType)) {
                boolean hasService = map.containsKey("service") && map.get("service") instanceof Map<?, ?>;
                boolean hasReceivers = map.containsKey("receivers") && map.get("receivers") instanceof Map<?, ?>;
                if (!hasService && !hasReceivers) {
                    return "Collector configuration must define at least a 'service' or 'receivers' mapping";
                }
            }
            return null;
        } catch (Exception ex) {
            return "Invalid YAML syntax: " + ex.getMessage();
        }
    }

    private List<Integer> normalizeWaves(List<Integer> requested) {
        if (requested == null || requested.isEmpty()) {
            return DEFAULT_WAVES;
        }
        List<Integer> clean = requested.stream()
                .filter(Objects::nonNull)
                .map(v -> Math.max(1, Math.min(100, v)))
                .distinct()
                .sorted()
                .toList();
        if (clean.isEmpty()) {
            return DEFAULT_WAVES;
        }
        if (clean.get(clean.size() - 1) != 100) {
            List<Integer> withHundred = new ArrayList<>(clean);
            withHundred.add(100);
            return withHundred;
        }
        return clean;
    }

    private FleetRolloutEntity requireOwned(UUID tenantId, UUID rolloutId) {
        return rolloutRepository.findByTenantIdAndId(tenantId, rolloutId)
                .orElseThrow(() -> new ResourceNotFoundException("FLEET_ROLLOUT_NOT_FOUND", "Fleet rollout not found: " + rolloutId));
    }

    private FleetRolloutSummaryDto toSummary(FleetRolloutEntity r, List<FleetRolloutTargetEntity> targets) {
        int healthy = (int) targets.stream().filter(t -> "HEALTHY".equals(t.getTargetStatus())).count();
        int failed = (int) targets.stream().filter(t -> "FAILED".equals(t.getTargetStatus())).count();
        int rolledBack = (int) targets.stream().filter(t -> "ROLLED_BACK".equals(t.getTargetStatus())).count();
        return new FleetRolloutSummaryDto(
                r.getId(), r.getName(), r.getAgentType(), r.getEnvironmentId(), r.getTargetConfigHash(),
                r.getStatus(), r.getCurrentWave(), r.getWavePercentages(), r.getHealthThresholdPct(),
                r.getObservationSeconds(), r.isAutoRollback(), r.getTotalTargets(), healthy, failed, rolledBack,
                r.getValidationError(), r.getFailureReason(), r.getCreatedBy(),
                r.getWaveStartedAt(), r.getCreatedAt(), r.getUpdatedAt(), r.getCompletedAt()
        );
    }

    private FleetRolloutDetailDto toDetail(FleetRolloutEntity r, List<FleetRolloutTargetEntity> targets) {
        int healthy = (int) targets.stream().filter(t -> "HEALTHY".equals(t.getTargetStatus())).count();
        int failed = (int) targets.stream().filter(t -> "FAILED".equals(t.getTargetStatus())).count();
        int rolledBack = (int) targets.stream().filter(t -> "ROLLED_BACK".equals(t.getTargetStatus())).count();
        List<FleetRolloutTargetDto> targetDtos = targets.stream()
                .map(t -> new FleetRolloutTargetDto(
                        t.getId(), t.getFleetAgentId(), t.getInstanceUid(), t.getWaveNumber(), t.getCohortOrder(),
                        t.getPreviousConfigHash(), t.getTargetStatus(), t.getLastError(),
                        t.getDispatchedAt(), t.getVerifiedAt(), t.getRolledBackAt()
                ))
                .toList();
        return new FleetRolloutDetailDto(
                r.getId(), r.getName(), r.getAgentType(), r.getEnvironmentId(),
                FleetService.redactSensitiveYaml(r.getTargetConfigYaml()),
                r.getTargetConfigHash(), r.getStatus(), r.getCurrentWave(), r.getWavePercentages(),
                r.getHealthThresholdPct(), r.getObservationSeconds(), r.isAutoRollback(),
                r.getTotalTargets(), healthy, failed, rolledBack,
                r.getValidationError(), r.getFailureReason(), r.getCreatedBy(),
                r.getWaveStartedAt(), r.getCreatedAt(), r.getUpdatedAt(), r.getCompletedAt(),
                targetDtos
        );
    }
}
