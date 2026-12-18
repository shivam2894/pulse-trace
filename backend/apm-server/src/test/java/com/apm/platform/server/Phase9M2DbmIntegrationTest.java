package com.apm.platform.server;

import com.apm.platform.controlplane.service.DbmSqlNormalizer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("pgtest")
class Phase9M2DbmIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Value("${POSTGRES_PORT:5433}")
    private int pgPort;

    @Value("${POSTGRES_USER:apm_user}")
    private String pgUser;

    @Value("${POSTGRES_PASSWORD:apm_local_dev_password}")
    private String pgPass;

    @Value("${POSTGRES_DB:apm_control}")
    private String pgDb;

    @Test
    void sqlNormalizerMasksLiteralsAndExtractsTraceparent() {
        String raw = "SELECT * FROM orders WHERE id = 42 AND email = 'alice@example.com' /*traceparent='00-0123456789abcdef0123456789abcdef-1111111111111111-01',route='/orders'*/";
        String norm = DbmSqlNormalizer.normalizeSql(raw);
        assertFalse(norm.contains("42"));
        assertFalse(norm.contains("alice@example.com"));
        assertEquals("0123456789abcdef0123456789abcdef", DbmSqlNormalizer.extractTraceId(raw));
        assertEquals(16, DbmSqlNormalizer.fingerprint(norm).length());
    }

    @Test
    @WithMockUser(username = "admin", roles = {"ADMIN"})
    void postgresTargetEncryptsCredentialsScrapesLiveMetricsAndIsolatesFailures() throws Exception {
        String name = "pg-live-" + UUID.randomUUID().toString().substring(0, 6);
        String body = objectMapper.writeValueAsString(Map.of(
                "engine", "POSTGRESQL",
                "displayName", name,
                "host", "localhost",
                "port", pgPort,
                "databaseName", pgDb,
                "username", pgUser,
                "password", pgPass,
                "scrapeIntervalSec", 15
        ));

        MvcResult createdRes = mockMvc.perform(post("/api/v1/dbm/targets")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andReturn();
        String createdJson = createdRes.getResponse().getContentAsString();
        assertFalse(createdJson.contains(pgPass), "Raw password must never be returned in API responses");
        JsonNode created = objectMapper.readTree(createdJson);
        String targetId = created.path("id").asText();
        assertTrue(created.path("hasPassword").asBoolean());

        // Test connection
        MvcResult testRes = mockMvc.perform(post("/api/v1/dbm/targets/{id}/test", targetId).with(csrf()))
                .andExpect(status().isOk())
                .andReturn();
        assertTrue(objectMapper.readTree(testRes.getResponse().getContentAsString()).path("connected").asBoolean());

        // Trigger immediate scrape and verify ClickHouse metrics + sessions
        MvcResult scrapeRes = mockMvc.perform(post("/api/v1/dbm/targets/{id}/scrape", targetId).with(csrf()))
                .andExpect(status().isOk())
                .andReturn();
        assertEquals("OK", objectMapper.readTree(scrapeRes.getResponse().getContentAsString()).path("lastScrapeStatus").asText());

        MvcResult overviewRes = mockMvc.perform(get("/api/v1/dbm/targets/{id}/overview", targetId))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode overview = objectMapper.readTree(overviewRes.getResponse().getContentAsString());
        assertTrue(overview.path("latestMetrics").has("db.connections.active"));
        assertTrue(overview.path("latestMetrics").has("db.cache.hit_ratio_pct"));

        mockMvc.perform(get("/api/v1/dbm/targets/{id}/sessions", targetId))
                .andExpect(status().isOk());

        // Unreachable target must isolate failure cleanly without affecting healthy targets
        String badName = "pg-bad-" + UUID.randomUUID().toString().substring(0, 6);
        MvcResult badCreated = mockMvc.perform(post("/api/v1/dbm/targets")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "engine", "POSTGRESQL",
                                "displayName", badName,
                                "host", "127.0.0.1",
                                "port", 59999,
                                "databaseName", "postgres",
                                "username", "baduser",
                                "password", "supersecret99"
                        ))))
                .andExpect(status().isCreated())
                .andReturn();
        String badId = objectMapper.readTree(badCreated.getResponse().getContentAsString()).path("id").asText();

        MvcResult badScrape = mockMvc.perform(post("/api/v1/dbm/targets/{id}/scrape", badId).with(csrf()))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode badNode = objectMapper.readTree(badScrape.getResponse().getContentAsString());
        assertEquals("ERROR", badNode.path("lastScrapeStatus").asText());
        assertFalse(badNode.path("lastScrapeError").asText("").contains("supersecret99"));

        // Clean up targets
        mockMvc.perform(delete("/api/v1/dbm/targets/{id}", targetId).with(csrf())).andExpect(status().isNoContent());
        mockMvc.perform(delete("/api/v1/dbm/targets/{id}", badId).with(csrf())).andExpect(status().isNoContent());
    }
}
