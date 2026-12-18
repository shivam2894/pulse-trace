package com.apm.platform.controlplane.repository;

import com.apm.platform.controlplane.domain.NotificationChannelEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface NotificationChannelRepository extends JpaRepository<NotificationChannelEntity, UUID> {
    List<NotificationChannelEntity> findByTenantIdOrderByCreatedAtDesc(UUID tenantId);
    Optional<NotificationChannelEntity> findByIdAndTenantId(UUID id, UUID tenantId);
    boolean existsByTenantIdAndName(UUID tenantId, String name);
}
