package com.apm.platform.controlplane.repository;

import com.apm.platform.controlplane.domain.ApplicationMembershipEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface ApplicationMembershipRepository
        extends JpaRepository<ApplicationMembershipEntity, ApplicationMembershipEntity.MembershipId> {
    List<ApplicationMembershipEntity> findByUserId(UUID userId);
    boolean existsByUserIdAndApplicationId(UUID userId, UUID applicationId);
    void deleteByUserId(UUID userId);
}
