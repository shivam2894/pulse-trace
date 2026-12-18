package com.apm.platform.controlplane.repository;

import com.apm.platform.controlplane.domain.DeploymentMarkerEntity;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface DeploymentMarkerRepository extends JpaRepository<DeploymentMarkerEntity, UUID> {
    Optional<DeploymentMarkerEntity> findByIdAndTenantId(UUID id, UUID tenantId);
    Optional<DeploymentMarkerEntity> findByTenantIdAndIdempotencyKey(UUID tenantId, String idempotencyKey);
    List<DeploymentMarkerEntity> findByTenantIdOrderByDeployedAtDesc(UUID tenantId, Pageable pageable);
    List<DeploymentMarkerEntity> findByTenantIdAndServiceNameAndEnvironmentOrderByDeployedAtDesc(
            UUID tenantId, String serviceName, String environment, Pageable pageable);
    List<DeploymentMarkerEntity> findByTenantIdAndServiceNameAndDeployedAtBetweenOrderByDeployedAtDesc(
            UUID tenantId, String serviceName, Instant from, Instant to);
    List<DeploymentMarkerEntity> findByTenantIdAndDeployedAtBetweenOrderByDeployedAtDesc(
            UUID tenantId, Instant from, Instant to);
}
