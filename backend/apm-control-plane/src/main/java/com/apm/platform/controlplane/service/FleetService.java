package com.apm.platform.controlplane.service;

import com.apm.platform.controlplane.api.dto.FleetDtos.*;
import com.apm.platform.controlplane.domain.AgentInstanceEntity;
import com.apm.platform.controlplane.domain.ApplicationEntity;
import com.apm.platform.controlplane.domain.EnvironmentEntity;
import com.apm.platform.controlplane.domain.FleetAgentEntity;
import com.apm.platform.controlplane.repository.AgentConfigurationRepository;
import com.apm.platform.controlplane.repository.AgentInstanceRepository;
import com.apm.platform.controlplane.repository.ApplicationRepository;
import com.apm.platform.controlplane.repository.EnvironmentRepository;
import com.apm.platform.controlplane.repository.FleetAgentRepository;
import com.apm.platform.controlplane.security.ApiKeyPrincipal;
import com.apm.platform.shared.exception.ResourceNotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.regex.Pattern;

@Service
public class FleetService {

    private static final Duration ONLINE_THRESHOLD = Duration.ofSeconds(90);
    private static final Duration STALE_THRESHOLD = Duration.ofMinutes(5);
    private static final Set<String> VALID_AGENT_TYPES = Set.of("OTEL_COLLECTOR", "OTEL_SUPERVISOR", "OBI_SIDECAR");
    private static final Set<String> VALID_CONN_STATUS = Set.of("CONNECTED", "STALE", "OFFLINE");
    private static final Set<String> VALID_CONFIG_STATUS = Set.of("UNSET", "APPLYING", "APPLIED", "FAILED");
    private static final Pattern SECRET_LINE_PATTERN = Pattern.compile(
            "(?im)^(\\s*(?:password|secret|token|api[_-]?key|x-apm-api-key|authorization|private[_-]?key|client[_-]?secret)\\s*[:=]\\s*)(.+)$");

    private final FleetAgentRepository fleetAgentRepository;
    private final AgentInstanceRepository agentInstanceRepository;
    private final AgentConfigurationRepository agentConfigurationRepository;
    private final ApplicationRepository applicationRepository;
    private final EnvironmentRepository environmentRepository;
    private final ApiKeyService apiKeyService;
    private final AuditService auditService;

    public FleetService(
            FleetAgentRepository fleetAgentRepository,
            AgentInstanceRepository agentInstanceRepository,
            AgentConfigurationRepository agentConfigurationRepository,
            ApplicationRepository applicationRepository,
            EnvironmentRepository environmentRepository,
            ApiKeyService apiKeyService,
            AuditService auditService) {
        this.fleetAgentRepository = fleetAgentRepository;
        this.agentInstanceRepository = agentInstanceRepository;
        this.agentConfigurationRepository = agentConfigurationRepository;
        this.applicationRepository = applicationRepository;
        this.environmentRepository = environmentRepository;
        this.apiKeyService = apiKeyService;
        this.auditService = auditService;
    }

    public Optional<OpampAuthenticateResponse> authenticateOpampAgent(String apiKey) {
        if (apiKey == null || apiKey.isBlank()) {
            return Optional.empty();
        }
        Optional<ApiKeyPrincipal> principalOpt = apiKeyService.authenticateCachedForOtlp(apiKey);
        if (principalOpt.isEmpty()) {
            return Optional.empty();
        }
        ApiKeyPrincipal p = principalOpt.get();
        String serviceName = applicationRepository.findByIdAndTenantId(p.applicationId(), p.tenantId())
                .map(ApplicationEntity::getServiceName)
                .orElse(null);
        String envName = null;
        if (p.environmentId() != null) {
            envName = environmentRepository.findById(p.environmentId())
                    .map(EnvironmentEntity::getName)
                    .orElse(null);
        }
        return Optional.of(new OpampAuthenticateResponse(
                p.tenantId(),
                p.applicationId(),
                p.environmentId(),
                envName,
                serviceName
        ));
    }

