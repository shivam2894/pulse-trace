package com.apm.platform.controlplane.repository;

import com.apm.platform.controlplane.domain.EnvironmentEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface EnvironmentRepository extends JpaRepository<EnvironmentEntity, UUID> {
    List<EnvironmentEntity> findAllByTenantIdOrderByNameAsc(UUID tenantId);
    Optional<EnvironmentEntity> findByTenantIdAndName(UUID tenantId, String name);
}
