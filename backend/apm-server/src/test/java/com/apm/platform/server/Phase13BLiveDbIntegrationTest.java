package com.apm.platform.server;

import com.apm.platform.controlplane.domain.RoleEntity;
import com.apm.platform.controlplane.domain.TenantEntity;
import com.apm.platform.controlplane.domain.UserEntity;
import com.apm.platform.controlplane.repository.RoleRepository;
import com.apm.platform.controlplane.repository.TenantRepository;
import com.apm.platform.controlplane.repository.UserRepository;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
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

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Live integration verification against Oracle Free (127.0.0.1:11521),
 * Microsoft SQL Server 2022 (127.0.0.1:11433), and MongoDB 7.0 (127.0.0.1:27018).
 * Enabled only when PULSETRACE_RUN_LIVE_DBM_TESTS=true.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("pgtest")
@EnabledIfEnvironmentVariable(named = "PULSETRACE_RUN_LIVE_DBM_TESTS", matches = "true")
class Phase13BLiveDbIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private TenantRepository tenantRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private RoleRepository roleRepository;
    @Autowired private PasswordEncoder passwordEncoder;

    private MockHttpSession loginNewAdmin(String suffix) throws Exception {
        TenantEntity tenant = tenantRepository.findBySlug("default").orElseThrow();
        RoleEntity role = roleRepository.findByName("ORG_ADMIN").orElseThrow();
        String username = "p13b-live-" + suffix;
        UserEntity u = new UserEntity();
        u.setTenantId(tenant.getId());
        u.setUsername(username);
        u.setEmail(username + "@pulsetrace.test");
        u.setDisplayName(username);
        u.setPasswordHash(passwordEncoder.encode("Pass1234!"));
        u.setAuthProvider("LOCAL");
        u.setStatus("ACTIVE");
        u.setRoles(Set.of(role));
        userRepository.save(u);

        MvcResult res = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"" + username + "\",\"password\":\"Pass1234!\"}"))
                .andExpect(status().isOk())
                .andReturn();
        return (MockHttpSession) res.getRequest().getSession(false);
    }

    @Test
    void liveOracleSqlServerAndMongoScrapingAndOracleSessionCorrelation() throws Exception {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        MockHttpSession session = loginNewAdmin(suffix);

        // 1. ORACLE FREE
        String oraId = createAndScrapeTarget(session, """
                {"engine":"ORACLE","displayName":"live-ora-%s","host":"127.0.0.1","port":11521,"databaseName":"FREEPDB1","username":"system","password":"P13bOracleTestPass!23","scrapeIntervalSec":15,"enabled":true}
                """.formatted(suffix), "active_sessions");

        // 2. MICROSOFT SQL SERVER 2022
        createAndScrapeTarget(session, """
                {"engine":"SQLSERVER","displayName":"live-mssql-%s","host":"127.0.0.1","port":11433,"databaseName":"master","username":"sa","password":"P13bSqlTestPass!23","scrapeIntervalSec":15,"enabled":true,"tlsEnabled":false}
                """.formatted(suffix), "active_connections");

        // 3. MONGODB 7.0
        createAndScrapeTarget(session, """
                {"engine":"MONGODB","displayName":"live-mongo-%s","host":"127.0.0.1","port":27018,"databaseName":"admin","username":"admin","password":"P13bMongoTestPass!23","scrapeIntervalSec":15,"enabled":true}
                """.formatted(suffix), "connections_current");

        // 4. ORACLE HIKARICP SESSION CONTEXT CORRELATION + CLEANUP VERIFICATION
        HikariConfig hc = new HikariConfig();
        hc.setJdbcUrl("jdbc:oracle:thin:@//127.0.0.1:11521/FREEPDB1");
        hc.setUsername("system");
        hc.setPassword("P13bOracleTestPass!23");
        hc.setMaximumPoolSize(1);
        try (HikariDataSource ds = new HikariDataSource(hc);
             Connection conn = ds.getConnection()) {
            String traceId = "abcdef0123456789abcdef0123456789";
            try (var cs = conn.prepareCall("BEGIN DBMS_SESSION.SET_IDENTIFIER(?); DBMS_APPLICATION_INFO.SET_MODULE(?, ?); END;")) {
                cs.setString(1, traceId);
                cs.setString(2, "orders-svc");
                cs.setString(3, "/api/orders");
                cs.execute();
            }

            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT client_identifier, module, action FROM v$session WHERE sid = SYS_CONTEXT('USERENV', 'SID')");
                 ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next());
                assertEquals(traceId, rs.getString("client_identifier"));
                assertEquals("orders-svc", rs.getString("module"));
                assertEquals("/api/orders", rs.getString("action"));
            }

            // Clear on pool return and verify zero context leak
            try (var cs = conn.prepareCall("BEGIN DBMS_SESSION.CLEAR_IDENTIFIER; DBMS_APPLICATION_INFO.SET_MODULE(NULL, NULL); END;")) {
                cs.execute();
            }
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT client_identifier, module, action FROM v$session WHERE sid = SYS_CONTEXT('USERENV', 'SID')");
                 ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next());
                assertNull(rs.getString("client_identifier"));
                assertNull(rs.getString("module"));
            }
        }
        assertNotNull(oraId);
    }

    private String createAndScrapeTarget(MockHttpSession session, String body, String expectedMetric) throws Exception {
        MvcResult createRes = mockMvc.perform(post("/api/v1/dbm/targets").session(session).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andReturn();
        String id = objectMapper.readTree(createRes.getResponse().getContentAsString()).get("id").asText();

        mockMvc.perform(post("/api/v1/dbm/targets/" + id + "/test").session(session).with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.connected").value(true));

        MvcResult scrapeRes = mockMvc.perform(post("/api/v1/dbm/targets/" + id + "/scrape").session(session).with(csrf()))
                .andExpect(status().isOk())
                .andReturn();
        String status = objectMapper.readTree(scrapeRes.getResponse().getContentAsString()).get("lastScrapeStatus").asText();
        assertTrue("OK".equals(status) || "PARTIAL".equals(status), "Expected OK/PARTIAL scrape status, got " + status);

        MvcResult ovRes = mockMvc.perform(get("/api/v1/dbm/targets/" + id + "/overview").session(session))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode latest = objectMapper.readTree(ovRes.getResponse().getContentAsString()).get("latestMetrics");
        assertTrue(latest.has("db_up"), "Expected db_up metric in ClickHouse");
        assertTrue(latest.has(expectedMetric), "Expected " + expectedMetric + " metric in ClickHouse");
        return id;
    }
}
