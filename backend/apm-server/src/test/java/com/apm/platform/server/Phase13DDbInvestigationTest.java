package com.apm.platform.server;

import com.apm.platform.controlplane.domain.DbTargetEntity;
import com.apm.platform.controlplane.domain.RoleEntity;
import com.apm.platform.controlplane.domain.TenantEntity;
import com.apm.platform.controlplane.domain.UserEntity;
import com.apm.platform.controlplane.repository.DbTargetRepository;
import com.apm.platform.controlplane.repository.RoleRepository;
import com.apm.platform.controlplane.repository.TenantRepository;
import com.apm.platform.controlplane.repository.UserRepository;
import com.apm.platform.controlplane.service.NotificationSecretCrypto;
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

import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("pgtest")
class Phase13DDbInvestigationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private TenantRepository tenantRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private RoleRepository roleRepository;
    @Autowired private DbTargetRepository dbTargetRepository;
    @Autowired private NotificationSecretCrypto crypto;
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
        tenant.setName("DBM Inv Tenant " + suffix);
        tenant.setSlug("dbm-inv-" + suffix + "-" + UUID.randomUUID().toString().substring(0, 6));
        tenant = tenantRepository.save(tenant);

        RoleEntity adminRole = roleRepository.findByName("ORG_ADMIN").orElseThrow();
        UserEntity user = new UserEntity();
        user.setTenantId(tenant.getId());
        user.setUsername("dbm-admin-" + suffix + "-" + UUID.randomUUID().toString().substring(0, 6));
        user.setEmail(user.getUsername() + "@pulsetrace.test");
        user.setDisplayName("DBM Admin");
        user.setPasswordHash(passwordEncoder.encode("StrongPass#13D"));
        user.setAuthProvider("LOCAL");
        user.setStatus("ACTIVE");
        user.setRoles(Set.of(adminRole));
        user = userRepository.save(user);
        return new TenantAndAdmin(tenant, user);
    }

    private DbTargetEntity createTarget(UUID tenantId, String engine, String host, int port, String db, String user, String pass) {
        DbTargetEntity t = new DbTargetEntity();
        t.setTenantId(tenantId);
        t.setEngine(engine);
        t.setDisplayName(engine + "-target");
        t.setHost(host);
        t.setPort(port);
        t.setDatabaseName(db);
        t.setUsername(user);
        t.setPasswordEncrypted(crypto.encrypt(pass));
        t.setTargetMasked(host + ":" + port + "/" + db);
        t.setEnabled(true);
        return dbTargetRepository.save(t);
    }

    @Test
    void safeExplainOptInValidationAndLivePostgresExecution() throws Exception {
        String suffix = UUID.randomUUID().toString().substring(0, 6);
        TenantAndAdmin ta = createTenantWithAdmin(suffix);
        TenantAndAdmin otherTa = createTenantWithAdmin(suffix + "-other");
        MockHttpSession session = loginAs(ta.admin().getUsername(), "StrongPass#13D");

        DbTargetEntity pgTarget = createTarget(
                ta.tenant().getId(), "POSTGRESQL", "127.0.0.1", 5433, "apm_control", "apm_user", "apm_local_dev_password");

        // 1. Disabled by default -> 403
        mockMvc.perform(post("/api/v1/dbm/investigation/targets/" + pgTarget.getId() + "/explain")
                        .session(session).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sql\":\"SELECT 1\"}"))
                .andExpect(status().isForbidden());

        // 2. Enable opt-in
        mockMvc.perform(patch("/api/v1/dbm/investigation/targets/" + pgTarget.getId() + "/explain-opt-in")
                        .session(session).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.explainOptIn").value(true));

        // 3. Reject DML / EXPLAIN ANALYZE / multi-statement
        mockMvc.perform(post("/api/v1/dbm/investigation/targets/" + pgTarget.getId() + "/explain")
                        .session(session).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sql\":\"DELETE FROM tenants\"}"))
                .andExpect(status().isBadRequest());

        mockMvc.perform(post("/api/v1/dbm/investigation/targets/" + pgTarget.getId() + "/explain")
                        .session(session).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sql\":\"SELECT 1; DROP TABLE tenants\"}"))
                .andExpect(status().isBadRequest());

        // 4. Execute safe read-only EXPLAIN against live local PostgreSQL
        MvcResult explainRes = mockMvc.perform(post("/api/v1/dbm/investigation/targets/" + pgTarget.getId() + "/explain")
                        .session(session).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("sql", "SELECT id, slug FROM tenants LIMIT 5"))))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode plan = objectMapper.readTree(explainRes.getResponse().getContentAsString());
        assertEquals("POSTGRESQL", plan.get("engine").asText());
        assertTrue(plan.get("explainPlan").asText().contains("Plan"));

        // 5. Cross-tenant isolation -> 404
        MockHttpSession otherSession = loginAs(otherTa.admin().getUsername(), "StrongPass#13D");
        mockMvc.perform(post("/api/v1/dbm/investigation/targets/" + pgTarget.getId() + "/explain")
                        .session(otherSession).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sql\":\"SELECT 1\"}"))
                .andExpect(status().isNotFound());
    }

    @Test
    void redisTargetReturnsHonestCapabilityBoundary() throws Exception {
        String suffix = UUID.randomUUID().toString().substring(0, 6);
        TenantAndAdmin ta = createTenantWithAdmin(suffix);
        MockHttpSession session = loginAs(ta.admin().getUsername(), "StrongPass#13D");

        DbTargetEntity redisTarget = createTarget(
                ta.tenant().getId(), "REDIS", "127.0.0.1", 6379, "0", "", "");

        MvcResult res = mockMvc.perform(get("/api/v1/dbm/investigation/targets/" + redisTarget.getId() + "/locks-and-waits")
                        .session(session))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode body = objectMapper.readTree(res.getResponse().getContentAsString());
        assertEquals("REDIS", body.get("engine").asText());
        assertTrue(body.get("capabilityNote").asText().contains("single-threaded"));
        assertEquals(0, body.get("nodes").size());
    }
}
