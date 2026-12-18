package com.apm.platform.server;

import com.apm.platform.controlplane.service.AuditService;
import com.apm.platform.storage.clickhouse.ClickHouseProperties;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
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
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("pgtest")
class Phase5RollupsAndSamplingTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private ClickHouseProperties clickHouseProperties;

    @Test
    @WithMockUser(username = "test-admin", roles = "ADMIN")
    void multiLevelRollupsEnforceTenantIsolationAndSamplingSemantics() throws Exception {
        String runId = UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        String svc = "p5-svc-" + runId;
        String otherTenant = UUID.randomUUID().toString();
        Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);

        String traceOk = ("d1" + runId + "000000000000000000000000").substring(0, 32);
        String traceErr = ("d2" + runId + "000000000000000000000000").substring(0, 32);
        String traceOther = ("e1" + runId + "000000000000000000000000").substring(0, 32);

        String db = clickHouseProperties.databaseName();
        String insertTraces = "INSERT INTO " + db + ".otel_traces "
                + "(Timestamp, TraceId, SpanId, ParentSpanId, SpanName, SpanKind, ServiceName, "
                + "ResourceAttributes, SpanAttributes, Duration, StatusCode, StatusMessage, "
                + "Events.Timestamp, Events.Name, Events.Attributes) VALUES "
                + "(parseDateTime64BestEffort('" + now.minusSeconds(20) + "', 9), '" + traceOk + "', '1111111111111111', '', 'GET /items', 'Server', '" + svc + "', "
                + "map('pulsetrace.tenant.id', '" + AuditService.DEFAULT_TENANT_ID + "', 'deployment.environment.name', 'prod'), "
                + "map('http.request.method', 'GET', 'http.response.status_code', '200'), 40000000, 'Ok', '', [], [], []), "
                + "(parseDateTime64BestEffort('" + now.minusSeconds(10) + "', 9), '" + traceErr + "', '2222222222222222', '', 'POST /items', 'Server', '" + svc + "', "
                + "map('pulsetrace.tenant.id', '" + AuditService.DEFAULT_TENANT_ID + "', 'deployment.environment.name', 'prod'), "
                + "map('http.request.method', 'POST', 'http.response.status_code', '500'), 160000000, 'Error', '', "
                + "[parseDateTime64BestEffort('" + now.minusSeconds(10) + "', 9)], ['exception'], "
                + "[map('exception.type', 'java.lang.IllegalArgumentException', 'exception.message', 'Bad item')]), "
                + "(parseDateTime64BestEffort('" + now.minusSeconds(5) + "', 9), '" + traceOther + "', '3333333333333333', '', 'GET /items', 'Server', '" + svc + "', "
                + "map('pulsetrace.tenant.id', '" + otherTenant + "', 'deployment.environment.name', 'prod'), "
                + "map('http.request.method', 'GET', 'http.response.status_code', '500'), 90000000, 'Error', '', "
                + "[parseDateTime64BestEffort('" + now.minusSeconds(5) + "', 9)], ['exception'], "
                + "[map('exception.type', 'java.lang.IllegalArgumentException', 'exception.message', 'Other tenant')])";
        executeClickHouse(insertTraces);

        // 15m window -> uses 1m rollup
        MvcResult svc1m = mockMvc.perform(get("/api/v1/telemetry/services")
                        .param("search", svc)
                        .param("environment", "prod")
                        .param("from", now.minus(15, ChronoUnit.MINUTES).toString())
                        .param("to", now.plusSeconds(30).toString()))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode arr1m = objectMapper.readTree(svc1m.getResponse().getContentAsString());
        assertEquals(1, arr1m.size());
        assertEquals(2, arr1m.get(0).get("requestCount").asLong(), "Only default tenant spans counted");
        assertEquals(1, arr1m.get(0).get("errorCount").asLong());
        assertEquals("1m", arr1m.get(0).get("sampling").get("resolutionUsed").asString());
        assertFalse(arr1m.get(0).get("sampling").get("inverseMultiplierApplied").asBoolean());

        // 24h window -> uses 10m rollup
        MvcResult svc10m = mockMvc.perform(get("/api/v1/telemetry/services")
                        .param("search", svc)
                        .param("environment", "prod")
                        .param("from", now.minus(24, ChronoUnit.HOURS).toString())
                        .param("to", now.plusSeconds(30).toString()))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode arr10m = objectMapper.readTree(svc10m.getResponse().getContentAsString());
        assertEquals(2, arr10m.get(0).get("requestCount").asLong());
        assertEquals("10m", arr10m.get(0).get("sampling").get("resolutionUsed").asString());

        // 7d window -> uses 1h rollup
        MvcResult ts1h = mockMvc.perform(get("/api/v1/telemetry/services/timeseries")
                        .param("service", svc)
                        .param("environment", "prod")
                        .param("from", now.minus(7, ChronoUnit.DAYS).toString())
                        .param("to", now.plusSeconds(30).toString()))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode tsJson = objectMapper.readTree(ts1h.getResponse().getContentAsString());
        assertEquals("1h", tsJson.get("sampling").get("resolutionUsed").asString());

        // Error rollup count isolated by tenant
        MvcResult errRes = mockMvc.perform(get("/api/v1/telemetry/errors")
                        .param("service", svc)
                        .param("environment", "prod")
                        .param("from", now.minus(15, ChronoUnit.MINUTES).toString())
                        .param("to", now.plusSeconds(30).toString()))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode errJson = objectMapper.readTree(errRes.getResponse().getContentAsString());
        assertEquals(1, errJson.get("items").size());
        assertEquals(1, errJson.get("items").get(0).get("rollupErrorCount").asLong());
        assertEquals(1, errJson.get("totalRollupErrors").asLong());
        assertFalse(errJson.get("rawScanCapped").asBoolean());
    }

    private void executeClickHouse(String sql) throws Exception {
        HttpClient client = HttpClient.newHttpClient();
        HttpRequest.Builder req = HttpRequest.newBuilder()
                .uri(URI.create(clickHouseProperties.httpBaseUrl() + "/"))
                .POST(HttpRequest.BodyPublishers.ofString(sql, StandardCharsets.UTF_8));
        if (clickHouseProperties.getUsername() != null && !clickHouseProperties.getUsername().isBlank()) {
            String creds = clickHouseProperties.getUsername() + ":" +
                    (clickHouseProperties.getPassword() != null ? clickHouseProperties.getPassword() : "");
            req.header("Authorization", "Basic " + Base64.getEncoder().encodeToString(creds.getBytes(StandardCharsets.UTF_8)));
        }
        HttpResponse<String> resp = client.send(req.build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, resp.statusCode(), "ClickHouse execute failed: " + resp.body());
    }
}
