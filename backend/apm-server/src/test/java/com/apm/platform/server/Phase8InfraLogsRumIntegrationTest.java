package com.apm.platform.server;

import com.apm.platform.controlplane.service.AuditService;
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
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("pgtest")
class Phase8InfraLogsRumIntegrationTest {

    private static final DateTimeFormatter CH_TS =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS").withZone(ZoneOffset.UTC);

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private ClickHouseProperties clickHouseProperties;

    @Test
    @WithMockUser(username = "admin", roles = {"ADMIN"})
    void infraHostsAndContainersAreQueryableAndCorrelated() throws Exception {
        MvcResult hostsRes = mockMvc.perform(get("/api/v1/infra/hosts"))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode hosts = objectMapper.readTree(hostsRes.getResponse().getContentAsString());
        assertTrue(hosts.isArray());
        assertTrue(hosts.size() >= 1, "Expected live hostmetrics host in ClickHouse");

        String hostName = hosts.get(0).path("hostName").asText();
        assertFalse(hostName.isBlank());

        MvcResult metricsRes = mockMvc.perform(get("/api/v1/infra/hosts/{hostName}/metrics", hostName))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode metrics = objectMapper.readTree(metricsRes.getResponse().getContentAsString());
        assertTrue(metrics.isArray());
        assertTrue(metrics.size() >= 1);

        MvcResult containersRes = mockMvc.perform(get("/api/v1/infra/containers"))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode containers = objectMapper.readTree(containersRes.getResponse().getContentAsString());
        assertTrue(containers.isArray());
        assertTrue(containers.size() >= 1, "Expected live docker_stats containers in ClickHouse");
    }

    @Test
    @WithMockUser(username = "admin", roles = {"ADMIN"})
    void logSearchHistogramTraceCorrelationAndTenantIsolation() throws Exception {
        String traceId = "abcdef1234567890abcdef1234567890";
        String otherTenantTraceId = "11111111222222223333333344444444";
        String marker = "phase8-log-marker-" + UUID.randomUUID();
        String nowStr = CH_TS.format(Instant.now());

        String ownRow = objectMapper.writeValueAsString(Map.of(
                "Timestamp", nowStr,
                "TraceId", traceId,
                "SpanId", "1234567890abcdef",
                "SeverityText", "ERROR",
                "SeverityNumber", 17,
                "ServiceName", "orders-service",
                "Body", "Database timeout on " + marker,
                "ResourceAttributes", Map.of(
                        "pulsetrace.tenant.id", AuditService.DEFAULT_TENANT_ID.toString(),
                        "deployment.environment.name", "prod",
                        "host.name", "pulsetrace-local-host"
                ),
                "LogAttributes", Map.of("order.id", "ORD-8841")
        ));
        String otherTenantRow = objectMapper.writeValueAsString(Map.of(
                "Timestamp", nowStr,
                "TraceId", otherTenantTraceId,
                "SpanId", "fedcba0987654321",
                "SeverityText", "ERROR",
                "SeverityNumber", 17,
                "ServiceName", "secret-service",
                "Body", "Secret cross-tenant log " + marker,
                "ResourceAttributes", Map.of(
                        "pulsetrace.tenant.id", "99999999-9999-9999-9999-999999999999",
                        "deployment.environment.name", "prod"
                ),
                "LogAttributes", Map.of()
        ));
        insertClickHouseRows("INSERT INTO apm_telemetry.otel_logs FORMAT JSONEachRow", ownRow + "\n" + otherTenantRow + "\n");

        MvcResult searchRes = mockMvc.perform(get("/api/v1/logs")
                        .param("search", marker)
                        .param("severity", "ERROR")
                        .param("limit", "20"))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode searchJson = objectMapper.readTree(searchRes.getResponse().getContentAsString());
        assertEquals(1, searchJson.path("totalCount").asInt());
        assertEquals("orders-service", searchJson.path("logs").get(0).path("serviceName").asText());
        assertEquals(traceId, searchJson.path("logs").get(0).path("traceId").asText());

        MvcResult traceLogsRes = mockMvc.perform(get("/api/v1/logs/by-trace/{traceId}", traceId))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode traceLogs = objectMapper.readTree(traceLogsRes.getResponse().getContentAsString());
        assertTrue(traceLogs.size() >= 1);

        // Tenant isolation: querying another tenant's traceId returns empty
        MvcResult crossTenantRes = mockMvc.perform(get("/api/v1/logs/by-trace/{traceId}", otherTenantTraceId))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode crossLogs = objectMapper.readTree(crossTenantRes.getResponse().getContentAsString());
        assertEquals(0, crossLogs.size());

        // Histogram check
        MvcResult histRes = mockMvc.perform(get("/api/v1/logs/histogram").param("service", "orders-service"))
                .andExpect(status().isOk())
                .andReturn();
        assertTrue(objectMapper.readTree(histRes.getResponse().getContentAsString()).isArray());

        // Invalid traceId rejected
        mockMvc.perform(get("/api/v1/logs/by-trace/{traceId}", "not-a-valid-trace"))
                .andExpect(status().isBadRequest());
    }

