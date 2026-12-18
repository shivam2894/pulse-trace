package com.apm.platform.server;

import com.apm.platform.controlplane.domain.AuditEventEntity;
import com.apm.platform.controlplane.repository.AuditEventRepository;
import com.apm.platform.controlplane.service.AuditService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("pgtest")
class Phase10AAuditTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private AuditService auditService;

    @Autowired
    private AuditEventRepository auditEventRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void auditEndpointRequiresAdminAuth() throws Exception {
        mockMvc.perform(get("/api/v1/audit"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void sanitizeDetailsRedactsSecretsAndTruncatesLongValues() {
        Map<String, Object> raw = new LinkedHashMap<>();
        raw.put("displayName", "primary-pg");
        raw.put("password", "super-secret-pw");
        raw.put("apiKey", "pt_123456");
        raw.put("nested", Map.of("authorization", "Bearer xyz", "safeField", "ok"));
        raw.put("longText", "a".repeat(600));

        Map<String, Object> sanitized = AuditService.sanitizeDetails(raw);
        assertEquals("primary-pg", sanitized.get("displayName"));
        assertEquals("[REDACTED]", sanitized.get("password"));
        assertEquals("[REDACTED]", sanitized.get("apiKey"));
        @SuppressWarnings("unchecked")
        Map<String, Object> nested = (Map<String, Object>) sanitized.get("nested");
        assertEquals("[REDACTED]", nested.get("authorization"));
        assertEquals("ok", nested.get("safeField"));
        assertTrue(sanitized.get("longText").toString().endsWith("...[truncated]"));
    }

    @Test
    void loginSuccessFailureAndLogoutAreAuditedWithoutPasswords() throws Exception {
        String wrongPw = "wrong-password-never-stored";
        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"test-admin\",\"password\":\"" + wrongPw + "\"}"))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"test-admin\",\"password\":\"test-admin-password-123\"}"))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/auth/logout").with(csrf()))
                .andExpect(status().isNoContent());

        var recent = auditEventRepository.findTop50ByTenantIdOrderByCreatedAtDesc(AuditService.DEFAULT_TENANT_ID);
        assertTrue(recent.stream().anyMatch(e -> "AUTH_LOGIN_FAILURE".equals(e.getAction())
                && "FAILURE".equals(e.getOutcome())));
        assertTrue(recent.stream().anyMatch(e -> "AUTH_LOGIN_SUCCESS".equals(e.getAction())
                && "SUCCESS".equals(e.getOutcome())));
        assertTrue(recent.stream().anyMatch(e -> "AUTH_LOGOUT".equals(e.getAction())));

        for (AuditEventEntity e : recent) {
            if (e.getDetailsJson() != null) {
                String json = objectMapper.writeValueAsString(e.getDetailsJson());
                assertFalse(json.contains(wrongPw));
                assertFalse(json.contains("test-admin-password-123"));
            }
        }
    }

    @Test
    @WithMockUser(username = "audit-tester", roles = "ADMIN")
    void dbmSyntheticsAlertingMutationsAreAuditedAndQueryableWithAppendOnlyGuard() throws Exception {
        String suffix = UUID.randomUUID().toString().substring(0, 8);

        // DBM CRUD + password rotation + enable toggle
        MvcResult dbmRes = mockMvc.perform(post("/api/v1/dbm/targets").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "engine": "POSTGRESQL",
                                  "displayName": "audit-pg-%s",
                                  "host": "127.0.0.1",
                                  "port": 5433,
                                  "databaseName": "apm_control",
                                  "username": "apm_user",
                                  "password": "secret-db-password-1",
                                  "scrapeIntervalSec": 30,
                                  "enabled": true
                                }
                                """.formatted(suffix)))
                .andExpect(status().isCreated())
                .andReturn();
        String dbmId = objectMapper.readTree(dbmRes.getResponse().getContentAsString()).get("id").asString();

        mockMvc.perform(put("/api/v1/dbm/targets/" + dbmId).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"password\":\"secret-db-password-2\",\"enabled\":false}"))
                .andExpect(status().isOk());

        mockMvc.perform(delete("/api/v1/dbm/targets/" + dbmId).with(csrf()))
                .andExpect(status().isNoContent());

        // Synthetic CRUD + secret header
        MvcResult synRes = mockMvc.perform(post("/api/v1/synthetics/monitors").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "name": "audit-syn-%s",
                                  "monitorType": "HTTP",
                                  "targetUrl": "https://example.com/health",
                                  "httpMethod": "GET",
                                  "headers": {"X-Api-Secret": "super-secret-hdr"},
                                  "scheduleIntervalSec": 60,
                                  "timeoutMs": 5000,
                                  "enabled": true
                                }
                                """.formatted(suffix)))
                .andExpect(status().isCreated())
                .andReturn();
        String synId = objectMapper.readTree(synRes.getResponse().getContentAsString()).get("id").asString();

        mockMvc.perform(put("/api/v1/synthetics/monitors/" + synId).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":false}"))
                .andExpect(status().isOk());

        mockMvc.perform(delete("/api/v1/synthetics/monitors/" + synId).with(csrf()))
                .andExpect(status().isNoContent());

        // Alert rule + notification channel CRUD
        MvcResult ruleRes = mockMvc.perform(post("/api/v1/alerts/rules").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "name": "audit-rule-%s",
                                  "ruleType": "THRESHOLD",
                                  "metric": "ERROR_RATE",
                                  "operator": "GT",
                                  "threshold": 5.0,
                                  "severity": "WARNING",
                                  "evaluationWindowSeconds": 60,
                                  "consecutiveBreaches": 1,
                                  "enabled": true
                                }
                                """.formatted(suffix)))
                .andExpect(status().isCreated())
                .andReturn();
        String ruleId = objectMapper.readTree(ruleRes.getResponse().getContentAsString()).get("id").asString();

        mockMvc.perform(delete("/api/v1/alerts/rules/" + ruleId).with(csrf()))
                .andExpect(status().isNoContent());

        MvcResult chRes = mockMvc.perform(post("/api/v1/notifications/channels").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "name": "audit-ch-%s",
                                  "channelType": "WEBHOOK",
                                  "config": {"url": "https://example.com/hook"}
                                }
                                """.formatted(suffix)))
                .andExpect(status().isCreated())
                .andReturn();
        String chId = objectMapper.readTree(chRes.getResponse().getContentAsString()).get("id").asString();

        mockMvc.perform(delete("/api/v1/notifications/channels/" + chId).with(csrf()))
                .andExpect(status().isNoContent());

        // Query Audit API with filters and pagination
        MvcResult auditRes = mockMvc.perform(get("/api/v1/audit")
                        .param("actor", "audit-tester")
                        .param("page", "0")
                        .param("size", "20"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isArray())
                .andExpect(jsonPath("$.totalElements").isNumber())
                .andReturn();

        String body = auditRes.getResponse().getContentAsString();
        assertFalse(body.contains("secret-db-password-1"));
        assertFalse(body.contains("secret-db-password-2"));
        assertFalse(body.contains("super-secret-hdr"));

        JsonNode items = objectMapper.readTree(body).get("items");
        assertTrue(items.size() >= 8);
        String firstId = items.get(0).get("id").asString();

        // Append-only trigger check: UPDATE or DELETE on audit_events must fail
        assertThrows(Exception.class, () ->
                jdbcTemplate.update("UPDATE audit_events SET action = 'TAMPERED' WHERE id = ?::uuid", firstId));
        assertThrows(Exception.class, () ->
                jdbcTemplate.update("DELETE FROM audit_events WHERE id = ?::uuid", firstId));
    }
}
