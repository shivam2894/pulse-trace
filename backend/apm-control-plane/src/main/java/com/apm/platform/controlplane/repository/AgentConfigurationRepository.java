package com.apm.platform.controlplane.repository;

import com.apm.platform.controlplane.domain.AgentConfigurationEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.Optional;
import java.util.UUID;

public interface AgentConfigurationRepository extends JpaRepository<AgentConfigurationEntity, UUID> {
    Optional<AgentConfigurationEntity> findByApplicationIdAndEnvironmentId(UUID applicationId, UUID environmentId);
}
