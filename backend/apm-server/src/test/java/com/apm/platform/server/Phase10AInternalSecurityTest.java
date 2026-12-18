package com.apm.platform.server;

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

import java.util.UUID;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("pgtest")
class Phase10AInternalSecurityTest {

    private static final String VALID_OTLP_SECRET = "test-internal-otlp-secret-10a";
    private static final String VALID_AM_SECRET = "test-alertmanager-sink-secret-10a";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    @WithMockUser(username = "test-admin", roles = "ADMIN")
    void internalOtlpAuthRequiresValidInternalSecret() throws Exception {
        String svc = "p10a-otlp-" + UUID.randomUUID().toString().substring(0, 8);
        MvcResult appRes = mockMvc.perform(post("/api/v1/applications").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"P10A OTLP App\",\"serviceName\":\"" + svc + "\",\"language\":\"java\",\"environment\":\"default\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        String appId = objectMapper.readTree(appRes.getResponse().getContentAsString()).get("id").asString();

        MvcResult keyRes = mockMvc.perform(post("/api/v1/applications/" + appId + "/api-keys").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"label\":\"p10a-key\",\"environmentName\":\"default\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        JsonNode keyJson = objectMapper.readTree(keyRes.getResponse().getContentAsString());
        String rawKey = keyJson.get("rawKey").asString();

        // 1. Missing internal secret -> 401 even with valid API key
        mockMvc.perform(post("/api/v1/internal/auth/otlp/v1/traces")
                        .header("X-APM-API-Key", rawKey))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_INTERNAL_CREDENTIALS"));

        // 2. Invalid internal secret -> 401 even with valid API key
        mockMvc.perform(post("/api/v1/internal/auth/otlp/v1/traces")
                        .header("X-PulseTrace-Internal-Secret", "wrong-secret")
                        .header("X-APM-API-Key", rawKey))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_INTERNAL_CREDENTIALS"));

        // 3. Using Alertmanager secret on OTLP internal auth -> 401
        mockMvc.perform(post("/api/v1/internal/auth/otlp/v1/traces")
                        .header("X-PulseTrace-Internal-Secret", VALID_AM_SECRET)
                        .header("X-APM-API-Key", rawKey))
                .andExpect(status().isUnauthorized());

        // 4. Valid internal secret + valid API key -> 200
        mockMvc.perform(post("/api/v1/internal/auth/otlp/v1/traces")
                        .header("X-PulseTrace-Internal-Secret", VALID_OTLP_SECRET)
                        .header("X-APM-API-Key", rawKey))
                .andExpect(status().isOk())
                .andExpect(header().string("X-PulseTrace-Application-Id", appId));
    }

    @Test
    void alertmanagerSinkRequiresAuthValidatesPayloadAndDeduplicates() throws Exception {
        String fp = "fp-" + UUID.randomUUID().toString().substring(0, 8);
        String payload = """
                {
                  "status": "firing",
                  "alerts": [
                    {
                      "status": "firing",
                      "labels": { "alertname": "HighErrorRate", "service": "orders" },
                      "startsAt": "2026-12-16T10:00:00Z",
                      "fingerprint": "%s"
                    }
                  ]
                }
                """.formatted(fp);

        // 1. Missing credential -> 401
        mockMvc.perform(post("/api/v1/alerts/internal/alertmanager-sink")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isUnauthorized());

        // 2. Invalid Bearer credential -> 401
        mockMvc.perform(post("/api/v1/alerts/internal/alertmanager-sink")
                        .header("Authorization", "Bearer wrong-am-secret")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isUnauthorized());

        // 3. Using OTLP internal secret on Alertmanager sink -> 401
        mockMvc.perform(post("/api/v1/alerts/internal/alertmanager-sink")
                        .header("Authorization", "Bearer " + VALID_OTLP_SECRET)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isUnauthorized());

        // 4. Malformed payload with valid credential -> 400
        mockMvc.perform(post("/api/v1/alerts/internal/alertmanager-sink")
                        .header("Authorization", "Bearer " + VALID_AM_SECRET)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"firing\",\"alerts\":[]}"))
                .andExpect(status().isBadRequest());

        // 5. Valid Bearer credential -> 200, accepted=1, deduplicated=0
        mockMvc.perform(post("/api/v1/alerts/internal/alertmanager-sink")
                        .header("Authorization", "Bearer " + VALID_AM_SECRET)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ok"))
                .andExpect(jsonPath("$.accepted").value(1))
                .andExpect(jsonPath("$.deduplicated").value(0));

        // 6. Duplicate callback -> 200, accepted=0, deduplicated=1
        mockMvc.perform(post("/api/v1/alerts/internal/alertmanager-sink")
                        .header("X-PulseTrace-Alertmanager-Secret", VALID_AM_SECRET)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ok"))
                .andExpect(jsonPath("$.accepted").value(0))
                .andExpect(jsonPath("$.deduplicated").value(1));
    }
}
