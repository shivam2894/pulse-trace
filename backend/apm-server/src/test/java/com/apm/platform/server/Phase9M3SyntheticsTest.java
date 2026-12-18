package com.apm.platform.server;

import com.apm.platform.controlplane.service.AuditService;
import com.apm.platform.controlplane.service.SyntheticUrlValidator;
import com.apm.platform.storage.clickhouse.ClickHouseSyntheticService;
import com.apm.platform.storage.clickhouse.SyntheticDtos.SyntheticRunRecord;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("pgtest")
class Phase9M3SyntheticsTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private ClickHouseSyntheticService clickHouseSynthetic;

    @Test
    void ssrfValidatorBlocksInternalAndMetadataTargetsWhileAllowingExactDevAllowlist() {
        SyntheticUrlValidator prodValidator = new SyntheticUrlValidator("");
        assertThrows(IllegalArgumentException.class, () -> prodValidator.validate("http://127.0.0.1:8080/health"));
        assertThrows(IllegalArgumentException.class, () -> prodValidator.validate("http://169.254.169.254/latest/meta-data"));
        assertThrows(IllegalArgumentException.class, () -> prodValidator.validate("http://10.0.0.5/admin"));
        assertThrows(IllegalArgumentException.class, () -> prodValidator.validate("http://[::1]:8080/"));
        assertThrows(IllegalArgumentException.class, () -> prodValidator.validate("file:///etc/passwd"));
        assertThrows(IllegalArgumentException.class, () -> prodValidator.validate("http://localhost:5433/"));

        SyntheticUrlValidator devValidator = new SyntheticUrlValidator("host.docker.internal:5173");
        assertDoesNotThrow(() -> devValidator.validate("http://host.docker.internal:5173/"));
        assertThrows(IllegalArgumentException.class, () -> devValidator.validate("http://host.docker.internal:8080/"));
    }

    @Test
    @WithMockUser(username = "admin", roles = {"ADMIN"})
    void monitorCrudBlocksSsrfMasksHeadersAndIntegratesWithPhase7Alerting() throws Exception {
        // 1. SSRF URL rejected with 400
        mockMvc.perform(post("/api/v1/synthetics/monitors")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "name", "ssrf-bad",
                                "monitorType", "HTTP",
                                "targetUrl", "http://169.254.169.254/latest/meta-data"
                        ))))
                .andExpect(status().isBadRequest());

        // 2. Create valid monitor with encrypted secret header
        String monName = "synth-mon-" + UUID.randomUUID().toString().substring(0, 6);
        MvcResult createdRes = mockMvc.perform(post("/api/v1/synthetics/monitors")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "name", monName,
                                "monitorType", "HTTP",
                                "targetUrl", "https://93.184.216.34/health",
                                "headers", Map.of("Authorization", "Bearer topsecret-synth-tok"),
                                "assertions", Map.of("expectedStatus", 200)
                        ))))
                .andExpect(status().isCreated())
                .andReturn();
        String createdBody = createdRes.getResponse().getContentAsString();
        assertFalse(createdBody.contains("topsecret-synth-tok"), "Encrypted headers must never be returned");
        JsonNode created = objectMapper.readTree(createdBody);
        String monId = created.path("id").asText();
        assertTrue(created.path("hasCustomHeaders").asBoolean());

        // 3. Record failed synthetic run in ClickHouse and verify stats + Phase 7 alert firing
        clickHouseSynthetic.recordRun(new SyntheticRunRecord(
                AuditService.DEFAULT_TENANT_ID.toString(),
                monId, monName, "HTTP", "https://93.184.216.34/health",
                UUID.randomUUID().toString(), "FAIL", "ASSERTION_STATUS", 320.0, 503,
                "[{\"step\":\"status\",\"passed\":false}]", "[]",
                "0123456789abcdef0123456789abcdef", Instant.now().minusSeconds(15)
        ));

        MvcResult runsRes = mockMvc.perform(get("/api/v1/synthetics/monitors/{id}/runs", monId))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode stats = objectMapper.readTree(runsRes.getResponse().getContentAsString());
        assertEquals(1L, stats.path("totalRuns").asLong());
        assertEquals(0.0, stats.path("uptimePct").asDouble(), 0.1);

        // 4. Verify Phase 7 alert signal registration & evaluation on SYNTHETIC_FAILURE_RATE
        String signalsBody = mockMvc.perform(get("/api/v1/alerts/signals"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertTrue(signalsBody.contains("SYNTHETIC_FAILURE_RATE"));
        assertTrue(signalsBody.contains("SYNTHETIC_P95_LATENCY_MS"));

        MvcResult ruleRes = mockMvc.perform(post("/api/v1/alerts/rules")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.ofEntries(
                                Map.entry("name", "Synth Fail Alert " + monName),
                                Map.entry("ruleType", "THRESHOLD"),
                                Map.entry("metric", "SYNTHETIC_FAILURE_RATE"),
                                Map.entry("serviceName", monName),
                                Map.entry("aggregationWindowSeconds", 600),
                                Map.entry("evaluationIntervalSeconds", 60),
                                Map.entry("operator", "GT"),
                                Map.entry("threshold", 10.0),
                                Map.entry("consecutiveBreaches", 1),
                                Map.entry("severity", "CRITICAL"),
                                Map.entry("cooldownSeconds", 3600)
                        ))))
                .andExpect(status().isCreated())
                .andReturn();
        String ruleId = objectMapper.readTree(ruleRes.getResponse().getContentAsString()).path("id").asText();

        MvcResult evalRes = mockMvc.perform(post("/api/v1/alerts/rules/{id}/evaluate", ruleId).with(csrf()))
                .andExpect(status().isOk())
                .andReturn();
        assertEquals("FIRING", objectMapper.readTree(evalRes.getResponse().getContentAsString()).path("status").asText());

        // Cleanup
        mockMvc.perform(delete("/api/v1/alerts/rules/{id}", ruleId).with(csrf())).andExpect(status().isNoContent());
        mockMvc.perform(delete("/api/v1/synthetics/monitors/{id}", monId).with(csrf())).andExpect(status().isNoContent());
    }
}
