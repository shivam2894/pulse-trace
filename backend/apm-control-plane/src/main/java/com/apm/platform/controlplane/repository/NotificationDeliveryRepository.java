package com.apm.platform.controlplane.repository;

import com.apm.platform.controlplane.domain.NotificationDeliveryEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public interface NotificationDeliveryRepository extends JpaRepository<NotificationDeliveryEntity, UUID> {
    List<NotificationDeliveryEntity> findTop50ByTenantIdOrderByCreatedAtDesc(UUID tenantId);
    long countByTenantIdAndChannelIdAndStatusAndCreatedAtAfter(UUID tenantId, UUID channelId, String status, Instant after);
}
