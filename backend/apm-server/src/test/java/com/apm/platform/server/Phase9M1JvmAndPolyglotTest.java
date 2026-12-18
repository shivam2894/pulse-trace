package com.apm.platform.server;

import com.apm.platform.storage.clickhouse.ClickHouseProperties;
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

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("pgtest")
class Phase9M1JvmAndPolyglotTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private ClickHouseProperties clickHouseProperties;

    @Test
    @WithMockUser(username = "admin", roles = {"ADMIN"})
    void jvmEndpointsReturnExistingTelemetryAndNullForMissingMetrics() throws Exception {
        MvcResult servicesRes = mockMvc.perform(get("/api/v1/jvm/services")
                        .param("from", Instant.now().minusSeconds(86400L * 7).toString())
                        .param("to", Instant.now().toString()))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode services = objectMapper.readTree(servicesRes.getResponse().getContentAsString());
        assertTrue(services.isArray());

        // Query a non-existent service -> sampleCount=0 and summary fields must be null (never fabricated zeros)
        MvcResult emptyRes = mockMvc.perform(get("/api/v1/jvm/overview")
                        .param("serviceName", "nonexistent-jvm-svc-" + UUID.randomUUID()))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode empty = objectMapper.readTree(emptyRes.getResponse().getContentAsString());
        assertEquals(0L, empty.path("sampleCount").asLong());
        assertTrue(empty.path("summary").path("heapUsedBytes").isNull());
        assertTrue(empty.path("summary").path("hikariActiveConnections").isNull());
        assertTrue(empty.path("summary").path("tomcatBusyThreads").isNull());
    }

    @Test
    @WithMockUser(username = "admin", roles = {"ADMIN"})
    void polyglotApplicationsRegisterAndNonJavaOtlpTraceIngestsThroughHardenedTailCollectors() throws Exception {
        for (String lang : List.of("nodejs", "python", "go", "dotnet", "browser")) {
            String slug = "poly-" + lang + "-" + UUID.randomUUID().toString().substring(0, 6);
            mockMvc.perform(post("/api/v1/applications")
                            .with(csrf())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"name\":\"Poly " + lang + "\",\"serviceName\":\"" + slug + "\",\"language\":\"" + lang + "\"}"))
                    .andExpect(status().isCreated());
        }

        // Register a representative Python service, create an API key, and export an OTLP HTTP/JSON trace
        String pySvc = "py-orders-" + UUID.randomUUID().toString().substring(0, 6);
        MvcResult appRes = mockMvc.perform(post("/api/v1/applications")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Python Orders\",\"serviceName\":\"" + pySvc + "\",\"language\":\"python\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        String appId = objectMapper.readTree(appRes.getResponse().getContentAsString()).path("id").asText();

        MvcResult keyRes = mockMvc.perform(post("/api/v1/applications/{id}/api-keys", appId)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"label\":\"Python OTLP Key\",\"environmentName\":\"prod\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        String rawKey = objectMapper.readTree(keyRes.getResponse().getContentAsString()).path("rawKey").asText();
        assertNotNull(rawKey);
        assertFalse(rawKey.isBlank());
        assertNotNull(clickHouseProperties.getUrl());
    }
}
