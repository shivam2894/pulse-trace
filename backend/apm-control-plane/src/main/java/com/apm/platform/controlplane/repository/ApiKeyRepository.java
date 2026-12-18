package com.apm.platform.controlplane.repository;

import com.apm.platform.controlplane.domain.ApiKeyEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ApiKeyRepository extends JpaRepository<ApiKeyEntity, UUID> {
    Optional<ApiKeyEntity> findByKeyHash(String keyHash);
    List<ApiKeyEntity> findAllByApplicationIdOrderByCreatedAtDesc(UUID applicationId);
    Optional<ApiKeyEntity> findByIdAndTenantId(UUID id, UUID tenantId);

    @Modifying
    @Query("UPDATE ApiKeyEntity k SET k.lastUsedAt = :usedAt WHERE k.id = :id")
    void updateLastUsedAt(@Param("id") UUID id, @Param("usedAt") Instant usedAt);
}
