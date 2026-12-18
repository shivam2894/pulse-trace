package com.apm.platform.server;

import com.apm.platform.controlplane.domain.FleetAgentEntity;
import com.apm.platform.controlplane.domain.RoleEntity;
import com.apm.platform.controlplane.domain.TenantEntity;
import com.apm.platform.controlplane.domain.UserEntity;
import com.apm.platform.controlplane.repository.FleetAgentRepository;
import com.apm.platform.controlplane.repository.RoleRepository;
import com.apm.platform.controlplane.repository.TenantRepository;
import com.apm.platform.controlplane.repository.UserRepository;
import com.apm.platform.controlplane.service.ApiKeyService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("pgtest")
class Phase13DFleetRolloutTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private TenantRepository tenantRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private RoleRepository roleRepository;
    @Autowired private FleetAgentRepository fleetAgentRepository;
    @Autowired private PasswordEncoder passwordEncoder;

    private MockHttpSession loginAs(String username, String password) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"" + username + "\",\"password\":\"" + password + "\"}"))
                .andExpect(status().isOk())
                .andReturn();
        return (MockHttpSession) res.getRequest().getSession(false);
    }

    private record TenantAndAdmin(TenantEntity tenant, UserEntity admin) {}

    private TenantAndAdmin createTenantWithAdmin(String suffix) {
        TenantEntity tenant = new TenantEntity();
        tenant.setName("Rollout Tenant " + suffix);
        tenant.setSlug("rollout-" + suffix + "-" + UUID.randomUUID().toString().substring(0, 6));
        tenant = tenantRepository.save(tenant);

        RoleEntity adminRole = roleRepository.findByName("ORG_ADMIN").orElseThrow();
        UserEntity user = new UserEntity();
        user.setTenantId(tenant.getId());
        user.setUsername("admin-" + suffix + "-" + UUID.randomUUID().toString().substring(0, 6));
        user.setEmail(user.getUsername() + "@pulsetrace.test");
        user.setDisplayName("Rollout Admin");
        user.setPasswordHash(passwordEncoder.encode("StrongPass#13D"));
        user.setAuthProvider("LOCAL");
        user.setStatus("ACTIVE");
        user.setRoles(Set.of(adminRole));
        user = userRepository.save(user);
        return new TenantAndAdmin(tenant, user);
    }

    private List<FleetAgentEntity> seedAgents(UUID tenantId, int count, String baselineYaml) {
        String baselineHash = ApiKeyService.sha256Hex(baselineYaml);
        List<FleetAgentEntity> list = new ArrayList<>();
        for (int i = 1; i <= count; i++) {
            FleetAgentEntity a = new FleetAgentEntity();
            a.setTenantId(tenantId);
            a.setInstanceUid(String.format("col-node-%02d", i));
            a.setAgentType("OTEL_COLLECTOR");
            a.setProtocol("OPAMP");
            a.setAgentName("collector-" + i);
            a.setAgentVersion("0.167.0");
            a.setConnectionStatus("CONNECTED");
            a.setHealthStatus("HEALTHY");
            a.setDesiredConfigYaml(baselineYaml);
            a.setDesiredConfigHash(baselineHash);
            a.setEffectiveConfigYaml(baselineYaml);
            a.setEffectiveConfigHash(baselineHash);
            a.setConfigStatus("APPLIED");
            a.setLastSeenAt(Instant.now());
            list.add(fleetAgentRepository.save(a));
        }
        return list;
    }

    @Test
    void stagedCanaryRolloutProgresses10_50_100AndCompletes() throws Exception {
        String suffix = UUID.randomUUID().toString().substring(0, 6);
        TenantAndAdmin ta = createTenantWithAdmin(suffix);
        TenantEntity tenant = ta.tenant();
        UserEntity admin = ta.admin();
        String baselineYaml = "receivers:\n  otlp:\n    protocols:\n      grpc: {}\nservice:\n  pipelines:\n    traces:\n      receivers: [otlp]\n";
        List<FleetAgentEntity> agents = seedAgents(tenant.getId(), 10, baselineYaml);

        MockHttpSession session = loginAs(admin.getUsername(), "StrongPass#13D");

        String newYaml = "receivers:\n  otlp:\n    protocols:\n      grpc:\n        endpoint: 0.0.0.0:4317\nservice:\n  pipelines:\n    traces:\n      receivers: [otlp]\n";
        String createBody = objectMapper.writeValueAsString(Map.of(
                "name", "Canary OTLP Update",
                "agentType", "OTEL_COLLECTOR",
                "configYaml", newYaml,
                "startImmediately", true
        ));

        MvcResult createRes = mockMvc.perform(post("/api/v1/fleet/rollouts")
                        .session(session)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createBody))
                .andExpect(status().isCreated())
                .andReturn();

        JsonNode created = objectMapper.readTree(createRes.getResponse().getContentAsString());
        UUID rolloutId = UUID.fromString(created.get("id").asText());
        assertEquals("RUNNING", created.get("status").asText());
        assertEquals(1, created.get("currentWave").asInt());
        assertEquals(10, created.get("totalTargets").asInt());

        int w1 = 0, w2 = 0, w3 = 0;
        for (JsonNode t : created.get("targets")) {
            int wave = t.get("waveNumber").asInt();
            if (wave == 1) w1++;
            else if (wave == 2) w2++;
            else if (wave == 3) w3++;
        }
        assertEquals(1, w1);
        assertEquals(4, w2);
        assertEquals(5, w3);

        // Concurrent rollout must return 409 Conflict
        mockMvc.perform(post("/api/v1/fleet/rollouts")
                        .session(session)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createBody))
                .andExpect(status().isConflict());

        String targetHash = created.get("targetConfigHash").asText();

        FleetAgentEntity node1 = fleetAgentRepository.findByTenantIdAndInstanceUid(tenant.getId(), "col-node-01").orElseThrow();
        assertEquals(targetHash, node1.getDesiredConfigHash());
        node1.setEffectiveConfigHash(targetHash);
        node1.setEffectiveConfigYaml(newYaml);
        node1.setConfigStatus("APPLIED");
        node1.setHealthStatus("HEALTHY");
        fleetAgentRepository.save(node1);

        MvcResult eval1 = mockMvc.perform(post("/api/v1/fleet/rollouts/" + rolloutId + "/evaluate")
                        .session(session).with(csrf()))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode afterW1 = objectMapper.readTree(eval1.getResponse().getContentAsString());
        assertEquals("RUNNING", afterW1.get("status").asText());
        assertEquals(2, afterW1.get("currentWave").asInt());

        for (int i = 2; i <= 5; i++) {
            FleetAgentEntity a = fleetAgentRepository.findByTenantIdAndInstanceUid(tenant.getId(), String.format("col-node-%02d", i)).orElseThrow();
            assertEquals(targetHash, a.getDesiredConfigHash());
            a.setEffectiveConfigHash(targetHash);
            a.setEffectiveConfigYaml(newYaml);
            a.setConfigStatus("APPLIED");
            a.setHealthStatus("HEALTHY");
            fleetAgentRepository.save(a);
        }

        MvcResult eval2 = mockMvc.perform(post("/api/v1/fleet/rollouts/" + rolloutId + "/evaluate")
                        .session(session).with(csrf()))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode afterW2 = objectMapper.readTree(eval2.getResponse().getContentAsString());
        assertEquals("RUNNING", afterW2.get("status").asText());
        assertEquals(3, afterW2.get("currentWave").asInt());

        for (int i = 6; i <= 10; i++) {
            FleetAgentEntity a = fleetAgentRepository.findByTenantIdAndInstanceUid(tenant.getId(), String.format("col-node-%02d", i)).orElseThrow();
            a.setEffectiveConfigHash(targetHash);
            a.setEffectiveConfigYaml(newYaml);
            a.setConfigStatus("APPLIED");
            a.setHealthStatus("HEALTHY");
            fleetAgentRepository.save(a);
        }

        MvcResult eval3 = mockMvc.perform(post("/api/v1/fleet/rollouts/" + rolloutId + "/evaluate")
                        .session(session).with(csrf()))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode finalState = objectMapper.readTree(eval3.getResponse().getContentAsString());
        assertEquals("SUCCEEDED", finalState.get("status").asText());
        assertEquals(10, finalState.get("healthyTargets").asInt());
        assertEquals(10, agents.size());
    }

    @Test
    void failedWaveTriggersAutomaticRollbackAndInvalidYamlIsRejected() throws Exception {
        String suffix = UUID.randomUUID().toString().substring(0, 6);
        TenantAndAdmin ta = createTenantWithAdmin(suffix);
        TenantAndAdmin otherTa = createTenantWithAdmin(suffix + "-other");
        TenantEntity tenant = ta.tenant();
        UserEntity admin = ta.admin();
        String baselineYaml = "receivers:\n  otlp:\n    protocols:\n      grpc: {}\nservice:\n  pipelines:\n    traces:\n      receivers: [otlp]\n";
        String baselineHash = ApiKeyService.sha256Hex(baselineYaml);
        seedAgents(tenant.getId(), 3, baselineYaml);

        MockHttpSession session = loginAs(admin.getUsername(), "StrongPass#13D");

        MvcResult badRes = mockMvc.perform(post("/api/v1/fleet/rollouts")
                        .session(session).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "name", "Broken YAML",
                                "configYaml", "receivers: [unclosed"
                        ))))
                .andExpect(status().isCreated())
                .andReturn();
        JsonNode badNode = objectMapper.readTree(badRes.getResponse().getContentAsString());
        assertEquals("FAILED", badNode.get("status").asText());
        assertTrue(badNode.get("validationError").asText().contains("Invalid YAML"));

        String badCollectorYaml = "receivers:\n  nonexistent_receiver: {}\nservice:\n  pipelines:\n    traces:\n      receivers: [nonexistent_receiver]\n";
        MvcResult rolloutRes = mockMvc.perform(post("/api/v1/fleet/rollouts")
                        .session(session).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "name", "Bad Receiver Rollout",
                                "configYaml", badCollectorYaml,
                                "autoRollback", true,
                                "startImmediately", true
                        ))))
                .andExpect(status().isCreated())
                .andReturn();
        UUID rolloutId = UUID.fromString(objectMapper.readTree(rolloutRes.getResponse().getContentAsString()).get("id").asText());

        FleetAgentEntity node1 = fleetAgentRepository.findByTenantIdAndInstanceUid(tenant.getId(), "col-node-01").orElseThrow();
        node1.setConfigStatus("FAILED");
        node1.setLastConfigError("unknown type: \"nonexistent_receiver\" for receiver");
        fleetAgentRepository.save(node1);

        MvcResult evalRes = mockMvc.perform(post("/api/v1/fleet/rollouts/" + rolloutId + "/evaluate")
                        .session(session).with(csrf()))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode rolledBack = objectMapper.readTree(evalRes.getResponse().getContentAsString());
        assertEquals("ROLLED_BACK", rolledBack.get("status").asText());
        assertTrue(rolledBack.get("failureReason").asText().contains("nonexistent_receiver"));

        FleetAgentEntity restored = fleetAgentRepository.findByTenantIdAndInstanceUid(tenant.getId(), "col-node-01").orElseThrow();
        assertEquals(baselineHash, restored.getDesiredConfigHash());

        MockHttpSession otherSession = loginAs(otherTa.admin().getUsername(), "StrongPass#13D");
        mockMvc.perform(get("/api/v1/fleet/rollouts/" + rolloutId)
                        .session(otherSession))
                .andExpect(status().isNotFound());
    }
}
