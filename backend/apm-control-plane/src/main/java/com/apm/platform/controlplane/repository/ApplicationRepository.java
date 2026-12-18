package com.apm.platform.controlplane.repository;

import com.apm.platform.controlplane.domain.ApplicationEntity;
import com.apm.platform.controlplane.domain.ApplicationStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ApplicationRepository extends JpaRepository<ApplicationEntity, UUID> {
    List<ApplicationEntity> findAllByTenantIdAndStatusOrderByCreatedAtDesc(UUID tenantId, ApplicationStatus status);
    List<ApplicationEntity> findAllByTenantIdOrderByCreatedAtDesc(UUID tenantId);
    Optional<ApplicationEntity> findByIdAndTenantId(UUID id, UUID tenantId);
    Optional<ApplicationEntity> findByTenantIdAndServiceName(UUID tenantId, String serviceName);
    boolean existsByTenantIdAndServiceName(UUID tenantId, String serviceName);
}
