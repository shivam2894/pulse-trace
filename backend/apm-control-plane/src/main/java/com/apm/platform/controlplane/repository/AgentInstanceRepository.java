package com.apm.platform.controlplane.repository;

import com.apm.platform.controlplane.domain.AgentInstanceEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public interface AgentInstanceRepository extends JpaRepository<AgentInstanceEntity, UUID> {
    List<AgentInstanceEntity> findAllByApplicationIdOrderByLastHeartbeatAtDesc(UUID applicationId);
    List<AgentInstanceEntity> findAllByApplicationIdAndEnvironmentIdOrderByLastHeartbeatAtDesc(UUID applicationId, UUID environmentId);

    @Modifying
    @Query(value = """
        INSERT INTO agent_instances (id, application_id, environment_id, instance_id, host_name, agent_version, runtime_version, last_heartbeat_at, registered_at)
        VALUES (gen_random_uuid(), :appId, :envId, :instanceId, :hostName, :agentVersion, :runtimeVersion, :now, :now)
        ON CONFLICT (application_id, environment_id, instance_id)
        DO UPDATE SET
            host_name = EXCLUDED.host_name,
            agent_version = EXCLUDED.agent_version,
            runtime_version = EXCLUDED.runtime_version,
            last_heartbeat_at = EXCLUDED.last_heartbeat_at
        """, nativeQuery = true)
    void upsertHeartbeat(
            @Param("appId") UUID appId,
            @Param("envId") UUID envId,
            @Param("instanceId") String instanceId,
            @Param("hostName") String hostName,
            @Param("agentVersion") String agentVersion,
            @Param("runtimeVersion") String runtimeVersion,
            @Param("now") Instant now
    );
}
