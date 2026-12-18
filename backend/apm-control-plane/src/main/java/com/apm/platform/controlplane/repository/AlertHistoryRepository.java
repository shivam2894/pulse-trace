package com.apm.platform.controlplane.repository;

import com.apm.platform.controlplane.domain.AlertHistoryEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface AlertHistoryRepository extends JpaRepository<AlertHistoryEntity, UUID> {
    List<AlertHistoryEntity> findTop100ByTenantIdOrderByCreatedAtDesc(UUID tenantId);
    List<AlertHistoryEntity> findByTenantIdAndInstanceIdOrderByCreatedAtDesc(UUID tenantId, UUID instanceId);
}
