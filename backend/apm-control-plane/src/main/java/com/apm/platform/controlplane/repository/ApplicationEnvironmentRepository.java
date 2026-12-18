package com.apm.platform.controlplane.repository;

import com.apm.platform.controlplane.domain.ApplicationEnvironmentEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.UUID;

public interface ApplicationEnvironmentRepository extends JpaRepository<ApplicationEnvironmentEntity, ApplicationEnvironmentEntity.Key> {
    List<ApplicationEnvironmentEntity> findAllByApplicationId(UUID applicationId);
    List<ApplicationEnvironmentEntity> findAllByEnvironmentId(UUID environmentId);
    boolean existsByApplicationIdAndEnvironmentId(UUID applicationId, UUID environmentId);
}
