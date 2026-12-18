package com.apm.platform.server;

import com.apm.platform.controlplane.service.AuditService;
import com.apm.platform.storage.clickhouse.ClickHouseProperties;
import com.apm.platform.storage.clickhouse.ClickHouseTopologyService;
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
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("pgtest")
class Phase6TopologyDashboardsQueryBuilderTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private ClickHouseProperties clickHouseProperties;

    @Test
    @WithMockUser(username = "test-admin", roles = "ADMIN")
    void topologyDerivesDeduplicatedEdgesEnforcesDepthAndIsolatesTenants() throws Exception {
        String runId = UUID.randomUUID().toString().replace("-", "").substring(0, 6);
        String svcA = "topo-gw-" + runId;
        String svcB = "topo-pay-" + runId;
        String otherSvc = "topo-other-" + runId;
        String otherTenant = UUID.randomUUID().toString();
        Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);

        String traceId = ("f1" + runId + "000000000000000000000000").substring(0, 32);
        String otherTrace = ("f2" + runId + "000000000000000000000000").substring(0, 32);
        String db = clickHouseProperties.databaseName();

        String sql = "INSERT INTO " + db + ".otel_traces "
                + "(Timestamp, TraceId, SpanId, ParentSpanId, SpanName, SpanKind, ServiceName, "
                + "ResourceAttributes, SpanAttributes, Duration, StatusCode, StatusMessage, "
                + "Events.Timestamp, Events.Name, Events.Attributes) VALUES "
                // svcA Server -> Client -> svcB Server -> DB Client
                + "(parseDateTime64BestEffort('" + now.minusSeconds(20) + "', 9), '" + traceId + "', '1000000000000001', '', 'GET /checkout', 'Server', '" + svcA + "', "
                + "map('pulsetrace.tenant.id', '" + AuditService.DEFAULT_TENANT_ID + "', 'deployment.environment.name', 'prod'), "
                + "map('http.request.method', 'GET'), 200000000, 'Ok', '', [], [], []), "
                + "(parseDateTime64BestEffort('" + now.minusSeconds(19) + "', 9), '" + traceId + "', '1000000000000002', '1000000000000001', 'HTTP POST', 'Client', '" + svcA + "', "
                + "map('pulsetrace.tenant.id', '" + AuditService.DEFAULT_TENANT_ID + "', 'deployment.environment.name', 'prod'), "
                + "map('http.request.method', 'POST'), 150000000, 'Ok', '', [], [], []), "
                + "(parseDateTime64BestEffort('" + now.minusSeconds(18) + "', 9), '" + traceId + "', '1000000000000003', '1000000000000002', 'POST /charge', 'Server', '" + svcB + "', "
                + "map('pulsetrace.tenant.id', '" + AuditService.DEFAULT_TENANT_ID + "', 'deployment.environment.name', 'prod'), "
                + "map('http.request.method', 'POST'), 120000000, 'Ok', '', [], [], []), "
                + "(parseDateTime64BestEffort('" + now.minusSeconds(17) + "', 9), '" + traceId + "', '1000000000000004', '1000000000000003', 'SELECT payments', 'Client', '" + svcB + "', "
                + "map('pulsetrace.tenant.id', '" + AuditService.DEFAULT_TENANT_ID + "', 'deployment.environment.name', 'prod'), "
                + "map('db.system', 'postgresql', 'db.name', 'pgdb'), 30000000, 'Ok', '', [], [], []), "
                // Other tenant trace -> must be isolated
                + "(parseDateTime64BestEffort('" + now.minusSeconds(10) + "', 9), '" + otherTrace + "', '2000000000000001', '', 'GET /secret', 'Server', '" + otherSvc + "', "
                + "map('pulsetrace.tenant.id', '" + otherTenant + "', 'deployment.environment.name', 'prod'), "
                + "map('http.request.method', 'GET'), 40000000, 'Ok', '', [], [], [])";
        executeClickHouse(sql);

        String fromIso = now.minus(15, ChronoUnit.MINUTES).toString();
        String toIso = now.plusSeconds(30).toString();

        // Full depth from svcA (depth=2 -> svcA -> svcB -> pgdb (postgresql))
        MvcResult depth2 = mockMvc.perform(get("/api/v1/topology")
                        .param("environment", "prod")
                        .param("focusService", svcA)
                        .param("depth", "2")
                        .param("from", fromIso)
                        .param("to", toIso))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode graph2 = objectMapper.readTree(depth2.getResponse().getContentAsString());
        assertEquals(3, graph2.get("nodes").size(), "svcA, svcB, and pgdb (postgresql)");
        assertEquals(2, graph2.get("edges").size(), "1 SERVICE edge + 1 DATABASE edge");
        assertFalse(depth2.getResponse().getContentAsString().contains(otherSvc));

        // Depth=1 from svcA -> only svcA and svcB
        MvcResult depth1 = mockMvc.perform(get("/api/v1/topology")
                        .param("environment", "prod")
                        .param("focusService", svcA)
                        .param("depth", "1")
                        .param("from", fromIso)
                        .param("to", toIso))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode graph1 = objectMapper.readTree(depth1.getResponse().getContentAsString());
        assertEquals(2, graph1.get("nodes").size());
        assertEquals(1, graph1.get("edges").size());
        assertEquals(1, graph1.get("edges").get(0).get("requestCount").asLong(), "No CLIENT+SERVER duplication");

        // Related traces
        mockMvc.perform(get("/api/v1/topology/traces")
                        .param("source", svcA)
                        .param("environment", "prod")
                        .param("from", fromIso)
                        .param("to", toIso))
                .andExpect(status().isOk());

        // Health threshold verification
        assertEquals("HEALTHY", ClickHouseTopologyService.computeHealth(10, 0.0, 100.0));
        assertEquals("DEGRADED", ClickHouseTopologyService.computeHealth(10, 1.5, 100.0));
        assertEquals("DEGRADED", ClickHouseTopologyService.computeHealth(10, 0.0, 550.0));
        assertEquals("ERROR", ClickHouseTopologyService.computeHealth(10, 5.0, 100.0));
    }

    @Test
    void dashboardCrudEnforcesPrivateVisibilityAndPersistsLayouts() throws Exception {
        String createBody = """
                {
                  "name": "Alice Private Board",
                  "description": "Latency & Errors",
                  "visibility": "PRIVATE",
                  "config": {
                    "defaultTimeRange": "24h",
                    "panels": [
                      { "id": "p1", "title": "Requests", "type": "KPI", "x": 0, "y": 0, "w": 4, "h": 3 }
                    ]
                  }
                }
                """;
        MvcResult created = mockMvc.perform(post("/api/v1/dashboards")
                        .with(user("alice").roles("ADMIN"))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createBody))
                .andExpect(status().isCreated())
                .andReturn();
        String id = objectMapper.readTree(created.getResponse().getContentAsString()).get("id").asString();

        // Bob cannot read or update Alice's PRIVATE dashboard
        mockMvc.perform(get("/api/v1/dashboards/" + id).with(user("bob").roles("ADMIN")))
                .andExpect(status().isForbidden());

        // Alice updates & duplicates & deletes
        mockMvc.perform(put("/api/v1/dashboards/" + id)
                        .with(user("alice").roles("ADMIN"))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Alice Updated\",\"visibility\":\"TENANT\",\"config\":{\"panels\":[]}}"))
                .andExpect(status().isOk());

        // Now Bob can view TENANT dashboard
        mockMvc.perform(get("/api/v1/dashboards/" + id).with(user("bob").roles("ADMIN")))
                .andExpect(status().isOk());

        MvcResult dup = mockMvc.perform(post("/api/v1/dashboards/" + id + "/duplicate")
                        .with(user("bob").roles("ADMIN"))
                        .with(csrf()))
                .andExpect(status().isCreated())
                .andReturn();
        String dupId = objectMapper.readTree(dup.getResponse().getContentAsString()).get("id").asString();

        mockMvc.perform(delete("/api/v1/dashboards/" + dupId).with(user("bob").roles("ADMIN")).with(csrf()))
                .andExpect(status().isNoContent());
        mockMvc.perform(delete("/api/v1/dashboards/" + id).with(user("alice").roles("ADMIN")).with(csrf()))
                .andExpect(status().isNoContent());
    }

    @Test
    @WithMockUser(username = "test-admin", roles = "ADMIN")
    void queryBuilderValidatesAllowlistsAndExecutesSafeParameterizedQueries() throws Exception {
        mockMvc.perform(get("/api/v1/query-builder/metadata"))
                .andExpect(status().isOk());

        // Reject arbitrary / invalid table, metric, groupBy, or operator
        mockMvc.perform(post("/api/v1/query-builder/execute").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"dataSource\":\"system.tables\",\"metric\":\"request_count\"}"))
                .andExpect(status().isBadRequest());

        mockMvc.perform(post("/api/v1/query-builder/execute").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"dataSource\":\"SERVICE_RED\",\"metric\":\"request_count\",\"filters\":[{\"field\":\"1=1; DROP TABLE\",\"operator\":\"EQ\",\"value\":\"x\"}]}"))
                .andExpect(status().isBadRequest());

        // Execute valid structured query
        MvcResult res = mockMvc.perform(post("/api/v1/query-builder/execute").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"dataSource\":\"SERVICE_RED\",\"metric\":\"request_count\",\"aggregation\":\"SUM\",\"groupBy\":[\"service_name\",\"time\"],\"limit\":10}"))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode json = objectMapper.readTree(res.getResponse().getContentAsString());
        assertTrue(json.has("explanation"));
        assertTrue(json.has("series"));
        assertTrue(json.has("rows"));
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
