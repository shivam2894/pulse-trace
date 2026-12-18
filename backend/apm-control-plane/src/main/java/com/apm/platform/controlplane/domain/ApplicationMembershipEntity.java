package com.apm.platform.controlplane.domain;

import jakarta.persistence.*;
import java.io.Serializable;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

@Entity
@Table(name = "application_memberships")
@IdClass(ApplicationMembershipEntity.MembershipId.class)
public class ApplicationMembershipEntity {

    @Id
    @Column(name = "user_id", nullable = false)
    private UUID userId;

    @Id
    @Column(name = "application_id", nullable = false)
    private UUID applicationId;

    @Column(name = "access_level", nullable = false, length = 32)
    private String accessLevel = "DEVELOPER";

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now();

    public UUID getUserId() { return userId; }
    public void setUserId(UUID userId) { this.userId = userId; }
    public UUID getApplicationId() { return applicationId; }
    public void setApplicationId(UUID applicationId) { this.applicationId = applicationId; }
    public String getAccessLevel() { return accessLevel; }
    public void setAccessLevel(String accessLevel) { this.accessLevel = accessLevel; }
    public Instant getCreatedAt() { return createdAt; }

    public static class MembershipId implements Serializable {
        private UUID userId;
        private UUID applicationId;

        public MembershipId() {}
        public MembershipId(UUID userId, UUID applicationId) {
            this.userId = userId;
            this.applicationId = applicationId;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof MembershipId that)) return false;
            return Objects.equals(userId, that.userId) && Objects.equals(applicationId, that.applicationId);
        }

        @Override
        public int hashCode() {
            return Objects.hash(userId, applicationId);
        }
    }
}
