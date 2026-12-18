package com.apm.platform.controlplane.service;

import com.apm.platform.controlplane.api.dto.AgentDtos.*;
import com.apm.platform.controlplane.domain.*;
import com.apm.platform.controlplane.repository.*;
import com.apm.platform.controlplane.security.ApiKeyPrincipal;
import com.apm.platform.shared.exception.ForbiddenScopeException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.*;

@Service
public class AgentService {

    private static final Duration ONLINE_THRESHOLD = Duration.ofSeconds(90);
    private static final Duration STALE_THRESHOLD = Duration.ofMinutes(5);

    private final AgentInstanceRepository agentInstanceRepository;
    private final AgentConfigurationRepository agentConfigurationRepository;
    private final ApplicationService applicationService;
    private final EnvironmentService environmentService;
    private final EnvironmentRepository environmentRepository;
    private final ApplicationEnvironmentRepository appEnvRepository;
    private final AuditService auditService;

    public AgentService(
            AgentInstanceRepository agentInstanceRepository,
            AgentConfigurationRepository agentConfigurationRepository,
            ApplicationService applicationService,
            EnvironmentService environmentService,
            EnvironmentRepository environmentRepository,
            ApplicationEnvironmentRepository appEnvRepository,
            AuditService auditService) {
        this.agentInstanceRepository = agentInstanceRepository;
        this.agentConfigurationRepository = agentConfigurationRepository;
        this.applicationService = applicationService;
        this.environmentService = environmentService;
        this.environmentRepository = environmentRepository;
        this.appEnvRepository = appEnvRepository;
        this.auditService = auditService;
    }

    @Transactional
    public void recordHeartbeat(ApiKeyPrincipal principal, AgentHeartbeatRequest req) {
        ApplicationEntity app = applicationService.requireApp(principal.tenantId(), principal.applicationId());
        if (!app.getServiceName().equals(req.serviceName())) {
            throw new ForbiddenScopeException("SCOPE_MISMATCH",
                    "API key is not authorized for serviceName: " + req.serviceName());
        }

        EnvironmentEntity env = environmentService.getOrCreate(principal.tenantId(), req.environment());
        if (principal.environmentId() != null && !principal.environmentId().equals(env.getId())) {
            throw new ForbiddenScopeException("SCOPE_MISMATCH",
                    "API key is not authorized for environment: " + req.environment());
        }

        if (!appEnvRepository.existsByApplicationIdAndEnvironmentId(app.getId(), env.getId())) {
            appEnvRepository.save(new ApplicationEnvironmentEntity(app.getId(), env.getId()));
        }

        agentInstanceRepository.upsertHeartbeat(
                app.getId(),
                env.getId(),
                req.instanceId(),
                req.hostName(),
                req.agentVersion(),
                req.runtimeVersion(),
                Instant.now()
        );
    }

    public List<AgentInstanceResponse> listAgents(UUID tenantId, UUID appId, String environmentFilter) {
        applicationService.requireApp(tenantId, appId);
        Map<UUID, String> envNames = new HashMap<>();
        environmentRepository.findAllByTenantIdOrderByNameAsc(tenantId)
                .forEach(e -> envNames.put(e.getId(), e.getName()));

        List<AgentInstanceEntity> instances;
        if (environmentFilter != null && !environmentFilter.isBlank()) {
            EnvironmentEntity env = environmentService.requireByName(tenantId, environmentFilter);
            instances = agentInstanceRepository.findAllByApplicationIdAndEnvironmentIdOrderByLastHeartbeatAtDesc(appId, env.getId());
        } else {
            instances = agentInstanceRepository.findAllByApplicationIdOrderByLastHeartbeatAtDesc(appId);
        }

        Instant now = Instant.now();
        return instances.stream()
                .map(i -> new AgentInstanceResponse(
                        i.getId(),
                        i.getInstanceId(),
                        envNames.getOrDefault(i.getEnvironmentId(), "unknown"),
                        i.getHostName(),
                        i.getAgentVersion(),
                        i.getRuntimeVersion(),
                        computeStatus(i.getLastHeartbeatAt(), now),
                        i.getLastHeartbeatAt(),
                        i.getRegisteredAt()
                ))
                .toList();
    }

