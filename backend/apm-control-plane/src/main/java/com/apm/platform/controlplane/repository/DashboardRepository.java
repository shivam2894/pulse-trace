package com.apm.platform.controlplane.repository;

import com.apm.platform.controlplane.domain.DashboardEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface DashboardRepository extends JpaRepository<DashboardEntity, UUID> {

    @Query("""
            SELECT d FROM DashboardEntity d
            WHERE d.tenantId = :tenantId
              AND (d.visibility = 'TENANT' OR d.ownerUsername = :username)
            ORDER BY d.updatedAt DESC
            """)
    List<DashboardEntity> findVisibleByTenant(@Param("tenantId") UUID tenantId, @Param("username") String username);

    Optional<DashboardEntity> findByIdAndTenantId(UUID id, UUID tenantId);
}
