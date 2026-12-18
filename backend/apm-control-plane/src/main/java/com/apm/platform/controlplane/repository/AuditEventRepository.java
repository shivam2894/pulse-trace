package com.apm.platform.controlplane.repository;

import com.apm.platform.controlplane.domain.AuditEventEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;

import java.util.List;
import java.util.UUID;

public interface AuditEventRepository
        extends JpaRepository<AuditEventEntity, UUID>, JpaSpecificationExecutor<AuditEventEntity> {
    List<AuditEventEntity> findTop50ByTenantIdOrderByCreatedAtDesc(UUID tenantId);
}
