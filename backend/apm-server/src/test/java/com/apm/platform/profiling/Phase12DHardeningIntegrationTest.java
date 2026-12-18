package com.apm.platform.profiling;

import com.apm.platform.controlplane.security.TenantContext;
import com.sun.net.httpserver.HttpServer;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockMultipartFile;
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
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(classes = com.apm.platform.server.ApmServerApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("pgtest")
class Phase12DHardeningIntegrationTest {

    private static HttpServer pyroMock;
    private static final AtomicInteger statusCode = new AtomicInteger(200);
    private static final AtomicInteger delayMs = new AtomicInteger(0);
    private static final AtomicReference<String> lastOrg = new AtomicReference<>();

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private MeterRegistry meterRegistry;

    @BeforeAll
    static void startMock() throws Exception {
        pyroMock = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        pyroMock.createContext("/", exchange -> {
            lastOrg.set(exchange.getRequestHeaders().getFirst("X-Scope-OrgID"));
            exchange.getRequestBody().readAllBytes();
            int sleep = delayMs.get();
            if (sleep > 0) {
                try {
                    Thread.sleep(sleep);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            }
            byte[] resp = "{\"ok\":true}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(statusCode.get(), resp.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(resp);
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
        reg.add("apm.profiling.max-ingest-bytes", () -> "4096");
        reg.add("apm.profiling.max-concurrent-ingest", () -> "2");
        reg.add("apm.profiling.request-timeout-ms", () -> "2000");
    }

    private String[] createAppAndApiKey() throws Exception {
        MvcResult loginRes = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType("application/json")
                        .content("{\"username\":\"admin\",\"password\":\"admin123\"}"))
                .andExpect(status().isOk())
                .andReturn();
        MockHttpSession session = (MockHttpSession) loginRes.getRequest().getSession(false);
        String svc = "prof-12d-" + UUID.randomUUID().toString().substring(0, 8);
        MvcResult appRes = mockMvc.perform(post("/api/v1/applications").with(csrf()).session(session)
                        .contentType("application/json")
                        .content("{\"name\":\"12D App\",\"serviceName\":\"" + svc + "\",\"language\":\"java\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        JsonNode appJson = objectMapper.readTree(appRes.getResponse().getContentAsString());
        String appId = appJson.get("id").asText();
        String tenantId = appJson.get("tenantId").asText();

        MvcResult keyRes = mockMvc.perform(post("/api/v1/applications/{id}/api-keys", appId)
                        .with(csrf()).session(session)
                        .contentType("application/json")
                        .content("{\"label\":\"12d-key\",\"environmentName\":\"default\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        String rawKey = objectMapper.readTree(keyRes.getResponse().getContentAsString()).get("rawKey").asText();
        return new String[]{rawKey, tenantId};
    }

    @Test
    void multipartIngestHardeningValidatesSizeFormatAuthAndCleansTempFiles() throws Exception {
        statusCode.set(200);
        delayMs.set(0);
        String[] creds = createAppAndApiKey();
        String apiKey = creds[0];
        String tenantId = creds[1];

        // 1. Invalid API key -> 401
        mockMvc.perform(post("/api/v1/agents/profiling/ingest")
                        .header("X-APM-API-Key", "pt_invalid_key")
                        .content("abc".getBytes(StandardCharsets.UTF_8)))
                .andExpect(status().isUnauthorized());

        // 2. Normal multipart upload -> 200 and trusted tenant pinned
        MockMultipartFile validPart = new MockMultipartFile(
                "profile", "profile.jfr", "application/octet-stream",
                "FLR-valid-sample-payload".getBytes(StandardCharsets.UTF_8));
        mockMvc.perform(multipart("/api/v1/agents/profiling/ingest")
                        .file(validPart)
                        .header("X-APM-API-Key", apiKey)
                        .header("X-Scope-OrgID", "99999999-9999-9999-9999-999999999999"))
                .andExpect(status().isOk());
        assertEquals(tenantId, lastOrg.get());

        // 3. Oversized upload -> 413 Payload Too Large
        byte[] oversized = new byte[5000];
        mockMvc.perform(post("/api/v1/agents/profiling/ingest")
                        .header("X-APM-API-Key", apiKey)
                        .content(oversized))
                .andExpect(status().isPayloadTooLarge());

        // 4. Empty upload -> 400 Bad Request
        mockMvc.perform(post("/api/v1/agents/profiling/ingest")
                        .header("X-APM-API-Key", apiKey)
                        .content(new byte[0]))
                .andExpect(status().isBadRequest());

        // 5. Unsupported multipart part name -> 400 Bad Request
        MockMultipartFile badPart = new MockMultipartFile(
                "unexpected_field", "bad.bin", "application/octet-stream",
                "payload".getBytes(StandardCharsets.UTF_8));
        mockMvc.perform(multipart("/api/v1/agents/profiling/ingest")
                        .file(badPart)
                        .header("X-APM-API-Key", apiKey))
                .andExpect(status().isBadRequest());

        // 6. Verify no leaked temp files in java.io.tmpdir
        Path tmpDir = Path.of(System.getProperty("java.io.tmpdir"));
        try (var stream = Files.list(tmpDir)) {
            long leaked = stream.filter(p -> p.getFileName().toString().startsWith("pt-prof-ingest-")).count();
            assertEquals(0L, leaked, "Temp staged files must be deleted after ingest");
        }

        // 7. Pyroscope unavailable -> 503
        statusCode.set(503);
        try {
            mockMvc.perform(post("/api/v1/agents/profiling/ingest")
                            .header("X-APM-API-Key", apiKey)
                            .content("valid-bytes".getBytes(StandardCharsets.UTF_8)))
                    .andExpect(status().isServiceUnavailable());
        } finally {
            statusCode.set(200);
        }

        // 8. Operational metrics recorded
        double acceptedCount = meterRegistry.counter(
                "pulsetrace.profiling.ingest.requests", "status", "accepted", "reason", "http_200").count();
        assertTrue(acceptedCount >= 1.0, "Accepted profiling ingest counter should increment");
    }
}
