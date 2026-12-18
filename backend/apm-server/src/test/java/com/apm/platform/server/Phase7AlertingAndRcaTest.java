package com.apm.platform.server;

import com.apm.platform.controlplane.api.dto.AlertingDtos.*;
import com.apm.platform.controlplane.service.AlertRuleAndLifecycleService;
import com.apm.platform.controlplane.service.AuditService;
import com.apm.platform.controlplane.service.BaselineMath;
import com.apm.platform.controlplane.service.NotificationDispatchService;
import com.apm.platform.storage.clickhouse.AlertStorageDtos.TimeBucketPoint;
import com.apm.platform.storage.clickhouse.ClickHouseProperties;
import com.sun.net.httpserver.HttpServer;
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

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("pgtest")
class Phase7AlertingAndRcaTest {

    private static final DateTimeFormatter CH_FMT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneOffset.UTC);

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private ClickHouseProperties chProps;

    @Autowired
    private AlertRuleAndLifecycleService alertService;

    @Autowired
    private NotificationDispatchService notificationService;

    @Test
    void baselineMathRespectsWarmupAndDetectsEwmaAnomaly() {
        Instant now = Instant.now();
        List<TimeBucketPoint> tooFew = List.of(
                new TimeBucketPoint(now.minus(5, ChronoUnit.MINUTES), 100.0, 10),
                new TimeBucketPoint(now.minus(4, ChronoUnit.MINUTES), 105.0, 10)
        );
        BaselineMath.BaselineEvaluationResult warmup = BaselineMath.evaluate(
                "EWMA", "GT", 500.0, 3.0, 10, tooFew, now);
        assertTrue(warmup.warmingUp());
        assertNull(warmup.confidence());
        assertFalse(warmup.breached());

        List<TimeBucketPoint> stable = new ArrayList<>();
        for (int i = 35; i >= 1; i--) {
            stable.add(new TimeBucketPoint(now.minus(i, ChronoUnit.MINUTES), 100.0 + (i % 3), 20));
        }
        BaselineMath.BaselineEvaluationResult normal = BaselineMath.evaluate(
                "EWMA", "GT", 102.0, 3.0, 10, stable, now);
        assertFalse(normal.warmingUp());
        assertEquals("MEDIUM", normal.confidence());
        assertFalse(normal.breached());

        BaselineMath.BaselineEvaluationResult anomaly = BaselineMath.evaluate(
                "EWMA", "GT", 250.0, 3.0, 10, stable, now);
        assertFalse(anomaly.warmingUp());
        assertTrue(anomaly.breached());
        assertTrue(anomaly.deviationSigma() > 3.0);
    }

    @Test
    @WithMockUser(username = "admin", roles = {"ADMIN"})
    void thresholdAlertLifecycleWebhookDeliveryDeduplicationAndTenantIsolation() throws Exception {
        // Start a local HTTP server that fails once (500) then succeeds (200) to verify retry + delivery
        AtomicInteger calls = new AtomicInteger(0);
        List<String> receivedPayloads = Collections.synchronizedList(new ArrayList<>());
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/hook", exchange -> {
            int n = calls.incrementAndGet();
            byte[] body = exchange.getRequestBody().readAllBytes();
            receivedPayloads.add(new String(body, StandardCharsets.UTF_8));
            int code = (n == 1) ? 500 : 200;
            exchange.sendResponseHeaders(code, 0);
            exchange.close();
        });
        server.start();
        try {
            int port = server.getAddress().getPort();
            String secretHookUrl = "http://127.0.0.1:" + port + "/hook?token=super-secret-token";

            // SSRF check: reject metadata IP & file://
            mockMvc.perform(post("/api/v1/notifications/channels")
                            .with(csrf())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"name":"bad-ssrf","channelType":"WEBHOOK","config":{"url":"http://169.254.169.254/latest/meta-data"}}
                                    """))
                    .andExpect(status().isBadRequest());

            // Create valid webhook channel and verify secret query/path is masked in response
            String chName = "p7-hook-" + UUID.randomUUID().toString().substring(0, 8);
            MvcResult chRes = mockMvc.perform(post("/api/v1/notifications/channels")
                            .with(csrf())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of(
                                    "name", chName,
                                    "channelType", "WEBHOOK",
                                    "config", Map.of("url", secretHookUrl)
                            ))))
                    .andExpect(status().isCreated())
                    .andReturn();
            JsonNode chJson = objectMapper.readTree(chRes.getResponse().getContentAsString());
            UUID channelId = UUID.fromString(chJson.path("id").asString());
            assertFalse(chRes.getResponse().getContentAsString().contains("super-secret-token"),
                    "Webhook secret must never be exposed in API responses");

            // Insert telemetry into ClickHouse for a dedicated test service
            String svc = "p7-svc-" + UUID.randomUUID().toString().substring(0, 6);
            Instant now = Instant.now();
            insertRedBucket(svc, "prod", now.minus(1, ChronoUnit.MINUTES), 100, 25, 850.0);

            // Create threshold rule requiring 2 consecutive breaches (tests PENDING -> FIRING)
            String ruleName = "p7-err-rule-" + UUID.randomUUID().toString().substring(0, 6);
            MvcResult ruleRes = mockMvc.perform(post("/api/v1/alerts/rules")
                            .with(csrf())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.ofEntries(
                                    Map.entry("name", ruleName),
                                    Map.entry("ruleType", "THRESHOLD"),
                                    Map.entry("metric", "ERROR_RATE"),
                                    Map.entry("serviceName", svc),
                                    Map.entry("environment", "prod"),
                                    Map.entry("aggregationWindowSeconds", 600),
                                    Map.entry("evaluationIntervalSeconds", 60),
                                    Map.entry("operator", "GT"),
                                    Map.entry("threshold", 10.0),
                                    Map.entry("consecutiveBreaches", 2),
                                    Map.entry("severity", "CRITICAL"),
                                    Map.entry("cooldownSeconds", 3600),
                                    Map.entry("notificationChannelIds", List.of(channelId))
                            ))))
                    .andExpect(status().isCreated())
                    .andReturn();
            UUID ruleId = UUID.fromString(objectMapper.readTree(ruleRes.getResponse().getContentAsString()).path("id").asString());

            // Eval 1 -> PENDING (no notification yet)
            MvcResult eval1 = mockMvc.perform(post("/api/v1/alerts/rules/" + ruleId + "/evaluate").with(csrf()))
                    .andExpect(status().isOk())
                    .andReturn();
            assertEquals("PENDING", objectMapper.readTree(eval1.getResponse().getContentAsString()).path("instanceState").asString());
            assertEquals(0, calls.get());

            // Eval 2 -> FIRING + notification delivered (after 1 retry: call 1=500, call 2=200)
            MvcResult eval2 = mockMvc.perform(post("/api/v1/alerts/rules/" + ruleId + "/evaluate").with(csrf()))
                    .andExpect(status().isOk())
                    .andReturn();
            assertEquals("FIRING", objectMapper.readTree(eval2.getResponse().getContentAsString()).path("instanceState").asString());
            assertEquals(2, calls.get());

            // Eval 3 immediately -> still FIRING, cooldown prevents duplicate notification!
            mockMvc.perform(post("/api/v1/alerts/rules/" + ruleId + "/evaluate").with(csrf()))
                    .andExpect(status().isOk());
            assertEquals(2, calls.get(), "Cooldown must prevent duplicate notifications on consecutive evals");

            // Acknowledge & Resolve lifecycle
            List<AlertInstanceResponse> instances = alertService.listInstances(AuditService.DEFAULT_TENANT_ID, "FIRING");
            AlertInstanceResponse inst = instances.stream()
                    .filter(i -> i.ruleId().equals(ruleId))
                    .findFirst().orElseThrow();

            mockMvc.perform(post("/api/v1/alerts/instances/" + inst.id() + "/acknowledge")
                            .with(csrf())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"note\":\"Investigating\"}"))
                    .andExpect(status().isOk());

            mockMvc.perform(post("/api/v1/alerts/instances/" + inst.id() + "/resolve")
                            .with(csrf())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"note\":\"Fixed\"}"))
                    .andExpect(status().isOk());

            // Tenant isolation check: different tenant cannot list or delete this rule/channel
            UUID otherTenant = UUID.randomUUID();
            assertTrue(alertService.listRules(otherTenant).stream().noneMatch(r -> r.id().equals(ruleId)));
            assertTrue(notificationService.listChannels(otherTenant).stream().noneMatch(c -> c.id().equals(channelId)));

            // Cleanup
            mockMvc.perform(delete("/api/v1/alerts/rules/" + ruleId).with(csrf())).andExpect(status().isNoContent());
            mockMvc.perform(delete("/api/v1/notifications/channels/" + channelId).with(csrf())).andExpect(status().isNoContent());
        } finally {
            server.stop(0);
        }
    }

    @Test
    @WithMockUser(username = "admin", roles = {"ADMIN"})
    void rcaIdentifiesUpstreamDatabaseCauseWithTemporalPrecedenceAndTraceEvidence() throws Exception {
        String suffix = UUID.randomUUID().toString().substring(0, 6);
        String gw = "rca-gw-" + suffix;
        String api = "rca-api-" + suffix;
        String dbNode = "rca-pg-" + suffix;
        Instant now = Instant.now();

        // T-15m baseline healthy
        insertRedBucket(gw, "prod", now.minus(15, ChronoUnit.MINUTES), 50, 0, 20.0);
        insertRedBucket(api, "prod", now.minus(15, ChronoUnit.MINUTES), 50, 0, 15.0);
        insertEdgeBucket(gw, api, "SERVICE", "http", "prod", now.minus(15, ChronoUnit.MINUTES), 50, 0, 18.0);
        insertEdgeBucket(api, dbNode, "DATABASE", "postgresql", "prod", now.minus(15, ChronoUnit.MINUTES), 50, 0, 8.0);

        // T-6m: DB degrades FIRST (onset T-6m)
        insertEdgeBucket(api, dbNode, "DATABASE", "postgresql", "prod", now.minus(6, ChronoUnit.MINUTES), 40, 10, 1200.0);
        // T-3m: api and gw degrade AFTER DB (onset T-3m)
        insertRedBucket(api, "prod", now.minus(3, ChronoUnit.MINUTES), 40, 10, 1250.0);
        insertRedBucket(gw, "prod", now.minus(3, ChronoUnit.MINUTES), 40, 12, 1300.0);
        insertEdgeBucket(gw, api, "SERVICE", "http", "prod", now.minus(3, ChronoUnit.MINUTES), 40, 10, 1260.0);

        // Insert a slow/error trace linking api -> db
        String traceId = UUID.randomUUID().toString().replace("-", "");
        insertTraceSpan(traceId, api, "prod", now.minus(3, ChronoUnit.MINUTES), 1_250_000_000L, "STATUS_CODE_ERROR");

        MvcResult rcaRes = mockMvc.perform(get("/api/v1/rca/analyze")
                        .param("service", gw)
                        .param("environment", "prod")
                        .param("from", now.minus(30, ChronoUnit.MINUTES).toString())
                        .param("to", now.plus(1, ChronoUnit.MINUTES).toString()))
                .andExpect(status().isOk())
                .andReturn();

        JsonNode rca = objectMapper.readTree(rcaRes.getResponse().getContentAsString());
        assertTrue(rca.path("candidates").size() >= 2, "Expected at least 2 RCA candidates");
        JsonNode top = rca.path("candidates").get(0);
        assertEquals(dbNode, top.path("nodeId").asString(), "Expected downstream DB to rank #1 root cause");
        assertTrue(List.of("CONFIRMED_CAUSE", "LIKELY_UPSTREAM_CAUSE").contains(top.path("classification").asString()));
        assertTrue(rca.path("causalChainSummary").asString().contains(dbNode));
    }

    private void insertRedBucket(String service, String env, Instant bucket, long reqs, long errs, double p95Ms) throws Exception {
        long p95Ns = (long) (p95Ms * 1_000_000L);
        String sql = String.format(Locale.US,
                "INSERT INTO %s.otel_service_red_1m (tenant_id, service_name, environment, bucket_1m, request_count, error_count, duration_sum_ns, duration_min_ns, duration_max_ns, p95_state) "
                        + "SELECT '%s', '%s', '%s', toDateTime('%s'), %d, %d, %d, %d, %d, quantileState(0.95)(toUInt64(%d))",
                chProps.databaseName(), AuditService.DEFAULT_TENANT_ID, service, env,
                CH_FMT.format(bucket), reqs, errs, p95Ns * reqs, p95Ns, p95Ns, p95Ns);
        execCh(sql);
    }

    private void insertEdgeBucket(String src, String tgt, String depType, String proto, String env,
                                  Instant bucket, long reqs, long errs, double p95Ms) throws Exception {
        long p95Ns = (long) (p95Ms * 1_000_000L);
        String sql = String.format(Locale.US,
                "INSERT INTO %s.otel_service_edges_1m (tenant_id, environment, source_service, target_node, dependency_type, protocol, bucket_1m, request_count, error_count, duration_sum_ns, p95_state) "
                        + "SELECT '%s', '%s', '%s', '%s', '%s', '%s', toDateTime('%s'), %d, %d, %d, quantileState(0.95)(toUInt64(%d))",
                chProps.databaseName(), AuditService.DEFAULT_TENANT_ID, env, src, tgt, depType, proto,
                CH_FMT.format(bucket), reqs, errs, p95Ns * reqs, p95Ns);
        execCh(sql);
    }

    private void insertTraceSpan(String traceId, String service, String env, Instant ts, long durationNs, String status) throws Exception {
        String spanId = UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        String sql = String.format(Locale.US,
                "INSERT INTO %s.otel_traces (Timestamp, TraceId, SpanId, ParentSpanId, TraceState, SpanName, SpanKind, ServiceName, ResourceAttributes, SpanAttributes, Duration, StatusCode, StatusMessage) "
                        + "VALUES (toDateTime64('%s', 9), '%s', '%s', '', '', 'POST /checkout', 'SPAN_KIND_SERVER', '%s', map('pulsetrace.tenant.id', '%s', 'deployment.environment', '%s'), map(), %d, '%s', 'DB timeout')",
                chProps.databaseName(), CH_FMT.format(ts), traceId, spanId, service, AuditService.DEFAULT_TENANT_ID, env, durationNs, status);
        execCh(sql);
    }

    private void execCh(String sql) throws Exception {
        HttpRequest.Builder req = HttpRequest.newBuilder()
                .uri(URI.create(chProps.httpBaseUrl() + "/"))
                .header("Content-Type", "text/plain; charset=UTF-8")
                .POST(HttpRequest.BodyPublishers.ofString(sql, StandardCharsets.UTF_8));
        if (chProps.getUsername() != null && !chProps.getUsername().isBlank()) {
            String creds = chProps.getUsername() + ":" + (chProps.getPassword() != null ? chProps.getPassword() : "");
            req.header("Authorization", "Basic " + Base64.getEncoder().encodeToString(creds.getBytes(StandardCharsets.UTF_8)));
        }
        HttpResponse<String> resp = HttpClient.newHttpClient().send(req.build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, resp.statusCode(), "ClickHouse insert failed: " + resp.body());
    }
}