    @Transactional
    public OpampDesiredConfigResponse upsertOpampReport(OpampStatusReportRequest req) {
        String agentType = normalizeEnum(req.agentType(), VALID_AGENT_TYPES, "OTEL_COLLECTOR");
        String connStatus = normalizeEnum(req.connectionStatus(), VALID_CONN_STATUS, "CONNECTED");
        String cfgStatus = normalizeEnum(req.configStatus(), VALID_CONFIG_STATUS, null);

        Optional<FleetAgentEntity> existingOpt = fleetAgentRepository
                .findByTenantIdAndInstanceUid(req.tenantId(), req.instanceUid());
        boolean isNew = existingOpt.isEmpty();
        String previousCfgStatus = existingOpt.map(FleetAgentEntity::getConfigStatus).orElse("UNSET");

        FleetAgentEntity entity = existingOpt.orElseGet(() -> {
            FleetAgentEntity created = new FleetAgentEntity();
            created.setTenantId(req.tenantId());
            created.setInstanceUid(req.instanceUid());
            created.setProtocol("OPAMP");
            return created;
        });

        if (req.applicationId() != null && entity.getApplicationId() == null) {
            entity.setApplicationId(req.applicationId());
        }
        if (req.environmentId() != null && entity.getEnvironmentId() == null) {
            entity.setEnvironmentId(req.environmentId());
        }
        entity.setAgentType(agentType);
        entity.setAgentName(req.agentName());
        if (req.serviceIdentity() != null && !req.serviceIdentity().isBlank()) {
            entity.setServiceIdentity(req.serviceIdentity());
        }
        if (req.agentVersion() != null && !req.agentVersion().isBlank()) {
            entity.setAgentVersion(req.agentVersion());
        }
        if (req.runtimePlatform() != null && !req.runtimePlatform().isBlank()) {
            entity.setRuntimePlatform(req.runtimePlatform());
        }
        if (req.hostName() != null && !req.hostName().isBlank()) {
            entity.setHostName(req.hostName());
        }
        entity.setConnectionStatus(connStatus);
        entity.setLastSeenAt(Instant.now());
        if (req.capabilities() != null) {
            entity.setCapabilities(new LinkedHashMap<>(req.capabilities()));
        }
        if (req.healthStatus() != null && !req.healthStatus().isBlank()) {
            entity.setHealthStatus(req.healthStatus().toUpperCase(Locale.ROOT));
        }
        if (req.healthDetail() != null) {
            entity.setHealthDetail(req.healthDetail());
        }
        if (req.effectiveConfigYaml() != null) {
            entity.setEffectiveConfigYaml(redactSensitiveYaml(req.effectiveConfigYaml()));
        }
        if (req.effectiveConfigHash() != null && !req.effectiveConfigHash().isBlank() && !"FAILED".equals(cfgStatus)) {
            entity.setEffectiveConfigHash(req.effectiveConfigHash());
        }
        if (cfgStatus != null) {
            entity.setConfigStatus(cfgStatus);
            if ("APPLIED".equals(cfgStatus)) {
                entity.setLastConfigError(null);
            } else if ("FAILED".equals(cfgStatus) && req.lastConfigError() != null) {
                entity.setLastConfigError(truncate(req.lastConfigError(), 2000));
            }
        } else if (req.lastConfigError() != null && !req.lastConfigError().isBlank()) {
            entity.setLastConfigError(truncate(req.lastConfigError(), 2000));
        }
        entity.setUpdatedAt(Instant.now());

        FleetAgentEntity saved = fleetAgentRepository.save(entity);

        if (isNew) {
            auditService.record(
                    req.tenantId(),
                    "OPAMP_AGENT_REGISTERED",
                    "FLEET_AGENT",
                    saved.getId(),
                    "opamp-gateway",
                    Map.of(
                            "instanceUid", saved.getInstanceUid(),
                            "agentType", saved.getAgentType(),
                            "agentName", saved.getAgentName()
                    )
            );
        } else if ("FAILED".equals(saved.getConfigStatus()) && !"FAILED".equals(previousCfgStatus)) {
            auditService.record(
                    req.tenantId(),
                    "OPAMP_AGENT_CONFIG_FAILED",
                    "FLEET_AGENT",
                    saved.getId(),
                    "opamp-gateway",
                    AuditService.OUTCOME_FAILURE,
                    Map.of(
                            "instanceUid", saved.getInstanceUid(),
                            "desiredConfigHash", String.valueOf(saved.getDesiredConfigHash()),
                            "error", truncate(saved.getLastConfigError(), 300)
                    )
            );
        } else if ("APPLIED".equals(saved.getConfigStatus()) && !"APPLIED".equals(previousCfgStatus)) {
            auditService.record(
                    req.tenantId(),
                    "OPAMP_AGENT_CONFIG_APPLIED",
                    "FLEET_AGENT",
                    saved.getId(),
                    "opamp-gateway",
                    Map.of(
                            "instanceUid", saved.getInstanceUid(),
                            "effectiveConfigHash", String.valueOf(saved.getEffectiveConfigHash())
                    )
            );
        }

        return toDesiredConfigResponse(saved);
    }

