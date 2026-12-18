package com.apm.platform.controlplane.service;

import com.apm.platform.controlplane.api.dto.ApplicationDtos.CreateEnvironmentRequest;
import com.apm.platform.controlplane.api.dto.ApplicationDtos.EnvironmentResponse;
import com.apm.platform.controlplane.domain.EnvironmentEntity;
import com.apm.platform.controlplane.repository.EnvironmentRepository;
import com.apm.platform.shared.exception.ConflictException;
import com.apm.platform.shared.exception.ResourceNotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
public class EnvironmentService {

    private final EnvironmentRepository environmentRepository;
    private final AuditService auditService;

    public EnvironmentService(EnvironmentRepository environmentRepository, AuditService auditService) {
        this.environmentRepository = environmentRepository;
        this.auditService = auditService;
    }

    public List<EnvironmentResponse> listEnvironments(UUID tenantId) {
        return environmentRepository.findAllByTenantIdOrderByNameAsc(tenantId).stream()
                .map(e -> new EnvironmentResponse(e.getId(), e.getName(), e.getCreatedAt()))
                .toList();
    }

    @Transactional
    public EnvironmentResponse createEnvironment(UUID tenantId, CreateEnvironmentRequest req, String actor) {
        if (environmentRepository.findByTenantIdAndName(tenantId, req.name()).isPresent()) {
            throw new ConflictException("DUPLICATE_ENVIRONMENT", "Environment already exists: " + req.name());
        }
        EnvironmentEntity entity = new EnvironmentEntity();
        entity.setTenantId(tenantId);
        entity.setName(req.name());
        EnvironmentEntity saved = environmentRepository.save(entity);
        auditService.record(tenantId, "ENVIRONMENT_CREATED", "ENVIRONMENT", saved.getId(), actor,
                Map.of("name", saved.getName()));
        return new EnvironmentResponse(saved.getId(), saved.getName(), saved.getCreatedAt());
    }

    @Transactional
    public EnvironmentEntity getOrCreate(UUID tenantId, String name) {
        String resolved = (name == null || name.isBlank()) ? "default" : name;
        return environmentRepository.findByTenantIdAndName(tenantId, resolved)
                .orElseGet(() -> {
                    EnvironmentEntity e = new EnvironmentEntity();
                    e.setTenantId(tenantId);
                    e.setName(resolved);
                    return environmentRepository.save(e);
                });
    }

    public EnvironmentEntity requireByName(UUID tenantId, String name) {
        return environmentRepository.findByTenantIdAndName(tenantId, name)
                .orElseThrow(() -> new ResourceNotFoundException("ENVIRONMENT_NOT_FOUND", "Environment not found: " + name));
    }
}
