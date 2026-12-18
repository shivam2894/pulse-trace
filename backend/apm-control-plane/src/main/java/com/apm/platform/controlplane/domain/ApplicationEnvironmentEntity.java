package com.apm.platform.controlplane.domain;

import jakarta.persistence.*;
import java.io.Serializable;
import java.util.Objects;
import java.util.UUID;

@Entity
@Table(name = "application_environments")
@IdClass(ApplicationEnvironmentEntity.Key.class)
public class ApplicationEnvironmentEntity {

    @Id
    @Column(name = "application_id", nullable = false)
    private UUID applicationId;

    @Id
    @Column(name = "environment_id", nullable = false)
    private UUID environmentId;

    public ApplicationEnvironmentEntity() {
    }

    public ApplicationEnvironmentEntity(UUID applicationId, UUID environmentId) {
        this.applicationId = applicationId;
        this.environmentId = environmentId;
    }

    public UUID getApplicationId() { return applicationId; }
    public UUID getEnvironmentId() { return environmentId; }

    public static class Key implements Serializable {
        private UUID applicationId;
        private UUID environmentId;

        public Key() {}
        public Key(UUID applicationId, UUID environmentId) {
            this.applicationId = applicationId;
            this.environmentId = environmentId;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof Key key)) return false;
            return Objects.equals(applicationId, key.applicationId) && Objects.equals(environmentId, key.environmentId);
        }

        @Override
        public int hashCode() {
            return Objects.hash(applicationId, environmentId);
        }
    }
}
