package com.apm.platform.profiling;

import com.apm.platform.controlplane.service.ProfilingEvidencePort;
import com.apm.platform.controlplane.security.TenantContext;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(classes = com.apm.platform.server.ApmServerApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("pgtest")
class Phase12CProfilingIntegrationTest {

    private static HttpServer pyroMock;
    private static final AtomicReference<String> mode = new AtomicReference<>("FULL");

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private ProfilingEvidencePort profilingEvidencePort;

    @BeforeAll
    static void startMock() throws Exception {
        pyroMock = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        pyroMock.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            String reqBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            String currentMode = mode.get();

            int code = 200;
            String respJson = "{}";

            if ("DOWN".equals(currentMode)) {
                code = 503;
                respJson = "{\"code\":\"unavailable\"}";
            } else if (path.endsWith("/LabelNames")) {
                respJson = "{\"names\":[\"service_name\",\"environment\",\"span_id\"]}";
            } else if (path.endsWith("/LabelValues")) {
                respJson = "{\"names\":[\"orders-service\",\"checkout-service\"]}";
            } else if (path.endsWith("/SelectMergeStacktraces")) {
                if ("TEMPORAL_ONLY".equals(currentMode) && reqBody.contains("span_id=")) {
                    respJson = "{\"flamegraph\":{\"names\":[],\"levels\":[],\"total\":0,\"maxSelf\":0}}";
                } else if ("MISSING_COMPARISON".equals(currentMode) && reqBody.contains("\"end\":2000000")) {
                    respJson = "{\"flamegraph\":{\"names\":[],\"levels\":[],\"total\":0,\"maxSelf\":0}}";
                } else if (reqBody.contains("\"end\":2000000")) {
                    respJson = """
                            {"flamegraph":{"names":["total","com.orders.Service.hotMethod","com.orders.Service.other"],
                            "levels":[[0,2000,0,0],[0,1500,1500,1,0,500,500,2]],
                            "total":2000,"maxSelf":1500}}
                            """;
                } else {
                    respJson = """
                            {"flamegraph":{"names":["total","com.orders.Service.hotMethod","com.orders.Service.other"],
                            "levels":[[0,1000,0,0],[0,400,400,1,0,600,600,2]],
                            "total":1000,"maxSelf":600}}
                            """;
                }
            } else if (path.endsWith("/Diff")) {
                respJson = "{\"flamegraph\":{\"names\":[\"total\"],\"levels\":[[0,1000,0,0]],\"total\":1000,\"maxSelf\":0}}";
            }

            byte[] bytes = respJson.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(code, bytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        });
        pyroMock.setExecutor(Executors.newCachedThreadPool());
        pyroMock.start();
    }

    @AfterAll
    static void stopMock() {
        if (pyroMock != null) {
            pyroMock.stop(0);
        }
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry reg) {
        reg.add("apm.profiling.enabled", () -> "true");
        reg.add("apm.profiling.base-url", () -> "http://127.0.0.1:" + pyroMock.getAddress().getPort());
    }

    private MockHttpSession login() throws Exception {
        MvcResult res = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType("application/json")
                        .content("{\"username\":\"admin\",\"password\":\"admin123\"}"))
                .andExpect(status().isOk())
                .andReturn();
        return (MockHttpSession) res.getRequest().getSession(false);
    }

    @Test
    void statusAndLabelValuesWorkForAuthenticatedTenant() throws Exception {
        mode.set("FULL");
        MockHttpSession session = login();

        mockMvc.perform(get("/api/v1/profiling/status").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(true))
                .andExpect(jsonPath("$.available").value(true));

        mockMvc.perform(get("/api/v1/profiling/label-values")
                        .session(session)
                        .param("labelName", "service_name"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.names[0]").value("orders-service"));
    }

    @Test
    void traceCorrelationDistinguishesExactSpanVsTemporalWindowVsUnavailable() throws Exception {
        MockHttpSession session = login();

        mode.set("FULL");
        mockMvc.perform(get("/api/v1/profiling/trace-correlation")
                        .session(session)
                        .param("serviceName", "orders-service")
                        .param("spanId", "span1234")
                        .param("traceId", "trace5678"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.correlationMode").value("EXACT_SPAN"))
                .andExpect(jsonPath("$.totalSamples").value(1000))
                .andExpect(jsonPath("$.topHotspots[0].functionName").value("com.orders.Service.other"));

        mode.set("TEMPORAL_ONLY");
        mockMvc.perform(get("/api/v1/profiling/trace-correlation")
                        .session(session)
                        .param("serviceName", "orders-service")
                        .param("spanId", "span1234"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.correlationMode").value("TEMPORAL_WINDOW"))
                .andExpect(jsonPath("$.totalSamples").value(1000));

        mode.set("DOWN");
        mockMvc.perform(get("/api/v1/profiling/trace-correlation")
                        .session(session)
                        .param("serviceName", "orders-service")
                        .param("spanId", "span1234"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.correlationMode").value("UNAVAILABLE"));
        mode.set("FULL");
    }

    @Test
    void compareAndDeploymentComparisonDetectMoversAndMissingData() throws Exception {
        MockHttpSession session = login();

        mode.set("FULL");
        MvcResult res = mockMvc.perform(get("/api/v1/profiling/compare")
                        .session(session)
                        .param("serviceName", "orders-service")
                        .param("baselineFrom", "1000000")
                        .param("baselineTo", "1500000")
                        .param("comparisonFrom", "1500000")
                        .param("comparisonTo", "2000000"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.baselineAvailable").value(true))
                .andExpect(jsonPath("$.comparisonAvailable").value(true))
                .andExpect(jsonPath("$.deltaTotal").value(1000))
                .andReturn();
        JsonNode compareJson = objectMapper.readTree(res.getResponse().getContentAsString());
        assertEquals("com.orders.Service.hotMethod", compareJson.get("topMovers").get(0).get("functionName").asText());
        assertEquals("INCREASED", compareJson.get("topMovers").get(0).get("direction").asText());

        mode.set("MISSING_COMPARISON");
        mockMvc.perform(get("/api/v1/profiling/compare")
                        .session(session)
                        .param("serviceName", "orders-service")
                        .param("baselineFrom", "1000000")
                        .param("baselineTo", "1500000")
                        .param("comparisonFrom", "1500000")
                        .param("comparisonTo", "2000000"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.baselineAvailable").value(true))
                .andExpect(jsonPath("$.comparisonAvailable").value(false));

        mode.set("FULL");
        mockMvc.perform(get("/api/v1/profiling/deployment-comparison")
                        .session(session)
                        .param("serviceName", "orders-service")
                        .param("deployedAt", Instant.now().minusSeconds(600).toString())
                        .param("windowMinutes", "10"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.classification").value("TEMPORAL_OBSERVATION"))
                .andExpect(jsonPath("$.comparison.baselineAvailable").value(true));
    }

    @Test
    void profilingEvidenceAdapterProducesNonCausalTemporalObservation() {
        mode.set("FULL");
        ProfilingEvidencePort.Observation obs = TenantContext.runWithTenant(
                UUID.fromString("00000000-0000-0000-0000-000000000001"),
                () -> profilingEvidencePort.observeWindow(
                        "orders-service", "default", Instant.now().minusSeconds(600), Instant.now()));
        assertNotNull(obs);
        assertTrue(obs.available());
        assertEquals("TEMPORAL_ASSOCIATION", obs.correlationStrength());
        assertFalse(obs.topHotspots().isEmpty());
        assertTrue(obs.limitations().toLowerCase().contains("does not independently prove causation"));
    }
}
