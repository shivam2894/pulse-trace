package com.apm.platform.controlplane.repository;

import com.apm.platform.controlplane.domain.SyntheticMonitorEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface SyntheticMonitorRepository extends JpaRepository<SyntheticMonitorEntity, UUID> {
    List<SyntheticMonitorEntity> findAllByTenantIdOrderByCreatedAtDesc(UUID tenantId);
    List<SyntheticMonitorEntity> findAllByEnabledTrue();
    Optional<SyntheticMonitorEntity> findByIdAndTenantId(UUID id, UUID tenantId);
    boolean existsByTenantIdAndName(UUID tenantId, String name);
}