    public OpampDesiredConfigResponse getDesiredConfigForInternal(UUID tenantId, String instanceUid) {
        FleetAgentEntity entity = fleetAgentRepository.findByTenantIdAndInstanceUid(tenantId, instanceUid)
                .orElseThrow(() -> new ResourceNotFoundException("FLEET_AGENT_NOT_FOUND", "OpAMP agent not found: " + instanceUid));
        return toDesiredConfigResponse(entity);
    }

    public UnifiedFleetInventoryResponse listUnifiedFleet(
            UUID tenantId, String search, String agentTypeFilter, String statusFilter) {
        List<ApplicationEntity> apps = applicationRepository.findAllByTenantIdOrderByCreatedAtDesc(tenantId);
        Map<UUID, ApplicationEntity> appById = new HashMap<>();
        for (ApplicationEntity app : apps) {
            appById.put(app.getId(), app);
        }
        Map<UUID, String> envById = new HashMap<>();
        environmentRepository.findAllByTenantIdOrderByNameAsc(tenantId)
                .forEach(e -> envById.put(e.getId(), e.getName()));

        Instant now = Instant.now();
        List<UnifiedFleetAgentItem> all = new ArrayList<>();

        // 1. Existing Java Agents (HTTP_ETAG)
        for (ApplicationEntity app : apps) {
            List<AgentInstanceEntity> javaAgents = agentInstanceRepository
                    .findAllByApplicationIdOrderByLastHeartbeatAtDesc(app.getId());
            for (AgentInstanceEntity ja : javaAgents) {
                String status = computeJavaStatus(ja.getLastHeartbeatAt(), now);
                String envName = envById.getOrDefault(ja.getEnvironmentId(), "unknown");
                String etag = agentConfigurationRepository
                        .findByApplicationIdAndEnvironmentId(app.getId(), ja.getEnvironmentId())
                        .map(c -> c.getVersionEtag())
                        .orElse("default");
                all.add(new UnifiedFleetAgentItem(
                        ja.getId(),
                        ja.getInstanceId(),
                        app.getName() + " (" + ja.getInstanceId() + ")",
                        "JAVA_AGENT",
                        "HTTP_ETAG",
                        app.getId(),
                        app.getName(),
                        app.getServiceName(),
                        envName,
                        ja.getHostName(),
                        ja.getAgentVersion(),
                        ja.getRuntimeVersion(),
                        status,
                        "ONLINE".equals(status) ? "HEALTHY" : status,
                        "APPLIED",
                        etag,
                        etag,
                        null,
                        ja.getLastHeartbeatAt(),
                        ja.getRegisteredAt()
                ));
            }
        }

        // 2. OpAMP Agents
        for (FleetAgentEntity oa : fleetAgentRepository.findAllByTenantIdOrderByLastSeenAtDesc(tenantId)) {
            ApplicationEntity app = oa.getApplicationId() != null ? appById.get(oa.getApplicationId()) : null;
            String envName = oa.getEnvironmentId() != null ? envById.getOrDefault(oa.getEnvironmentId(), "default") : "default";
            String connStatus = effectiveOpampConnectionStatus(oa, now);
            all.add(new UnifiedFleetAgentItem(
                    oa.getId(),
                    oa.getInstanceUid(),
                    oa.getAgentName(),
                    oa.getAgentType(),
                    oa.getProtocol(),
                    oa.getApplicationId(),
                    app != null ? app.getName() : null,
                    oa.getServiceIdentity(),
                    envName,
                    oa.getHostName(),
                    oa.getAgentVersion(),
                    oa.getRuntimePlatform(),
                    connStatus,
                    oa.getHealthStatus(),
                    oa.getConfigStatus(),
                    oa.getDesiredConfigHash(),
                    oa.getEffectiveConfigHash(),
                    oa.getLastConfigError(),
                    oa.getLastSeenAt(),
                    oa.getRegisteredAt()
            ));
        }

        all.sort(Comparator.comparing(UnifiedFleetAgentItem::lastSeenAt, Comparator.nullsLast(Comparator.reverseOrder())));

        int online = 0;
        int stale = 0;
        int offline = 0;
        int configFailures = 0;
        Map<String, Integer> byType = new LinkedHashMap<>();
        Map<String, Integer> byProtocol = new LinkedHashMap<>();

        for (UnifiedFleetAgentItem item : all) {
            if ("ONLINE".equals(item.connectionStatus()) || "CONNECTED".equals(item.connectionStatus())) {
                online++;
            } else if ("STALE".equals(item.connectionStatus())) {
                stale++;
            } else {
                offline++;
            }
            if ("FAILED".equals(item.configStatus())) {
                configFailures++;
            }
            byType.merge(item.agentType(), 1, Integer::sum);
            byProtocol.merge(item.protocol(), 1, Integer::sum);
        }

        String q = search != null ? search.trim().toLowerCase(Locale.ROOT) : "";
        String typeFilter = agentTypeFilter != null ? agentTypeFilter.trim().toUpperCase(Locale.ROOT) : "";
        String stFilter = statusFilter != null ? statusFilter.trim().toUpperCase(Locale.ROOT) : "";

        List<UnifiedFleetAgentItem> filtered = all.stream()
                .filter(i -> typeFilter.isEmpty() || "ALL".equals(typeFilter) || typeFilter.equals(i.agentType()))
                .filter(i -> stFilter.isEmpty() || "ALL".equals(stFilter) || stFilter.equals(i.connectionStatus()))
                .filter(i -> q.isEmpty()
                        || containsIgnoreCase(i.agentName(), q)
                        || containsIgnoreCase(i.instanceUid(), q)
                        || containsIgnoreCase(i.serviceIdentity(), q)
                        || containsIgnoreCase(i.hostName(), q)
                        || containsIgnoreCase(i.applicationName(), q))
                .toList();

        return new UnifiedFleetInventoryResponse(
                new FleetOverviewResponse(all.size(), online, stale, offline, configFailures, byType, byProtocol),
                filtered
        );
    }

