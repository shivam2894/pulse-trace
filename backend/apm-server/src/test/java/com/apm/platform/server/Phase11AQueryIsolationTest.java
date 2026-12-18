package com.apm.platform.server;

import com.apm.platform.shared.exception.QueryOverloadException;
import com.apm.platform.shared.exception.QueryTimeoutException;
import com.apm.platform.storage.clickhouse.ClickHouseProperties;
import com.apm.platform.storage.clickhouse.ClickHouseQueryExecutor;
import com.sun.net.httpserver.HttpServer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("pgtest")
class Phase11AQueryIsolationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void perTenantConcurrencyLimitIsolatesTenantsAndEnforcesMaxPerTenant() throws Exception {
        CountDownLatch releaseSlow = new CountDownLatch(1);
        CountDownLatch twoInFlight = new CountDownLatch(2);
        HttpServer chMock = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        chMock.createContext("/", exchange -> {
            String query = exchange.getRequestURI().getRawQuery();
            if (query != null && query.contains("slow")) {
                twoInFlight.countDown();
                try {
                    releaseSlow.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            }
            byte[] body = "{\"data\":[{\"ok\":1}]}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(body);
            }
        });
        chMock.setExecutor(Executors.newCachedThreadPool());
        chMock.start();

        try {
            ClickHouseProperties props = new ClickHouseProperties();
            props.setUrl("http://127.0.0.1:" + chMock.getAddress().getPort() + "/apm_telemetry");
            props.getQuery().setMaxConcurrent(8);
            props.getQuery().setQueueCapacity(16);
            props.getQuery().setMaxPerTenant(2);
            props.getQuery().setTimeoutSeconds(5);

            SimpleMeterRegistry registry = new SimpleMeterRegistry();
            ClickHouseQueryExecutor executor = new ClickHouseQueryExecutor(props, objectMapper, registry);

            UUID tenantA = UUID.randomUUID();
            UUID tenantB = UUID.randomUUID();

            ExecutorService callers = Executors.newFixedThreadPool(4);
            try {
                Future<JsonNode> a1 = callers.submit(() -> executor.executeJson(tenantA, "SELECT 1", Map.of("mode", "slow")));
                Future<JsonNode> a2 = callers.submit(() -> executor.executeJson(tenantA, "SELECT 1", Map.of("mode", "slow")));
                assertTrue(twoInFlight.await(3, TimeUnit.SECONDS));

                // 3rd concurrent query for Tenant A must be rejected with 429
                QueryOverloadException ex = assertThrows(QueryOverloadException.class,
                        () -> executor.executeJson(tenantA, "SELECT 1", Map.of("mode", "fast")));
                assertEquals(429, ex.getStatus());
                assertEquals("QUERY_TENANT_LIMIT_EXCEEDED", ex.getCode());

                // Tenant B remains unaffected and succeeds immediately
                JsonNode bRes = executor.executeJson(tenantB, "SELECT 1", Map.of("mode", "fast"));
                assertEquals(1, bRes.get(0).get("ok").asInt());

                releaseSlow.countDown();
                assertEquals(1, a1.get(3, TimeUnit.SECONDS).get(0).get("ok").asInt());
                assertEquals(1, a2.get(3, TimeUnit.SECONDS).get(0).get("ok").asInt());
                assertEquals(1.0, registry.counter("pulsetrace.clickhouse.query.rejected", "reason", "tenant_limit").count());
            } finally {
                callers.shutdownNow();
                executor.shutdown();
            }
        } finally {
            chMock.stop(0);
        }
    }

    @Test
    void globalQueueSaturationRejectsWith503AndTimeoutEnforcesMaxExecutionTime() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch firstStarted = new CountDownLatch(1);
        AtomicReference<String> lastRawQuery = new AtomicReference<>("");

        HttpServer chMock = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        chMock.createContext("/", exchange -> {
            lastRawQuery.set(exchange.getRequestURI().getRawQuery());
            firstStarted.countDown();
            try {
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            byte[] body = "{\"data\":[]}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(body);
            }
        });
        chMock.setExecutor(Executors.newCachedThreadPool());
        chMock.start();

        try {
            ClickHouseProperties props = new ClickHouseProperties();
            props.setUrl("http://127.0.0.1:" + chMock.getAddress().getPort() + "/apm_telemetry");
            props.getQuery().setMaxConcurrent(1);
            props.getQuery().setQueueCapacity(1);
            props.getQuery().setMaxPerTenant(5);
            props.getQuery().setTimeoutSeconds(1);
            props.getQuery().setMaxExecutionTimeSeconds(1);

            SimpleMeterRegistry registry = new SimpleMeterRegistry();
            ClickHouseQueryExecutor executor = new ClickHouseQueryExecutor(props, objectMapper, registry);
            UUID tenant = UUID.randomUUID();

            ExecutorService callers = Executors.newFixedThreadPool(3);
            try {
                // 1 active + 1 queued -> 3rd should reject with 503 QUERY_QUEUE_FULL
                Future<JsonNode> f1 = callers.submit(() -> executor.executeJson(tenant, "SELECT 1", Map.of()));
                assertTrue(firstStarted.await(3, TimeUnit.SECONDS));
                Future<JsonNode> f2 = callers.submit(() -> executor.executeJson(tenant, "SELECT 1", Map.of()));
                Thread.sleep(100);

                QueryOverloadException queueEx = assertThrows(QueryOverloadException.class,
                        () -> executor.executeJson(tenant, "SELECT 1", Map.of()));
                assertEquals(503, queueEx.getStatus());
                assertEquals("QUERY_QUEUE_FULL", queueEx.getCode());

                // f1 exceeds 1s timeout -> QueryTimeoutException
                ExecutionException execEx = assertThrows(ExecutionException.class, () -> f1.get(4, TimeUnit.SECONDS));
                assertInstanceOf(QueryTimeoutException.class, execEx.getCause());
                assertTrue(lastRawQuery.get().contains("max_execution_time=1"));
                assertTrue(lastRawQuery.get().contains("readonly=1"));
                assertTrue(registry.counter("pulsetrace.clickhouse.query.timeout").count() >= 1.0);
                assertEquals(1.0, registry.counter("pulsetrace.clickhouse.query.rejected", "reason", "queue_full").count());

                release.countDown();
                f2.cancel(true);
            } finally {
                callers.shutdownNow();
                executor.shutdown();
            }
        } finally {
            chMock.stop(0);
        }
    }

    @Test
    void prometheusAndControlPlaneEndpointsExposeQueryExecutorMetrics() throws Exception {
        mockMvc.perform(get("/api/v1/auth/providers"))
                .andExpect(status().isOk());

        mockMvc.perform(get("/actuator/health"))
                .andExpect(status().isOk());

        mockMvc.perform(get("/actuator/prometheus")
                        .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user("admin").roles("ORG_ADMIN")))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("pulsetrace_clickhouse_query_active")));
    }
}