    public AgentConfigResponse getConfigForAgent(ApiKeyPrincipal principal, String serviceName, String environmentName) {
        ApplicationEntity app = applicationService.requireApp(principal.tenantId(), principal.applicationId());
        if (!app.getServiceName().equals(serviceName)) {
            throw new ForbiddenScopeException("SCOPE_MISMATCH",
                    "API key is not authorized for serviceName: " + serviceName);
        }
        EnvironmentEntity env = environmentService.requireByName(principal.tenantId(), environmentName);
        if (principal.environmentId() != null && !principal.environmentId().equals(env.getId())) {
            throw new ForbiddenScopeException("SCOPE_MISMATCH",
                    "API key is not authorized for environment: " + environmentName);
        }
        return loadOrDefaultConfig(app.getId(), env.getId());
    }

    public AgentConfigResponse getConfigForAdmin(UUID tenantId, UUID appId, String environmentName) {
        ApplicationEntity app = applicationService.requireApp(tenantId, appId);
        EnvironmentEntity env = environmentService.requireByName(tenantId, environmentName);
        return loadOrDefaultConfig(app.getId(), env.getId());
    }

    @Transactional
    public AgentConfigResponse updateConfig(
            UUID tenantId, UUID appId, String environmentName, UpdateAgentConfigRequest req, String actor) {
        ApplicationEntity app = applicationService.requireApp(tenantId, appId);
        EnvironmentEntity env = environmentService.getOrCreate(tenantId, environmentName);
        List<String> rules = req.urlNormalizationRules() != null ? req.urlNormalizationRules() : List.of();

        Map<String, Object> json = new LinkedHashMap<>();
        json.put("samplingRate", req.samplingRate());
        json.put("slowRequestThresholdMs", req.slowRequestThresholdMs());
        json.put("captureSqlParameters", req.captureSqlParameters());
        json.put("urlNormalizationRules", rules);

        String etagSource = app.getId() + ":" + env.getId() + ":" + json + ":" + Instant.now().toEpochMilli();
        String newEtag = ApiKeyService.sha256Hex(etagSource).substring(0, 16);

        AgentConfigurationEntity entity = agentConfigurationRepository
                .findByApplicationIdAndEnvironmentId(app.getId(), env.getId())
                .orElseGet(() -> {
                    AgentConfigurationEntity c = new AgentConfigurationEntity();
                    c.setApplicationId(app.getId());
                    c.setEnvironmentId(env.getId());
                    return c;
                });

        entity.setConfigJson(json);
        entity.setVersionEtag(newEtag);
        entity.setUpdatedAt(Instant.now());
        agentConfigurationRepository.save(entity);

        auditService.record(tenantId, "AGENT_CONFIG_UPDATED", "AGENT_CONFIG", entity.getId(), actor,
                Map.of("applicationId", app.getId().toString(), "environment", env.getName(), "etag", newEtag));

        return new AgentConfigResponse(
                newEtag,
                req.samplingRate(),
                req.slowRequestThresholdMs(),
                req.captureSqlParameters(),
                rules
        );
    }

    @SuppressWarnings("unchecked")
    private AgentConfigResponse loadOrDefaultConfig(UUID appId, UUID envId) {
        return agentConfigurationRepository.findByApplicationIdAndEnvironmentId(appId, envId)
                .map(c -> {
                    Map<String, Object> m = c.getConfigJson();
                    double sampling = m.get("samplingRate") instanceof Number n ? n.doubleValue() : 1.0;
                    int slowMs = m.get("slowRequestThresholdMs") instanceof Number n ? n.intValue() : 500;
                    boolean captureSql = m.get("captureSqlParameters") instanceof Boolean b && b;
                    List<String> rules = m.get("urlNormalizationRules") instanceof List<?> l
                            ? l.stream().map(Object::toString).toList()
                            : List.of();
                    return new AgentConfigResponse(c.getVersionEtag(), sampling, slowMs, captureSql, rules);
                })
                .orElseGet(() -> new AgentConfigResponse(
                        ApiKeyService.sha256Hex(appId + ":" + envId + ":default").substring(0, 16),
                        1.0,
                        500,
                        false,
                        List.of()
                ));
    }

    public static String computeStatus(Instant lastHeartbeatAt, Instant now) {
        Duration age = Duration.between(lastHeartbeatAt, now);
        if (age.compareTo(ONLINE_THRESHOLD) <= 0) {
            return "ONLINE";
        }
        if (age.compareTo(STALE_THRESHOLD) <= 0) {
            return "STALE";
        }
        return "OFFLINE";
    }
}