    public UnifiedFleetAgentDetail getAgentDetail(UUID tenantId, UUID id) {
        Optional<FleetAgentEntity> opampOpt = fleetAgentRepository.findByTenantIdAndId(tenantId, id);
        if (opampOpt.isPresent()) {
            FleetAgentEntity oa = opampOpt.get();
            String appName = oa.getApplicationId() != null
                    ? applicationRepository.findByIdAndTenantId(oa.getApplicationId(), tenantId)
                            .map(ApplicationEntity::getName).orElse(null)
                    : null;
            String envName = oa.getEnvironmentId() != null
                    ? environmentRepository.findById(oa.getEnvironmentId()).map(EnvironmentEntity::getName).orElse("default")
                    : "default";
            return new UnifiedFleetAgentDetail(
                    oa.getId(),
                    oa.getInstanceUid(),
                    oa.getAgentName(),
                    oa.getAgentType(),
                    oa.getProtocol(),
                    oa.getApplicationId(),
                    appName,
                    oa.getServiceIdentity(),
                    envName,
                    oa.getHostName(),
                    oa.getAgentVersion(),
                    oa.getRuntimePlatform(),
                    effectiveOpampConnectionStatus(oa, Instant.now()),
                    oa.getHealthStatus(),
                    oa.getHealthDetail(),
                    oa.getCapabilities(),
                    redactSensitiveYaml(oa.getDesiredConfigYaml()),
                    oa.getDesiredConfigHash(),
                    redactSensitiveYaml(oa.getEffectiveConfigYaml()),
                    oa.getEffectiveConfigHash(),
                    oa.getConfigStatus(),
                    oa.getLastConfigError(),
                    oa.getLastSeenAt(),
                    oa.getRegisteredAt(),
                    oa.getUpdatedAt()
            );
        }

        AgentInstanceEntity ja = agentInstanceRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("FLEET_AGENT_NOT_FOUND", "Fleet agent not found: " + id));
        ApplicationEntity app = applicationRepository.findByIdAndTenantId(ja.getApplicationId(), tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("FLEET_AGENT_NOT_FOUND", "Fleet agent not found: " + id));
        String envName = environmentRepository.findById(ja.getEnvironmentId())
                .map(EnvironmentEntity::getName).orElse("unknown");
        var cfgOpt = agentConfigurationRepository.findByApplicationIdAndEnvironmentId(app.getId(), ja.getEnvironmentId());
        String etag = cfgOpt.map(c -> c.getVersionEtag()).orElse("default");
        String status = computeJavaStatus(ja.getLastHeartbeatAt(), Instant.now());

