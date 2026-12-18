package com.apm.platform.controlplane.repository;

import com.apm.platform.controlplane.domain.AlertInstanceEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface AlertInstanceRepository extends JpaRepository<AlertInstanceEntity, UUID> {
    List<AlertInstanceEntity> findByTenantIdOrderByUpdatedAtDesc(UUID tenantId);
    List<AlertInstanceEntity> findByTenantIdAndStateInOrderByUpdatedAtDesc(UUID tenantId, List<String> states);
    Optional<AlertInstanceEntity> findByIdAndTenantId(UUID id, UUID tenantId);
    Optional<AlertInstanceEntity> findByTenantIdAndRuleIdAndFingerprint(UUID tenantId, UUID ruleId, String fingerprint);
}
