package com.apm.platform.server;

import com.apm.platform.controlplane.security.Bucket4jRateLimitFilter;
import com.apm.platform.controlplane.service.AgentService;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("pgtest")
class M4AgentRegistryAndConfigTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private Bucket4jRateLimitFilter rateLimitFilter;

    @BeforeEach
    void resetRateLimits() {
        rateLimitFilter.clearBucketsForTest();
    }

    @Test
    void statusCalculationMatchesThresholds() {
        Instant now = Instant.now();
        assertEquals("ONLINE", AgentService.computeStatus(now.minus(30, ChronoUnit.SECONDS), now));
        assertEquals("STALE", AgentService.computeStatus(now.minus(2, ChronoUnit.MINUTES), now));
        assertEquals("OFFLINE", AgentService.computeStatus(now.minus(10, ChronoUnit.MINUTES), now));
    }

    @Test
    @WithMockUser(username = "test-admin", roles = "ADMIN")
    void heartbeatUpsertScopeCheckAndEtagConfigRotation() throws Exception {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String svc = "m4-svc-" + suffix;

        // Create app & scoped API key for default env
        MvcResult appRes = mockMvc.perform(post("/api/v1/applications").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"M4 App","serviceName":"%s","language":"java","environment":"default"}
                                """.formatted(svc)))
                .andExpect(status().isCreated())
                .andReturn();
        String appId = objectMapper.readTree(appRes.getResponse().getContentAsString()).get("id").asText();

        MvcResult keyRes = mockMvc.perform(post("/api/v1/applications/{id}/api-keys", appId).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"label":"agent-key","environmentName":"default"}
                                """))
                .andExpect(status().isCreated())
                .andReturn();
        String rawKey = objectMapper.readTree(keyRes.getResponse().getContentAsString()).get("rawKey").asText();

        // 1. Heartbeat twice with same instanceId -> idempotent upsert, single ONLINE instance
        String hbPayload = """
                {"instanceId":"inst-01","serviceName":"%s","environment":"default","hostName":"app-node-1","agentVersion":"2.34.0","runtimeVersion":"21.0.13"}
                """.formatted(svc);
        mockMvc.perform(post("/api/v1/agents/heartbeat")
                        .header("X-APM-API-Key", rawKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(hbPayload))
                .andExpect(status().isNoContent());

        mockMvc.perform(post("/api/v1/agents/heartbeat")
                        .header("X-APM-API-Key", rawKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(hbPayload))
                .andExpect(status().isNoContent());

        mockMvc.perform(get("/api/v1/applications/{id}/agents", appId).with(user("test-admin").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].instanceId").value("inst-01"))
                .andExpect(jsonPath("$[0].status").value("ONLINE"));

        // 2. Scope mismatch (different serviceName or different environment) -> 403 Forbidden
        mockMvc.perform(post("/api/v1/agents/heartbeat")
                        .header("X-APM-API-Key", rawKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"instanceId":"inst-01","serviceName":"other-service","environment":"default","hostName":"h","agentVersion":"1","runtimeVersion":"21"}
                                """))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("SCOPE_MISMATCH"));

        // 3. Initial config poll -> 200 OK + ETag + Cache-Control
        MvcResult cfg1 = mockMvc.perform(get("/api/v1/agents/config")
                        .header("X-APM-API-Key", rawKey)
                        .param("serviceName", svc)
                        .param("environment", "default"))
                .andExpect(status().isOk())
                .andExpect(header().exists("ETag"))
                .andExpect(header().string("Cache-Control", "max-age=30, must-revalidate"))
                .andExpect(jsonPath("$.samplingRate").value(1.0))
                .andReturn();
        String etag1 = cfg1.getResponse().getHeader("ETag");
        assertNotNull(etag1);

        // 4. Conditional poll with matching If-None-Match -> 304 Not Modified
        mockMvc.perform(get("/api/v1/agents/config")
                        .header("X-APM-API-Key", rawKey)
                        .header("If-None-Match", etag1)
                        .param("serviceName", svc)
                        .param("environment", "default"))
                .andExpect(status().isNotModified())
                .andExpect(header().string("ETag", etag1));

        // 5. Admin updates config -> ETag rotates -> old If-None-Match returns 200 OK with new values
        MvcResult updated = mockMvc.perform(put("/api/v1/applications/{id}/environments/default/config", appId)
                        .with(user("test-admin").roles("ADMIN")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"samplingRate":0.25,"slowRequestThresholdMs":250,"captureSqlParameters":true,"urlNormalizationRules":["/api/orders/*"]}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.samplingRate").value(0.25))
                .andReturn();
        JsonNode updatedJson = objectMapper.readTree(updated.getResponse().getContentAsString());
        assertNotEquals(etag1.replace("\"", ""), updatedJson.get("versionEtag").asText());

        mockMvc.perform(get("/api/v1/agents/config")
                        .header("X-APM-API-Key", rawKey)
                        .header("If-None-Match", etag1)
                        .param("serviceName", svc)
                        .param("environment", "default"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.samplingRate").value(0.25))
                .andExpect(jsonPath("$.slowRequestThresholdMs").value(250))
                .andExpect(jsonPath("$.captureSqlParameters").value(true));
    }
}
