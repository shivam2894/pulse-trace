package com.apm.platform.controlplane.repository;

import com.apm.platform.controlplane.domain.SamlIdentityProviderEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface SamlIdentityProviderRepository extends JpaRepository<SamlIdentityProviderEntity, UUID> {
    List<SamlIdentityProviderEntity> findAllByTenantIdOrderByCreatedAtDesc(UUID tenantId);
    List<SamlIdentityProviderEntity> findAllByEnabledTrue();
    Optional<SamlIdentityProviderEntity> findByIdAndTenantId(UUID id, UUID tenantId);
    Optional<SamlIdentityProviderEntity> findByRegistrationId(String registrationId);
    boolean existsByTenantIdAndDisplayName(UUID tenantId, String displayName);
}
