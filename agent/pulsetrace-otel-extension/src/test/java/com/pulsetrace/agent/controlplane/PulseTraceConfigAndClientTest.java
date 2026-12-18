package com.pulsetrace.agent.controlplane;

import com.pulsetrace.agent.config.DynamicAgentConfig;
import com.pulsetrace.agent.config.PulseTraceAgentConfig;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class PulseTraceConfigAndClientTest {

    private HttpServer server;

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void configPrecedenceAndApiKeyMasking() {
        Map<String, String> props = Map.of(
                "pulsetrace.service.name", "orders-svc",
                "pulsetrace.environment", "staging",
                "pulsetrace.api.key", "pt_1234567890abcdef"
        );
        Map<String, String> env = Map.of(
                "PULSETRACE_SERVICE_NAME", "env-svc",
                "PULSETRACE_CONTROL_PLANE_URL", "http://localhost:8080/"
        );

        PulseTraceAgentConfig cfg = PulseTraceAgentConfig.load(props::get, env);
        assertEquals("orders-svc", cfg.serviceName());
        assertEquals("staging", cfg.environment());
        assertEquals("http://localhost:8080", cfg.controlPlaneUrl());
        assertEquals("pt_1234***", cfg.maskedApiKey());
        assertFalse(cfg.toString().contains("pt_1234567890abcdef"));
    }

    @Test
    void dynamicConfigParsesJsonAndClampsSamplingRate() {
        String json = "{\n"
                + "  \"versionEtag\": \"\\\"v2-abc\\\"\",\n"
                + "  \"samplingRate\": 0.25,\n"
                + "  \"slowRequestThresholdMs\": 750,\n"
                + "  \"captureSqlParameters\": true,\n"
                + "  \"urlNormalizationRules\": [\"/api/orders/{id}\", \"/api/users/{uuid}\"]\n"
                + "}";
        DynamicAgentConfig cfg = DynamicAgentConfig.fromJson(json);
        assertEquals("\"v2-abc\"", cfg.versionEtag());
        assertEquals(0.25, cfg.samplingRate(), 0.0001);
        assertEquals(750L, cfg.slowRequestThresholdMs());
        assertTrue(cfg.captureSqlParameters());
        assertEquals(List.of("/api/orders/{id}", "/api/users/{uuid}"), cfg.urlNormalizationRules());

        DynamicAgentConfig clamped = DynamicAgentConfig.fromJson("{\"samplingRate\": 2.5}");
        assertEquals(1.0, clamped.samplingRate(), 0.0001);
    }

    @Test
    void heartbeatAndConditionalConfigPollingWithEtagAnd304() throws IOException {
        AtomicReference<String> lastHeartbeatBody = new AtomicReference<>();
        AtomicReference<String> lastApiKey = new AtomicReference<>();
        AtomicReference<String> lastIfNoneMatch = new AtomicReference<>();

        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/v1/agents/heartbeat", exchange -> {
            lastApiKey.set(exchange.getRequestHeaders().getFirst("X-APM-API-Key"));
            lastHeartbeatBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            exchange.sendResponseHeaders(204, -1);
            exchange.close();
        });
        server.createContext("/api/v1/agents/config", exchange -> {
            String ifNoneMatch = exchange.getRequestHeaders().getFirst("If-None-Match");
            lastIfNoneMatch.set(ifNoneMatch);
            exchange.getResponseHeaders().add("Cache-Control", "max-age=15, must-revalidate");
            if ("\"etag-1\"".equals(ifNoneMatch)) {
                exchange.sendResponseHeaders(304, -1);
                exchange.close();
                return;
            }
            String body = "{\"versionEtag\":\"\\\"etag-1\\\"\",\"samplingRate\":0.5,\"slowRequestThresholdMs\":250,\"captureSqlParameters\":false,\"urlNormalizationRules\":[]}";
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("ETag", "\"etag-1\"");
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        });
        server.start();

        int port = server.getAddress().getPort();
        Map<String, String> props = new HashMap<>();
        props.put("pulsetrace.service.name", "billing-api");
        props.put("pulsetrace.environment", "prod");
        props.put("pulsetrace.instance.id", "billing-01");
        props.put("pulsetrace.control.plane.url", "http://127.0.0.1:" + port);
        props.put("pulsetrace.api.key", "pt_secret_key_123");

        PulseTraceAgentConfig cfg = PulseTraceAgentConfig.load(props::get, Map.of());
        ControlPlaneClient client = new ControlPlaneClient(cfg);

        ControlPlaneClient.HeartbeatResult hb = client.sendHeartbeat();
        assertTrue(hb.isSuccess());
        assertEquals(204, hb.statusCode());
        assertEquals("pt_secret_key_123", lastApiKey.get());
        assertTrue(lastHeartbeatBody.get().contains("\"serviceName\":\"billing-api\""));
        assertTrue(lastHeartbeatBody.get().contains("\"instanceId\":\"billing-01\""));

        ControlPlaneClient.ConfigPollResult firstPoll = client.fetchConfig(null);
        assertEquals(ControlPlaneClient.ConfigPollResult.Status.UPDATED, firstPoll.status());
        assertEquals(15, firstPoll.nextPollDelaySec());
        DynamicAgentConfig dynamic = firstPoll.config().orElseThrow();
        assertEquals("\"etag-1\"", dynamic.versionEtag());
        assertEquals(0.5, dynamic.samplingRate(), 0.0001);
        assertEquals(250L, dynamic.slowRequestThresholdMs());

        ControlPlaneClient.ConfigPollResult secondPoll = client.fetchConfig(dynamic.versionEtag());
        assertEquals(ControlPlaneClient.ConfigPollResult.Status.NOT_MODIFIED, secondPoll.status());
        assertEquals(304, secondPoll.statusCode());
        assertEquals("\"etag-1\"", lastIfNoneMatch.get());
        assertEquals(15, secondPoll.nextPollDelaySec());
    }

    @Test
    void handlesUnreachableControlPlaneWithoutThrowing() {
        Map<String, String> props = Map.of(
                "pulsetrace.service.name", "offline-app",
                "pulsetrace.control.plane.url", "http://127.0.0.1:1"
        );
        PulseTraceAgentConfig cfg = PulseTraceAgentConfig.load(props::get, Map.of());
        ControlPlaneClient client = new ControlPlaneClient(cfg);

        ControlPlaneClient.HeartbeatResult hb = client.sendHeartbeat();
        assertFalse(hb.isSuccess());
        assertFalse(hb.isDisabled());

        ControlPlaneClient.ConfigPollResult poll = client.fetchConfig(null);
        assertEquals(ControlPlaneClient.ConfigPollResult.Status.NETWORK_ERROR, poll.status());
    }
}
