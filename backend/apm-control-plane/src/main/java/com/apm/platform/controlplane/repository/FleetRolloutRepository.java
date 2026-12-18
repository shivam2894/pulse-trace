package com.apm.platform.controlplane.repository;

import com.apm.platform.controlplane.domain.FleetRolloutEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface FleetRolloutRepository extends JpaRepository<FleetRolloutEntity, UUID> {
    List<FleetRolloutEntity> findAllByTenantIdOrderByCreatedAtDesc(UUID tenantId);
    Optional<FleetRolloutEntity> findByTenantIdAndId(UUID tenantId, UUID id);
    List<FleetRolloutEntity> findAllByStatusIn(Collection<String> statuses);
    boolean existsByTenantIdAndStatusInAndIdNot(UUID tenantId, Collection<String> statuses, UUID id);
}
