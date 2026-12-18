package com.apm.platform.controlplane.service;

import com.apm.platform.controlplane.api.dto.ApplicationDtos.*;
import com.apm.platform.controlplane.domain.*;
import com.apm.platform.controlplane.repository.*;
import com.apm.platform.shared.exception.ConflictException;
import com.apm.platform.shared.exception.ResourceNotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.*;

@Service
public class ApplicationService {

    private final ApplicationRepository applicationRepository;
    private final ApplicationEnvironmentRepository appEnvRepository;
    private final EnvironmentRepository environmentRepository;
    private final EnvironmentService environmentService;
    private final AuditService auditService;

    public ApplicationService(
            ApplicationRepository applicationRepository,
            ApplicationEnvironmentRepository appEnvRepository,
            EnvironmentRepository environmentRepository,
            EnvironmentService environmentService,
            AuditService auditService) {
        this.applicationRepository = applicationRepository;
        this.appEnvRepository = appEnvRepository;
        this.environmentRepository = environmentRepository;
        this.environmentService = environmentService;
        this.auditService = auditService;
    }

    @Transactional
    public ApplicationResponse register(UUID tenantId, RegisterApplicationRequest req, String actor) {
        if (applicationRepository.existsByTenantIdAndServiceName(tenantId, req.serviceName())) {
            throw new ConflictException("DUPLICATE_SERVICE_NAME",
                    "Application with serviceName '" + req.serviceName() + "' already exists");
        }
        ApplicationEntity app = new ApplicationEntity();
        app.setTenantId(tenantId);
        app.setName(req.name());
        app.setServiceName(req.serviceName());
        app.setLanguage(req.language());
        app.setDescription(req.description());
        app.setStatus(ApplicationStatus.ACTIVE);
        ApplicationEntity saved = applicationRepository.save(app);

        EnvironmentEntity env = environmentService.getOrCreate(tenantId, req.environment());
        appEnvRepository.save(new ApplicationEnvironmentEntity(saved.getId(), env.getId()));

        auditService.record(tenantId, "APPLICATION_REGISTERED", "APPLICATION", saved.getId(), actor,
                Map.of("serviceName", saved.getServiceName(), "environment", env.getName()));

        return toResponse(saved);
    }

    public List<ApplicationResponse> list(UUID tenantId, String environmentFilter, boolean includeArchived) {
        List<ApplicationEntity> apps = includeArchived
                ? applicationRepository.findAllByTenantIdOrderByCreatedAtDesc(tenantId)
                : applicationRepository.findAllByTenantIdAndStatusOrderByCreatedAtDesc(tenantId, ApplicationStatus.ACTIVE);

        if (environmentFilter != null && !environmentFilter.isBlank()) {
            Optional<EnvironmentEntity> envOpt = environmentRepository.findByTenantIdAndName(tenantId, environmentFilter);
            if (envOpt.isEmpty()) {
                return List.of();
            }
            Set<UUID> appIdsInEnv = new HashSet<>();
            appEnvRepository.findAllByEnvironmentId(envOpt.get().getId())
                    .forEach(ae -> appIdsInEnv.add(ae.getApplicationId()));
            apps = apps.stream().filter(a -> appIdsInEnv.contains(a.getId())).toList();
        }
        return apps.stream().map(this::toResponse).toList();
    }

    public ApplicationResponse get(UUID tenantId, UUID appId) {
        return toResponse(requireApp(tenantId, appId));
    }

    @Transactional
    public ApplicationResponse update(UUID tenantId, UUID appId, UpdateApplicationRequest req, String actor) {
        ApplicationEntity app = requireApp(tenantId, appId);
        if (req.name() != null && !req.name().isBlank()) {
            app.setName(req.name());
        }
        if (req.description() != null) {
            app.setDescription(req.description());
        }
        app.setUpdatedAt(Instant.now());
        ApplicationEntity saved = applicationRepository.save(app);
        auditService.record(tenantId, "APPLICATION_UPDATED", "APPLICATION", saved.getId(), actor,
                Map.of("name", saved.getName()));
        return toResponse(saved);
    }

    @Transactional
    public void archive(UUID tenantId, UUID appId, String actor) {
        ApplicationEntity app = requireApp(tenantId, appId);
        app.setStatus(ApplicationStatus.ARCHIVED);
        app.setUpdatedAt(Instant.now());
        applicationRepository.save(app);
        auditService.record(tenantId, "APPLICATION_ARCHIVED", "APPLICATION", app.getId(), actor,
                Map.of("serviceName", app.getServiceName()));
    }

    @Transactional
    public ApplicationResponse associateEnvironment(UUID tenantId, UUID appId, String environmentName, String actor) {
        ApplicationEntity app = requireApp(tenantId, appId);
        EnvironmentEntity env = environmentService.getOrCreate(tenantId, environmentName);
        if (!appEnvRepository.existsByApplicationIdAndEnvironmentId(app.getId(), env.getId())) {
            appEnvRepository.save(new ApplicationEnvironmentEntity(app.getId(), env.getId()));
            auditService.record(tenantId, "APPLICATION_ENVIRONMENT_ASSOCIATED", "APPLICATION", app.getId(), actor,
                    Map.of("environment", env.getName()));
        }
        return toResponse(app);
    }

    public ApplicationEntity requireApp(UUID tenantId, UUID appId) {
        return applicationRepository.findByIdAndTenantId(appId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("APPLICATION_NOT_FOUND",
                        "Application not found: " + appId));
    }

    private ApplicationResponse toResponse(ApplicationEntity app) {
        List<UUID> envIds = appEnvRepository.findAllByApplicationId(app.getId()).stream()
                .map(ApplicationEnvironmentEntity::getEnvironmentId)
                .toList();
        List<String> envNames = environmentRepository.findAllById(envIds).stream()
                .map(EnvironmentEntity::getName)
                .sorted()
                .toList();
        return new ApplicationResponse(
                app.getId(),
                app.getTenantId(),
                app.getName(),
                app.getServiceName(),
                app.getLanguage(),
                app.getDescription(),
                app.getStatus().name(),
                envNames,
                app.getCreatedAt(),
                app.getUpdatedAt()
        );
    }
}
