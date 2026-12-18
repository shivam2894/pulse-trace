package com.apm.platform.server;

import com.apm.platform.controlplane.domain.ApiKeyEntity;
import com.apm.platform.controlplane.repository.ApiKeyRepository;
import com.apm.platform.controlplane.security.Bucket4jRateLimitFilter;
import com.apm.platform.controlplane.service.ApiKeyService;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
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
class M3SecurityAndApiKeyTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private ApiKeyRepository apiKeyRepository;

    @Autowired
    private ApiKeyService apiKeyService;

    @Autowired
    private Bucket4jRateLimitFilter rateLimitFilter;

    @BeforeEach
    void resetRateLimits() {
        rateLimitFilter.clearBucketsForTest();
    }

    @Test
    void managementEndpointsRequireAdminAuthAndLoginSessionWorks() throws Exception {
        mockMvc.perform(get("/api/v1/applications"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));

        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"username":"test-admin","password":"wrong-password"}
                                """))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"));

        MvcResult loginResult = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"username":"test-admin","password":"test-admin-password-123"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.username").value("test-admin"))
                .andExpect(jsonPath("$.authenticated").value(true))
                .andReturn();

        MockHttpSession session = (MockHttpSession) loginResult.getRequest().getSession(false);
        assertNotNull(session);

        mockMvc.perform(get("/api/v1/auth/me").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.username").value("test-admin"));

        mockMvc.perform(get("/api/v1/applications").session(session))
                .andExpect(status().isOk());

        Cookie xsrf = loginResult.getResponse().getCookie("XSRF-TOKEN");
        mockMvc.perform(post("/api/v1/auth/logout").session(session).with(csrf()))
                .andExpect(status().isNoContent());
    }

    @Test
    @WithMockUser(username = "test-admin", roles = "ADMIN")
    void apiKeyLifecycleHashStorageRevocationAndExpiration() throws Exception {
        String svc = "m3-svc-" + UUID.randomUUID().toString().substring(0, 8);
        MvcResult appRes = mockMvc.perform(post("/api/v1/applications").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"M3 App","serviceName":"%s","language":"java"}
                                """.formatted(svc)))
                .andExpect(status().isCreated())
                .andReturn();
        String appId = objectMapper.readTree(appRes.getResponse().getContentAsString()).get("id").asText();

        // Issue key
        MvcResult keyRes = mockMvc.perform(post("/api/v1/applications/{id}/api-keys", appId).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"label":"prod-agent","environmentName":"default"}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.rawKey").isString())
                .andExpect(jsonPath("$.keyPrefix").isString())
                .andReturn();

        JsonNode keyJson = objectMapper.readTree(keyRes.getResponse().getContentAsString());
        String keyId = keyJson.get("id").asText();
        String rawKey = keyJson.get("rawKey").asText();
        assertTrue(rawKey.startsWith("pt_"));

        // Verify DB stores SHA-256 hash, never rawKey
        ApiKeyEntity stored = apiKeyRepository.findById(UUID.fromString(keyId)).orElseThrow();
        assertNotEquals(rawKey, stored.getKeyHash());
        assertEquals(64, stored.getKeyHash().length());
        assertEquals(ApiKeyService.sha256Hex(rawKey), stored.getKeyHash());

        // List endpoint masks rawKey
        mockMvc.perform(get("/api/v1/applications/{id}/api-keys", appId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].rawKey").doesNotExist())
                .andExpect(jsonPath("$[0].keyPrefix").value(stored.getKeyPrefix()));

        // Authenticate works while active
        assertTrue(apiKeyService.authenticate(rawKey).isPresent());
        assertTrue(apiKeyService.authenticate("pt_invalid_key").isEmpty());

        // Revoke -> authenticate fails immediately
        mockMvc.perform(post("/api/v1/api-keys/{id}/revoke", keyId).with(csrf()))
                .andExpect(status().isNoContent());
        assertTrue(apiKeyService.authenticate(rawKey).isEmpty());

        // Expired key -> authenticate fails
        String expiredPast = Instant.now().minus(1, ChronoUnit.HOURS).toString();
        MvcResult expRes = mockMvc.perform(post("/api/v1/applications/{id}/api-keys", appId).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"label":"expired-key","expiresAt":"%s"}
                                """.formatted(expiredPast)))
                .andExpect(status().isCreated())
                .andReturn();
        String expiredRaw = objectMapper.readTree(expRes.getResponse().getContentAsString()).get("rawKey").asText();
        assertTrue(apiKeyService.authenticate(expiredRaw).isEmpty());
    }

    @Test
    void agentEndpointRejectsMissingKeyAndEnforcesRateLimit() throws Exception {
        mockMvc.perform(get("/api/v1/agents/config").param("serviceName", "any").param("environment", "default"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_API_KEY"));

        // Register a valid application + API key; pgtest rate limit is 50/min, so 51st authenticated request returns 429
        String serviceName = "rate-limit-app-" + UUID.randomUUID().toString().substring(0, 8);
        MvcResult appRes = mockMvc.perform(post("/api/v1/applications").with(user("admin").roles("ADMIN")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"RateLimit App","serviceName":"%s","language":"java"}
                                """.formatted(serviceName)))
                .andExpect(status().isCreated())
                .andReturn();
        String appId = objectMapper.readTree(appRes.getResponse().getContentAsString()).get("id").asText();

        MvcResult keyRes = mockMvc.perform(post("/api/v1/applications/{id}/api-keys", appId).with(user("admin").roles("ADMIN")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"label":"rate-limit-key"}
                                """))
                .andExpect(status().isCreated())
                .andReturn();
        String rawKey = objectMapper.readTree(keyRes.getResponse().getContentAsString()).get("rawKey").asText();

        for (int i = 0; i < 50; i++) {
            mockMvc.perform(get("/api/v1/agents/config")
                            .header("X-APM-API-Key", rawKey)
                            .param("serviceName", serviceName)
                            .param("environment", "default"))
                    .andExpect(status().isOk());
        }
        mockMvc.perform(get("/api/v1/agents/config")
                        .header("X-APM-API-Key", rawKey)
                        .param("serviceName", serviceName)
                        .param("environment", "default"))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"))
                .andExpect(jsonPath("$.code").value("RATE_LIMIT_EXCEEDED"));
    }
}
