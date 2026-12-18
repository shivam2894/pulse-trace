package com.apm.platform.controlplane.repository;

import com.apm.platform.controlplane.domain.DbTargetEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface DbTargetRepository extends JpaRepository<DbTargetEntity, UUID> {
    List<DbTargetEntity> findAllByTenantIdOrderByCreatedAtDesc(UUID tenantId);
    List<DbTargetEntity> findAllByEnabledTrue();
    Optional<DbTargetEntity> findByIdAndTenantId(UUID id, UUID tenantId);
    boolean existsByTenantIdAndDisplayName(UUID tenantId, String displayName);
}