        return new UnifiedFleetAgentDetail(
                ja.getId(),
                ja.getInstanceId(),
                app.getName() + " (" + ja.getInstanceId() + ")",
                "JAVA_AGENT",
                "HTTP_ETAG",
                app.getId(),
                app.getName(),
                app.getServiceName(),
                envName,
                ja.getHostName(),
                ja.getAgentVersion(),
                ja.getRuntimeVersion(),
                status,
                "ONLINE".equals(status) ? "HEALTHY" : status,
                "HTTP heartbeat / ETag dynamic polling",
                Map.of("acceptsRemoteConfig", true, "reportsHeartbeat", true, "protocol", "HTTP_ETAG"),
                null,
                etag,
                null,
                etag,
                "APPLIED",
                null,
                ja.getLastHeartbeatAt(),
                ja.getRegisteredAt(),
                ja.getLastHeartbeatAt()
        );
    }

    @Transactional
    public UnifiedFleetAgentDetail updateDesiredConfig(
            UUID tenantId, UUID id, UpdateFleetConfigRequest req, String actor) {
        FleetAgentEntity oa = fleetAgentRepository.findByTenantIdAndId(tenantId, id)
                .orElseThrow(() -> new ResourceNotFoundException("FLEET_AGENT_NOT_FOUND", "OpAMP agent not found: " + id));
        String yaml = req.configYaml().trim();
        if (yaml.isEmpty()) {
            throw new IllegalArgumentException("Configuration YAML must not be empty");
        }
        String hash = ApiKeyService.sha256Hex(yaml);
        oa.setDesiredConfigYaml(yaml);
        oa.setDesiredConfigHash(hash);
        oa.setConfigStatus("APPLYING");
        oa.setLastConfigError(null);
        oa.setUpdatedAt(Instant.now());
        fleetAgentRepository.save(oa);

        auditService.record(
                tenantId,
                "OPAMP_AGENT_CONFIG_UPDATED",
                "FLEET_AGENT",
                oa.getId(),
                actor,
                Map.of(
                        "instanceUid", oa.getInstanceUid(),
                        "desiredConfigHash", hash,
                        "configLength", yaml.length()
                )
        );
        return getAgentDetail(tenantId, id);
    }

    static String redactSensitiveYaml(String yaml) {
        if (yaml == null || yaml.isBlank()) {
            return yaml;
        }
        return SECRET_LINE_PATTERN.matcher(yaml).replaceAll("$1[REDACTED]");
    }

    private static OpampDesiredConfigResponse toDesiredConfigResponse(FleetAgentEntity entity) {
        return new OpampDesiredConfigResponse(
                entity.getId(),
                entity.getTenantId(),
                entity.getInstanceUid(),
                entity.getDesiredConfigYaml(),
                entity.getDesiredConfigHash(),
                entity.getConfigStatus()
        );
    }

    private static String effectiveOpampConnectionStatus(FleetAgentEntity oa, Instant now) {
        if ("OFFLINE".equals(oa.getConnectionStatus())) {
            return "OFFLINE";
        }
        Duration age = Duration.between(oa.getLastSeenAt(), now);
        if (age.compareTo(STALE_THRESHOLD) > 0) {
            return "OFFLINE";
        }
        if (age.compareTo(ONLINE_THRESHOLD) > 0) {
            return "STALE";
        }
        return oa.getConnectionStatus();
    }

    private static String computeJavaStatus(Instant lastHeartbeatAt, Instant now) {
        Duration age = Duration.between(lastHeartbeatAt, now);
        if (age.compareTo(ONLINE_THRESHOLD) <= 0) {
            return "ONLINE";
        }
        if (age.compareTo(STALE_THRESHOLD) <= 0) {
            return "STALE";
        }
        return "OFFLINE";
    }

    private static String normalizeEnum(String raw, Set<String> allowed, String defaultVal) {
        if (raw == null || raw.isBlank()) {
            return defaultVal;
        }
        String upper = raw.trim().toUpperCase(Locale.ROOT);
        if (!allowed.contains(upper)) {
            throw new IllegalArgumentException("Unsupported value: " + raw);
        }
        return upper;
    }

    private static boolean containsIgnoreCase(String value, String q) {
        return value != null && value.toLowerCase(Locale.ROOT).contains(q);
    }

    private static String truncate(String s, int max) {
        if (s == null || s.length() <= max) {
            return s;
        }
        return s.substring(0, max);
    }
}