    @Test
    @WithMockUser(username = "admin", roles = {"ADMIN"})
    void rumIngestRequiresApiKeyScrubsPiiAndComputesVitals() throws Exception {
        // Unauthenticated RUM ingest must be rejected
        mockMvc.perform(post("/api/v1/rum/ingest")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"appName\":\"web\",\"environment\":\"prod\",\"events\":[]}"))
                .andExpect(status().isUnauthorized());

        String appSlug = "rum-test-web-" + UUID.randomUUID().toString().substring(0, 6);
        MvcResult appRes = mockMvc.perform(post("/api/v1/applications")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"RUM Test Web\",\"serviceName\":\"" + appSlug + "\",\"language\":\"browser\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        String appId = objectMapper.readTree(appRes.getResponse().getContentAsString()).path("id").asText();

        MvcResult keyRes = mockMvc.perform(post("/api/v1/applications/{id}/api-keys", appId)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"label\":\"RUM Key\",\"environmentName\":\"prod\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        String rawKey = objectMapper.readTree(keyRes.getResponse().getContentAsString()).path("rawKey").asText();

        String traceId = "1234567890abcdef1234567890abcdef";
        Map<String, Object> pageLoadEvent = new LinkedHashMap<>();
        pageLoadEvent.put("eventType", "page_load");
        pageLoadEvent.put("route", "/services?token=secret123");
        pageLoadEvent.put("urlPath", "/services?password=abc");
        pageLoadEvent.put("ttfbMs", 120.5);
        pageLoadEvent.put("fcpMs", 680.0);
        pageLoadEvent.put("domLoadMs", 950.0);
        pageLoadEvent.put("browserName", "Chrome");
        pageLoadEvent.put("osName", "macOS");
        pageLoadEvent.put("deviceType", "desktop");
        pageLoadEvent.put("sessionId", "sess-1");
        pageLoadEvent.put("traceId", traceId);

        String batchJson = objectMapper.writeValueAsString(Map.of(
                "appName", "pulsetrace-ui",
                "environment", "prod",
                "events", List.of(
                        pageLoadEvent,
                        Map.of(
                                "eventType", "web_vital",
                                "route", "/services",
                                "vitalName", "LCP",
                                "vitalValue", 1850.0,
                                "browserName", "Chrome",
                                "deviceType", "desktop",
                                "sessionId", "sess-1",
                                "traceId", traceId
                        ),
                        Map.of(
                                "eventType", "js_error",
                                "route", "/services",
                                "errorMessage", "TypeError: failed with bearer mysecretjwt",
                                "browserName", "Chrome",
                                "deviceType", "desktop",
                                "sessionId", "sess-1",
                                "traceId", traceId
                        )
                )
        ));

        mockMvc.perform(post("/api/v1/rum/ingest")
                        .header("X-APM-API-Key", rawKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(batchJson))
                .andExpect(status().isAccepted());

        MvcResult overviewRes = mockMvc.perform(get("/api/v1/rum/overview")
                        .with(user("admin").roles("ADMIN"))
                        .param("appName", appSlug))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode overview = objectMapper.readTree(overviewRes.getResponse().getContentAsString());
        assertTrue(overview.path("pageViews").asLong() >= 1);
        assertTrue(overview.path("jsErrors").asLong() >= 1);

        MvcResult errorsRes = mockMvc.perform(get("/api/v1/rum/errors")
                        .with(user("admin").roles("ADMIN"))
                        .param("appName", appSlug))
                .andExpect(status().isOk())
                .andReturn();
        String errorsBody = errorsRes.getResponse().getContentAsString();
        assertFalse(errorsBody.contains("mysecretjwt"), "Sensitive bearer token should be scrubbed");
        assertTrue(errorsBody.contains(traceId), "Expected traceId correlation on RUM error");

        MvcResult signalsRes = mockMvc.perform(get("/api/v1/alerts/signals")
                        .with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk())
                .andReturn();
        String signalsJson = signalsRes.getResponse().getContentAsString();
        assertTrue(signalsJson.contains("HOST_CPU_UTILIZATION_PCT"));
        assertTrue(signalsJson.contains("LOG_ERROR_RATE_PER_MIN"));
        assertTrue(signalsJson.contains("RUM_LCP_P75_MS"));
    }

    private void insertClickHouseRows(String sql, String ndjsonBody) throws Exception {
        String uri = clickHouseProperties.httpBaseUrl() + "/?database="
                + URLEncoder.encode(clickHouseProperties.databaseName(), StandardCharsets.UTF_8)
                + "&query=" + URLEncoder.encode(sql, StandardCharsets.UTF_8);
        HttpRequest.Builder b = HttpRequest.newBuilder()
                .uri(URI.create(uri))
                .header("Content-Type", "application/x-ndjson; charset=utf-8")
                .POST(HttpRequest.BodyPublishers.ofString(ndjsonBody, StandardCharsets.UTF_8));
        if (clickHouseProperties.getUsername() != null && !clickHouseProperties.getUsername().isBlank()) {
            String auth = Base64.getEncoder().encodeToString(
                    (clickHouseProperties.getUsername() + ":" + (clickHouseProperties.getPassword() != null ? clickHouseProperties.getPassword() : ""))
                            .getBytes(StandardCharsets.UTF_8));
            b.header("Authorization", "Basic " + auth);
        }
        HttpResponse<String> resp = HttpClient.newHttpClient().send(b.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        assertTrue(resp.statusCode() < 400, "ClickHouse insert failed: " + resp.body());
    }
}
