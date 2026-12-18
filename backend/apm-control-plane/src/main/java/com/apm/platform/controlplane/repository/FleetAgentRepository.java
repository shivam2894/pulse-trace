package com.apm.platform.controlplane.repository;

import com.apm.platform.controlplane.domain.FleetAgentEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface FleetAgentRepository extends JpaRepository<FleetAgentEntity, UUID> {
    List<FleetAgentEntity> findAllByTenantIdOrderByLastSeenAtDesc(UUID tenantId);
    Optional<FleetAgentEntity> findByTenantIdAndId(UUID tenantId, UUID id);
    Optional<FleetAgentEntity> findByTenantIdAndInstanceUid(UUID tenantId, String instanceUid);
}
