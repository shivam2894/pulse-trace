package com.apm.platform.profiling;

import com.apm.platform.controlplane.security.TenantContext;
import com.apm.platform.shared.exception.QueryOverloadException;
import com.apm.platform.shared.exception.QueryTimeoutException;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.test.context.support.WithMockUser;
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
import java.util.List;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(classes = com.apm.platform.server.ApmServerApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("pgtest")
class Phase12AProfilingIntegrationTest {

    private static HttpServer pyroMock;
    private static final AtomicReference<String> lastOrgHeader = new AtomicReference<>();
    private static final AtomicReference<String> lastPath = new AtomicReference<>();
    private static final AtomicReference<String> lastBody = new AtomicReference<>();
    private static final AtomicReference<Integer> delayMs = new AtomicReference<>(0);
    private static final AtomicReference<Integer> statusOverride = new AtomicReference<>(200);

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private ProfilingQueryAdapter adapter;

    @BeforeAll
    static void startMockPyroscope() throws Exception {
        pyroMock = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        pyroMock.createContext("/", exchange -> {
            lastOrgHeader.set(exchange.getRequestHeaders().getFirst("X-Scope-OrgID"));
            lastPath.set(exchange.getRequestURI().getPath());
            byte[] reqBytes = exchange.getRequestBody().readAllBytes();
            lastBody.set(new String(reqBytes, StandardCharsets.UTF_8));

            int sleep = delayMs.get();
            if (sleep > 0) {
                try {
                    Thread.sleep(sleep);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            }

            int code = statusOverride.get();
            byte[] resp = "{\"names\":[\"service_name\",\"span_id\"],\"flamebearer\":{\"names\":[\"root\"]}}"
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(code, resp.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(resp);
            }
        });
        pyroMock.setExecutor(Executors.newCachedThreadPool());
        pyroMock.start();
    }

    @AfterAll
    static void stopMockPyroscope() {
        if (pyroMock != null) {
            pyroMock.stop(0);
        }
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry reg) {
        reg.add("apm.profiling.enabled", () -> "true");
        reg.add("apm.profiling.base-url", () -> "http://127.0.0.1:" + pyroMock.getAddress().getPort());
        reg.add("apm.profiling.connect-timeout-ms", () -> "1000");
        reg.add("apm.profiling.request-timeout-ms", () -> "800");
        reg.add("apm.profiling.max-concurrent-queries", () -> "4");
    }

    private MockHttpSession loginAsAdmin() throws Exception {
        MvcResult res = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType("application/json")
                        .content("{\"username\":\"admin\",\"password\":\"admin123\"}"))
                .andExpect(status().isOk())
                .andReturn();
        return (MockHttpSession) res.getRequest().getSession(false);
    }

    @Test
    void missingTenantContextFailsClosed() {
        TenantContext.clear();
        assertThrows(IllegalStateException.class, () -> adapter.listLabelNames(null, null));
    }

    @Test
    void unauthenticatedRequestReturns401() throws Exception {
        mockMvc.perform(get("/api/v1/profiling/labels"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @WithMockUser(username = "limited", roles = {"AGENT"})
    void userWithoutTelemetryReadPermissionGets403() throws Exception {
        mockMvc.perform(get("/api/v1/profiling/labels"))
                .andExpect(status().isForbidden());
    }

    @Test
    void authenticatedFlamegraphIgnoresSpoofedOrgHeaderAndInjectsTrustedTenant() throws Exception {
        delayMs.set(0);
        statusOverride.set(200);
        MockHttpSession session = loginAsAdmin();

        mockMvc.perform(get("/api/v1/profiling/flamegraph")
                        .session(session)
                        .header("X-Scope-OrgID", "00000000-0000-0000-0000-999999999999")
                        .param("profileType", "cpu")
                        .param("serviceName", "checkout-service")
                        .param("spanId", "abc123def456"))
                .andExpect(status().isOk());

        assertNotNull(lastOrgHeader.get());
        assertNotEquals("00000000-0000-0000-0000-999999999999", lastOrgHeader.get());
        assertEquals("/querier.v1.QuerierService/SelectMergeStacktraces", lastPath.get());
        assertTrue(lastBody.get().contains("checkout-service"));
        assertTrue(lastBody.get().contains("abc123def456"));
    }

    @Test
    void crossTenantIsolationUsesDistinctOrgIds() {
        delayMs.set(0);
        statusOverride.set(200);
        UUID tenantA = UUID.fromString("11111111-1111-1111-1111-111111111111");
        UUID tenantB = UUID.fromString("22222222-2222-2222-2222-222222222222");

        TenantContext.runWithTenant(tenantA, () -> adapter.listProfileTypes(null, null));
        assertEquals(tenantA.toString(), lastOrgHeader.get());

        TenantContext.runWithTenant(tenantB, () -> adapter.listProfileTypes(null, null));
        assertEquals(tenantB.toString(), lastOrgHeader.get());
    }

    @Test
    void invalidProfileTypeTimeRangeAndLabelSelectorReturn400() throws Exception {
        MockHttpSession session = loginAsAdmin();

        mockMvc.perform(get("/api/v1/profiling/flamegraph")
                        .session(session)
                        .param("profileType", "arbitrary_exec")
                        .param("serviceName", "orders"))
                .andExpect(status().isBadRequest());

        long now = Instant.now().toEpochMilli();
        mockMvc.perform(get("/api/v1/profiling/flamegraph")
                        .session(session)
                        .param("profileType", "cpu")
                        .param("serviceName", "orders")
                        .param("from", String.valueOf(now))
                        .param("to", String.valueOf(now - 1000)))
                .andExpect(status().isBadRequest());

        mockMvc.perform(get("/api/v1/profiling/flamegraph")
                        .session(session)
                        .param("profileType", "cpu")
                        .param("serviceName", "orders\"}")
                )
                .andExpect(status().isBadRequest());
    }

    @Test
    void pyroscopeTimeoutMapsTo504() throws Exception {
        delayMs.set(1500);
        statusOverride.set(200);
        try {
            MockHttpSession session = loginAsAdmin();
            mockMvc.perform(get("/api/v1/profiling/labels").session(session))
                    .andExpect(status().isGatewayTimeout());
        } finally {
            delayMs.set(0);
        }
    }

    @Test
    void pyroscopeUnavailableOr5xxMapsTo503() throws Exception {
        delayMs.set(0);
        statusOverride.set(502);
        try {
            MockHttpSession session = loginAsAdmin();
            mockMvc.perform(get("/api/v1/profiling/labels").session(session))
                    .andExpect(status().isServiceUnavailable());
        } finally {
            statusOverride.set(200);
        }
    }

    @Test
    void concurrencyLimiterEnforcesMaxConcurrentQueries() throws Exception {
        ProfilingProperties tightProps = new ProfilingProperties();
        tightProps.setEnabled(true);
        tightProps.setBaseUrl("http://127.0.0.1:" + pyroMock.getAddress().getPort());
        tightProps.setMaxConcurrentQueries(1);
        tightProps.setRequestTimeoutMs(3000);
        ProfilingQueryAdapter tightAdapter = new ProfilingQueryAdapter(tightProps, objectMapper);

        delayMs.set(600);
        try {
            ExecutorService pool = Executors.newFixedThreadPool(2);
            try {
                Future<?> f1 = pool.submit(() -> TenantContext.runWithTenant(UUID.randomUUID(),
                        () -> tightAdapter.listLabelNames(null, null)));
                Thread.sleep(100);
                Future<?> f2 = pool.submit(() -> TenantContext.runWithTenant(UUID.randomUUID(),
                        () -> tightAdapter.listLabelNames(null, null)));

                ExecutionException ex = assertThrows(ExecutionException.class, f2::get);
                assertInstanceOf(QueryOverloadException.class, ex.getCause());
                assertDoesNotThrow(() -> f1.get(5, TimeUnit.SECONDS));
            } finally {
                pool.shutdownNow();
            }
        } finally {
            delayMs.set(0);
        }
    }

    @Test
    void agentProfilingIngestRequiresApiKeyAndOverridesSpoofedOrgHeader() throws Exception {
        delayMs.set(0);
        statusOverride.set(200);

        mockMvc.perform(post("/api/v1/agents/profiling/ingest")
                        .content("sample-jfr".getBytes(StandardCharsets.UTF_8)))
                .andExpect(status().isUnauthorized());

        MockHttpSession session = loginAsAdmin();
        String svc = "prof-ingest-" + UUID.randomUUID().toString().substring(0, 8);
        MvcResult appRes = mockMvc.perform(post("/api/v1/applications").with(csrf()).session(session)
                        .contentType("application/json")
                        .content("""
                                {"name":"Profiling Ingest App","serviceName":"%s","language":"java"}
                                """.formatted(svc)))
                .andExpect(status().isCreated())
                .andReturn();
        JsonNode appJson = objectMapper.readTree(appRes.getResponse().getContentAsString());
        String appId = appJson.get("id").asText();
        String expectedTenantId = appJson.get("tenantId").asText();

        MvcResult keyRes = mockMvc.perform(post("/api/v1/applications/{id}/api-keys", appId)
                        .with(csrf()).session(session)
                        .contentType("application/json")
                        .content("""
                                {"label":"prof-agent","environmentName":"default"}
                                """))
                .andExpect(status().isCreated())
                .andReturn();
        String rawKey = objectMapper.readTree(keyRes.getResponse().getContentAsString()).get("rawKey").asText();

        mockMvc.perform(post("/api/v1/agents/profiling/ingest")
                        .header("X-APM-API-Key", rawKey)
                        .header("X-Scope-OrgID", "99999999-9999-9999-9999-999999999999")
                        .queryParam("name", svc)
                        .content("jfr-binary-payload".getBytes(StandardCharsets.UTF_8)))
                .andExpect(status().isOk());

        assertEquals("/ingest", lastPath.get());
        assertEquals(expectedTenantId, lastOrgHeader.get());
    }
}
