package com.apm.platform.controlplane.repository;

import com.apm.platform.controlplane.domain.SloEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface SloRepository extends JpaRepository<SloEntity, UUID> {
    List<SloEntity> findByTenantIdOrderByCreatedAtDesc(UUID tenantId);
    List<SloEntity> findByEnabledTrue();
    Optional<SloEntity> findByIdAndTenantId(UUID id, UUID tenantId);
    boolean existsByTenantIdAndName(UUID tenantId, String name);
}
