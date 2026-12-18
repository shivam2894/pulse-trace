package com.apm.platform.controlplane.repository;

import com.apm.platform.controlplane.domain.ScimTokenEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ScimTokenRepository extends JpaRepository<ScimTokenEntity, UUID> {
    List<ScimTokenEntity> findAllByTenantIdOrderByCreatedAtDesc(UUID tenantId);
    Optional<ScimTokenEntity> findByIdAndTenantId(UUID id, UUID tenantId);
    Optional<ScimTokenEntity> findByTokenHash(String tokenHash);
    boolean existsByTenantIdAndName(UUID tenantId, String name);
}
