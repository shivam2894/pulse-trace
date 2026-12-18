package com.apm.platform.controlplane.service;

import com.apm.platform.controlplane.api.dto.DashboardDtos.*;
import com.apm.platform.controlplane.domain.DashboardEntity;
import com.apm.platform.controlplane.repository.DashboardRepository;
import com.apm.platform.shared.exception.ForbiddenScopeException;
import com.apm.platform.shared.exception.ResourceNotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
public class DashboardService {

    private final DashboardRepository dashboardRepository;
    private final AuditService auditService;

    public DashboardService(DashboardRepository dashboardRepository, AuditService auditService) {
        this.dashboardRepository = dashboardRepository;
        this.auditService = auditService;
    }

    @Transactional(readOnly = true)
    public List<DashboardSummaryDto> list(UUID tenantId, String actor) {
        String user = normalizeActor(actor);
        return dashboardRepository.findVisibleByTenant(tenantId, user).stream()
                .map(this::toSummary)
                .toList();
    }

    @Transactional(readOnly = true)
    public DashboardDto get(UUID tenantId, UUID id, String actor) {
        DashboardEntity entity = findAndAuthorize(tenantId, id, actor, false);
        return toDto(entity);
    }

    @Transactional
    public DashboardDto create(UUID tenantId, CreateDashboardRequest req, String actor) {
        String user = normalizeActor(actor);
        DashboardEntity entity = new DashboardEntity();
        entity.setTenantId(tenantId);
        entity.setName(req.name().trim());
        entity.setDescription(req.description() != null ? req.description().trim() : null);
        entity.setOwnerUsername(user);
        entity.setVisibility(req.visibility() != null ? req.visibility() : "TENANT");
        entity.setSchemaVersion(1);
        entity.setConfigJson(normalizeConfig(req.config()));
        entity.setCreatedAt(Instant.now());
        entity.setUpdatedAt(Instant.now());

        DashboardEntity saved = dashboardRepository.save(entity);
        auditService.record(tenantId, "DASHBOARD_CREATED", "DASHBOARD", saved.getId(), user,
                Map.of("name", saved.getName(), "visibility", saved.getVisibility()));
        return toDto(saved);
    }

    @Transactional
    public DashboardDto update(UUID tenantId, UUID id, UpdateDashboardRequest req, String actor) {
        DashboardEntity entity = findAndAuthorize(tenantId, id, actor, true);
        entity.setName(req.name().trim());
        entity.setDescription(req.description() != null ? req.description().trim() : null);
        if (req.visibility() != null) {
            entity.setVisibility(req.visibility());
        }
        if (req.config() != null) {
            entity.setConfigJson(normalizeConfig(req.config()));
        }
        entity.setUpdatedAt(Instant.now());

        DashboardEntity saved = dashboardRepository.save(entity);
        auditService.record(tenantId, "DASHBOARD_UPDATED", "DASHBOARD", saved.getId(), normalizeActor(actor),
                Map.of("name", saved.getName()));
        return toDto(saved);
    }

    @Transactional
    public void delete(UUID tenantId, UUID id, String actor) {
        DashboardEntity entity = findAndAuthorize(tenantId, id, actor, true);
        dashboardRepository.delete(entity);
        auditService.record(tenantId, "DASHBOARD_DELETED", "DASHBOARD", id, normalizeActor(actor),
                Map.of("name", entity.getName()));
    }

    @Transactional
    public DashboardDto duplicate(UUID tenantId, UUID id, String actor) {
        DashboardEntity source = findAndAuthorize(tenantId, id, actor, false);
        String user = normalizeActor(actor);
        DashboardEntity copy = new DashboardEntity();
        copy.setTenantId(tenantId);
        copy.setName(source.getName() + " (Copy)");
        copy.setDescription(source.getDescription());
        copy.setOwnerUsername(user);
        copy.setVisibility("PRIVATE");
        copy.setSchemaVersion(source.getSchemaVersion());
        copy.setConfigJson(new LinkedHashMap<>(source.getConfigJson()));
        copy.setCreatedAt(Instant.now());
        copy.setUpdatedAt(Instant.now());
        DashboardEntity saved = dashboardRepository.save(copy);
        auditService.record(tenantId, "DASHBOARD_DUPLICATED", "DASHBOARD", saved.getId(), user,
                Map.of("sourceId", id.toString()));
        return toDto(saved);
    }

    private DashboardEntity findAndAuthorize(UUID tenantId, UUID id, String actor, boolean write) {
        DashboardEntity entity = dashboardRepository.findByIdAndTenantId(id, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("DASHBOARD_NOT_FOUND", "Dashboard not found: " + id));
        String user = normalizeActor(actor);
        if ("PRIVATE".equals(entity.getVisibility()) && !entity.getOwnerUsername().equals(user)) {
            throw new ForbiddenScopeException("DASHBOARD_FORBIDDEN", "Private dashboard belongs to another user");
        }
        if (write && "PRIVATE".equals(entity.getVisibility()) && !entity.getOwnerUsername().equals(user)) {
            throw new ForbiddenScopeException("DASHBOARD_FORBIDDEN", "Only the owner can modify this private dashboard");
        }
        return entity;
    }

    private Map<String, Object> normalizeConfig(Map<String, Object> config) {
        Map<String, Object> safe = new LinkedHashMap<>();
        if (config != null) {
            safe.putAll(config);
        }
        safe.putIfAbsent("panels", List.of());
        safe.putIfAbsent("defaultTimeRange", "24h");
        return safe;
    }

    private DashboardSummaryDto toSummary(DashboardEntity e) {
        Object panels = e.getConfigJson() != null ? e.getConfigJson().get("panels") : null;
        int count = panels instanceof Collection<?> c ? c.size() : 0;
        return new DashboardSummaryDto(
                e.getId(), e.getName(), e.getDescription(), e.getOwnerUsername(),
                e.getVisibility(), e.getSchemaVersion(), count, e.getCreatedAt(), e.getUpdatedAt());
    }

    private DashboardDto toDto(DashboardEntity e) {
        return new DashboardDto(
                e.getId(), e.getTenantId(), e.getName(), e.getDescription(), e.getOwnerUsername(),
                e.getVisibility(), e.getSchemaVersion(), e.getConfigJson(), e.getCreatedAt(), e.getUpdatedAt());
    }

    private static String normalizeActor(String actor) {
        return (actor == null || actor.isBlank()) ? "admin" : actor.trim();
    }
}
