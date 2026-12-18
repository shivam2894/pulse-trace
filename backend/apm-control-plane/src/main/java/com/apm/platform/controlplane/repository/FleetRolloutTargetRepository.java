package com.apm.platform.controlplane.repository;

import com.apm.platform.controlplane.domain.FleetRolloutTargetEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface FleetRolloutTargetRepository extends JpaRepository<FleetRolloutTargetEntity, UUID> {
    List<FleetRolloutTargetEntity> findAllByRolloutIdOrderByCohortOrderAsc(UUID rolloutId);
    List<FleetRolloutTargetEntity> findAllByRolloutIdAndWaveNumberOrderByCohortOrderAsc(UUID rolloutId, int waveNumber);
}
