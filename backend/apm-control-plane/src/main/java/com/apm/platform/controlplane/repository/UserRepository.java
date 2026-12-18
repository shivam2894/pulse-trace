package com.apm.platform.controlplane.repository;

import com.apm.platform.controlplane.domain.UserEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface UserRepository extends JpaRepository<UserEntity, UUID> {
    List<UserEntity> findAllByTenantIdOrderByCreatedAtAsc(UUID tenantId);
    Optional<UserEntity> findByIdAndTenantId(UUID id, UUID tenantId);
    Optional<UserEntity> findByTenantIdAndUsername(UUID tenantId, String username);
    Optional<UserEntity> findByTenantIdAndExternalId(UUID tenantId, String externalId);
    Optional<UserEntity> findByUsername(String username);
    Optional<UserEntity> findByExternalIssuerAndExternalSubject(String externalIssuer, String externalSubject);
    long countByTenantId(UUID tenantId);

    @Query("SELECT COUNT(DISTINCT u.id) FROM UserEntity u JOIN u.roles r " +
            "WHERE u.tenantId = :tenantId AND u.status = 'ACTIVE' AND r.name = 'ORG_ADMIN'")
    long countActiveOrgAdmins(@Param("tenantId") UUID tenantId);
}
