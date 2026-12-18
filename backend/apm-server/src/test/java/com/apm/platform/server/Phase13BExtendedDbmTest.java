package com.apm.platform.server;

import com.apm.platform.controlplane.domain.RoleEntity;
import com.apm.platform.controlplane.domain.TenantEntity;
import com.apm.platform.controlplane.domain.UserEntity;
import com.apm.platform.controlplane.repository.RoleRepository;
import com.apm.platform.controlplane.repository.TenantRepository;
import com.apm.platform.controlplane.repository.UserRepository;
import com.apm.platform.controlplane.service.DbmSqlNormalizer;
import com.apm.platform.controlplane.service.DbmTargetService;
import com.apm.platform.storage.clickhouse.ClickHouseAlertQueryService;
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

import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("pgtest")
class Phase13BExtendedDbmTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private TenantRepository tenantRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private RoleRepository roleRepository;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private ClickHouseAlertQueryService alertQueryService;
    @Autowired private DbmTargetService dbmTargetService;

    private MockHttpSession loginAs(String username, String password) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"" + username + "\",\"password\":\"" + password + "\"}"))
                .andExpect(status().isOk())
                .andReturn();
        return (MockHttpSession) res.getRequest().getSession(false);
    }

    private void createTenantUser(TenantEntity tenant, String username, String roleName, String rawPassword) {
        RoleEntity role = roleRepository.findByName(roleName).orElseThrow();
        UserEntity user = new UserEntity();
        user.setTenantId(tenant.getId());
        user.setUsername(username);
        user.setEmail(username + "@pulsetrace.test");
        user.setDisplayName(username);
        user.setPasswordHash(passwordEncoder.encode(rawPassword));
        user.setAuthProvider("LOCAL");
        user.setStatus("ACTIVE");
        user.setRoles(Set.of(role));
        userRepository.save(user);
    }

    @Test
    void queryNormalizationHandlesOracleSqlServerAndMongoCommandsSafely() {
        String ora = "SELECT * FROM orders WHERE customer_id = 42 AND note = q'[secret note]' AND status = 'PAID'";
        String normOra = DbmSqlNormalizer.normalizeForEngine("ORACLE", ora);
        assertFalse(normOra.contains("42"));
        assertFalse(normOra.contains("secret note"));
        assertFalse(normOra.contains("PAID"));

        String mssql = "SELECT TOP 10 * FROM users WHERE name = N'Alice' AND age > 30";
        String normMssql = DbmSqlNormalizer.normalizeForEngine("SQLSERVER", mssql);
        assertFalse(normMssql.contains("Alice"));
        assertFalse(normMssql.contains("30"));

        String mongo = "find app.users {\"email\": \"alice@example.com\", \"password\": \"s3cr3t\", \"roles\": [\"admin\", \"user\"], \"age\": 29}";
        String normMongo = DbmSqlNormalizer.normalizeForEngine("MONGODB", mongo);
        assertTrue(normMongo.startsWith("find app.users"));
        assertFalse(normMongo.contains("alice@example.com"));
        assertFalse(normMongo.contains("s3cr3t"));
        assertFalse(normMongo.contains("29"));
        assertEquals(DbmSqlNormalizer.fingerprint(normMongo), DbmSqlNormalizer.fingerprint(normMongo));
    }

    @Test
    void dbmAlertSignalsAreRegistered() {
        assertTrue(alertQueryService.isSupportedSignal("DBM_ORACLE_SESSION_UTILIZATION_PCT"));
        assertTrue(alertQueryService.isSupportedSignal("DBM_ORACLE_TABLESPACE_USED_PCT"));
        assertTrue(alertQueryService.isSupportedSignal("DBM_ORACLE_BLOCKING_SESSIONS"));
        assertTrue(alertQueryService.isSupportedSignal("DBM_SQLSERVER_BLOCKED_REQUESTS"));
        assertTrue(alertQueryService.isSupportedSignal("DBM_SQLSERVER_IO_LATENCY_MS"));
        assertTrue(alertQueryService.isSupportedSignal("DBM_MONGODB_CONNECTION_UTILIZATION_PCT"));
        assertTrue(alertQueryService.isSupportedSignal("DBM_MONGODB_REPLICATION_LAG_SEC"));
        assertTrue(alertQueryService.isSupportedSignal("DBM_MONGODB_WT_CACHE_USED_PCT"));
    }

    @Test
    void targetManagementCredentialMaskingAndTenantIsolationAcrossNewEngines() throws Exception {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        TenantEntity tenantA = tenantRepository.findBySlug("default").orElseThrow();
        String userA = "p13b-admin-a-" + suffix;
        createTenantUser(tenantA, userA, "ORG_ADMIN", "Pass1234!");

        TenantEntity tenantB = new TenantEntity();
        tenantB.setSlug("p13b-tenant-b-" + suffix);
        tenantB.setName("P13B Tenant B " + suffix);
        tenantB = tenantRepository.save(tenantB);
        String userB = "p13b-admin-b-" + suffix;
        createTenantUser(tenantB, userB, "ORG_ADMIN", "Pass1234!");

        MockHttpSession sessionA = loginAs(userA, "Pass1234!");
        MockHttpSession sessionB = loginAs(userB, "Pass1234!");

        // Create Oracle target in Tenant A with password; verify password is never returned
        MvcResult createRes = mockMvc.perform(post("/api/v1/dbm/targets").session(sessionA).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "engine": "ORACLE",
                                  "displayName": "ora-isolated-%s",
                                  "host": "127.0.0.1",
                                  "port": 19999,
                                  "databaseName": "FREEPDB1",
                                  "username": "pulsetrace_dbm",
                                  "password": "SuperSecretOraclePass!",
                                  "scrapeIntervalSec": 15,
                                  "enabled": false,
                                  "tlsEnabled": false
                                }
                                """.formatted(suffix)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.engine").value("ORACLE"))
                .andExpect(jsonPath("$.hasPassword").value(true))
                .andReturn();
        String rawJson = createRes.getResponse().getContentAsString();
        assertFalse(rawJson.contains("SuperSecretOraclePass!"));
        JsonNode created = objectMapper.readTree(rawJson);
        String targetIdA = created.get("id").asText();

        // Tenant B cannot view overview/queries/sessions or update/delete Tenant A's target (404)
        mockMvc.perform(get("/api/v1/dbm/targets/" + targetIdA + "/overview").session(sessionB))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/v1/dbm/targets/" + targetIdA + "/queries").session(sessionB))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/v1/dbm/targets/" + targetIdA + "/sessions").session(sessionB))
                .andExpect(status().isNotFound());
        mockMvc.perform(delete("/api/v1/dbm/targets/" + targetIdA).session(sessionB).with(csrf()))
                .andExpect(status().isNotFound());

        // Connection test to unreachable port returns connected=false cleanly (does not throw 500)
        mockMvc.perform(post("/api/v1/dbm/targets/" + targetIdA + "/test").session(sessionA).with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.connected").value(false));
    }
}
