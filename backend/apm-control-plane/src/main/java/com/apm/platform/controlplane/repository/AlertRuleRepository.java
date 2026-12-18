package com.apm.platform.controlplane.repository;

import com.apm.platform.controlplane.domain.AlertRuleEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface AlertRuleRepository extends JpaRepository<AlertRuleEntity, UUID> {
    List<AlertRuleEntity> findByTenantIdOrderByCreatedAtDesc(UUID tenantId);
    List<AlertRuleEntity> findByEnabledTrue();
    Optional<AlertRuleEntity> findByIdAndTenantId(UUID id, UUID tenantId);
    boolean existsByTenantIdAndName(UUID tenantId, String name);
}
