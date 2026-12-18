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
class Phase4ErrorsAndComparisonIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private ClickHouseProperties clickHouseProperties;

    @Test
    @WithMockUser(username = "test-admin", roles = "ADMIN")
    void errorGroupingCulpritTenantIsolationAndDayBeforeComparisonWorkEndToEnd() throws Exception {
        String runId = UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        String svc = "p4-svc-" + runId;
        String otherTenant = UUID.randomUUID().toString();
        Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        Instant yesterday = now.minus(24, ChronoUnit.HOURS);

        String trace1 = ("a1" + runId + "000000000000000000000000").substring(0, 32);
        String trace2 = ("a2" + runId + "000000000000000000000000").substring(0, 32);
        String traceOther = ("b1" + runId + "000000000000000000000000").substring(0, 32);
        String tracePrev = ("c1" + runId + "000000000000000000000000").substring(0, 32);

        String stack = "java.lang.IllegalStateException: Order 123 failed\\n"
                + "\\tat org.springframework.web.servlet.FrameworkServlet.service(FrameworkServlet.java:885)\\n"
                + "\\tat com.pulsetrace.demo.OrderController.checkout(OrderController.java:77)\\n";

        String db = clickHouseProperties.databaseName();
        String insertSql = "INSERT INTO " + db + ".otel_traces "
                + "(Timestamp, TraceId, SpanId, ParentSpanId, SpanName, SpanKind, ServiceName, "
                + "ResourceAttributes, SpanAttributes, Duration, StatusCode, StatusMessage, "
                + "Events.Timestamp, Events.Name, Events.Attributes) VALUES "
                // 2 dynamic occurrences of same error for default tenant -> must group into 1
                + "(parseDateTime64BestEffort('" + now.minusSeconds(30) + "', 9), '" + trace1 + "', '1111111111111111', '', 'POST /checkout', 'Server', '" + svc + "', "
                + "map('pulsetrace.tenant.id', '" + AuditService.DEFAULT_TENANT_ID + "', 'deployment.environment.name', 'prod'), "
                + "map('http.request.method', 'POST', 'http.route', '/checkout', 'http.response.status_code', '500'), "
                + "120000000, 'Error', '', "
                + "[parseDateTime64BestEffort('" + now.minusSeconds(30) + "', 9)], ['exception'], "
                + "[map('exception.type', 'java.lang.IllegalStateException', 'exception.message', 'Order 1001 failed', 'exception.stacktrace', '" + stack + "')]), "
                + "(parseDateTime64BestEffort('" + now.minusSeconds(10) + "', 9), '" + trace2 + "', '2222222222222222', '', 'POST /checkout', 'Server', '" + svc + "', "
                + "map('pulsetrace.tenant.id', '" + AuditService.DEFAULT_TENANT_ID + "', 'deployment.environment.name', 'prod'), "
                + "map('http.request.method', 'POST', 'http.route', '/checkout', 'http.response.status_code', '500'), "
                + "80000000, 'Error', '', "
                + "[parseDateTime64BestEffort('" + now.minusSeconds(10) + "', 9)], ['exception'], "
                + "[map('exception.type', 'java.lang.IllegalStateException', 'exception.message', 'Order 9942 failed', 'exception.stacktrace', '" + stack + "')]), "
                // Other tenant error -> must be isolated
                + "(parseDateTime64BestEffort('" + now.minusSeconds(5) + "', 9), '" + traceOther + "', '3333333333333333', '', 'POST /checkout', 'Server', '" + svc + "', "
                + "map('pulsetrace.tenant.id', '" + otherTenant + "', 'deployment.environment.name', 'prod'), "
                + "map('http.request.method', 'POST'), 50000000, 'Error', 'Other tenant error', [], [], []), "
                // Yesterday baseline span -> for Day-before comparison
                + "(parseDateTime64BestEffort('" + yesterday.minusSeconds(15) + "', 9), '" + tracePrev + "', '4444444444444444', '', 'POST /checkout', 'Server', '" + svc + "', "
                + "map('pulsetrace.tenant.id', '" + AuditService.DEFAULT_TENANT_ID + "', 'deployment.environment.name', 'prod'), "
                + "map('http.request.method', 'POST'), 50000000, 'Ok', '', [], [], [])";

        executeClickHouseInsert(insertSql);

        String fromIso = now.minus(15, ChronoUnit.MINUTES).toString();
        String toIso = now.plusSeconds(30).toString();

        // 1. Error grouping & tenant isolation
        MvcResult errRes = mockMvc.perform(get("/api/v1/telemetry/errors")
                        .param("service", svc)
                        .param("environment", "prod")
                        .param("from", fromIso)
                        .param("to", toIso)
                        .param("limit", "10"))
                .andExpect(status().isOk())
                .andReturn();

        JsonNode errJson = objectMapper.readTree(errRes.getResponse().getContentAsString());
        JsonNode items = errJson.get("items");
        assertEquals(1, items.size(), "Two dynamic errors should collapse into one group and exclude other tenant");
        JsonNode group = items.get(0);
        assertEquals(2, group.get("occurrenceCount").asInt());
        assertEquals(2, group.get("affectedTracesCount").asInt());
        assertEquals("IDENTIFIED", group.get("culpritStatus").asString());
        assertEquals("OrderController.checkout(OrderController.java:77)", group.get("culprit").asString());
        String fp = group.get("fingerprint").asString();

        // 2. Error group detail + stack frames + occurrences
        MvcResult detailRes = mockMvc.perform(get("/api/v1/telemetry/errors/" + fp)
                        .param("service", svc)
                        .param("environment", "prod")
                        .param("from", fromIso)
                        .param("to", toIso))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode detail = objectMapper.readTree(detailRes.getResponse().getContentAsString());
        assertEquals(2, detail.get("occurrences").size());
        assertEquals(2, detail.get("stackFrames").size());
        assertTrue(detail.get("stackFrames").get(0).get("libraryFrame").asBoolean());
        assertTrue(detail.get("stackFrames").get(1).get("culprit").asBoolean());

        // 3. Day-before comparison on /services
        MvcResult svcRes = mockMvc.perform(get("/api/v1/telemetry/services")
                        .param("search", svc)
                        .param("environment", "prod")
                        .param("from", fromIso)
                        .param("to", toIso)
                        .param("compareDayBefore", "true"))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode svcList = objectMapper.readTree(svcRes.getResponse().getContentAsString());
        assertEquals(1, svcList.size());
        JsonNode dayBefore = svcList.get(0).get("dayBefore");
        assertTrue(dayBefore.get("available").asBoolean());
        assertEquals(1, dayBefore.get("previousRequestCount").asLong());
        assertEquals(100.0, dayBefore.get("requestCountDeltaPct").asDouble());

        // 4. Time-series endpoint
        MvcResult tsRes = mockMvc.perform(get("/api/v1/telemetry/services/timeseries")
                        .param("service", svc)
                        .param("environment", "prod")
                        .param("from", fromIso)
                        .param("to", toIso)
                        .param("compareDayBefore", "true"))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode tsJson = objectMapper.readTree(tsRes.getResponse().getContentAsString());
        assertEquals(24, tsJson.get("points").size());
        assertEquals(24, tsJson.get("dayBeforePoints").size());
    }

    private void executeClickHouseInsert(String sql) throws Exception {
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
        assertEquals(200, resp.statusCode(), "ClickHouse insert failed: " + resp.body());
    }
}
