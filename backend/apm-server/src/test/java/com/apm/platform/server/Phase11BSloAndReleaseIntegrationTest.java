package com.apm.platform.server;

import com.apm.platform.controlplane.repository.AlertInstanceRepository;
import com.apm.platform.controlplane.repository.AuditEventRepository;
import com.apm.platform.controlplane.service.ApiKeyService;
import com.apm.platform.controlplane.service.ApplicationService;
import com.apm.platform.controlplane.service.SloService;
import com.apm.platform.storage.clickhouse.ClickHouseProperties;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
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
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.UUID;

import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("pgtest")
class Phase11BSloAndReleaseIntegrationTest {

    private static final UUID DEFAULT_TENANT = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final DateTimeFormatter CH_TS =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneOffset.UTC);

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private ClickHouseProperties chProps;
    @Autowired private ApplicationService applicationService;
    @Autowired private ApiKeyService apiKeyService;
    @Autowired private SloService sloService;
    @Autowired private AlertInstanceRepository alertInstanceRepository;
    @Autowired private AuditEventRepository auditEventRepository;

    @Test
    void endToEndSloBurnRateDeploymentCorrelationAndRcaWorkflow() throws Exception {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String service = "checkout-11b-" + suffix;
        Instant now = Instant.now().truncatedTo(ChronoUnit.MINUTES);
        Instant deployedAt = now.minus(10, ChronoUnit.MINUTES);

        // 1. Normal pre-deployment traffic (25m..12m ago: 100 req, 0 err, 40ms)
        insertTraceAndRollup(DEFAULT_TENANT, service, "prod", "v1.0.0", now.minus(20, ChronoUnit.MINUTES), 100, 0, 40_000_000L);
        insertTraceAndRollup(DEFAULT_TENANT, service, "prod", "v1.0.0", now.minus(15, ChronoUnit.MINUTES), 100, 0, 45_000_000L);

        // 2. Post-deployment regression traffic (8m..1m ago: 100 req, 20 err = 20% errors, 350ms latency)
        insertTraceAndRollup(DEFAULT_TENANT, service, "prod", "v1.1.0", now.minus(5, ChronoUnit.MINUTES), 50, 10, 350_000_000L);
        insertTraceAndRollup(DEFAULT_TENANT, service, "prod", "v1.1.0", now.minus(2, ChronoUnit.MINUTES), 50, 10, 400_000_000L);

        // 3. RBAC: VIEWER cannot create SLO or Deployment
        mockMvc.perform(post("/api/v1/slos")
                        .with(user("viewer").roles("VIEWER")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"Denied","serviceName":"%s","environment":"prod","sliType":"AVAILABILITY","evaluationWindowDays":30,"targetPercentage":99.9}
                                """.formatted(service)))
                .andExpect(status().isForbidden());

        // 4. Create SLO (99.9% Availability, 30d window, MULTI_WINDOW_SRE)
        MvcResult sloRes = mockMvc.perform(post("/api/v1/slos")
                        .with(user("admin").roles("ORG_ADMIN")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "name": "Checkout Availability %s",
                                  "description": "99.9%% availability target",
                                  "serviceName": "%s",
                                  "environment": "prod",
                                  "sliType": "AVAILABILITY",
                                  "evaluationWindowDays": 30,
                                  "targetPercentage": 99.9,
                                  "burnRatePolicy": "MULTI_WINDOW_SRE",
                                  "fastBurnThreshold": 14.4,
                                  "slowBurnThreshold": 6.0,
                                  "minSampleRequests": 20,
                                  "severity": "CRITICAL"
                                }
                                """.formatted(suffix, service)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.linkedAlertRuleId").isNotEmpty())
                .andReturn();

        JsonNode sloJson = objectMapper.readTree(sloRes.getResponse().getContentAsString());
        String sloId = sloJson.get("id").asString();
        UUID linkedRuleId = UUID.fromString(sloJson.get("linkedAlertRuleId").asString());

        // 5. Evaluate SLO & verify multi-window burn rate + FIRING alert
        mockMvc.perform(post("/api/v1/slos/" + sloId + "/evaluate")
                        .with(user("admin").roles("ORG_ADMIN")).with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.healthState").value("BUDGET_EXHAUSTED"))
                .andExpect(jsonPath("$.alertState").value("FIRING"))
                .andExpect(jsonPath("$.errorBudget.totalBudgetPercent").value(closeTo(0.1, 0.001)))
                .andExpect(jsonPath("$.errorBudget.sufficientData").value(true))
                .andExpect(jsonPath("$.burnWindows", hasSize(4)))
                .andExpect(jsonPath("$.burnWindows[0].label").value("5m / 1h"))
                .andExpect(jsonPath("$.burnWindows[0].breaching").value(true));

        assertFalse(alertInstanceRepository.findByTenantIdAndStateInOrderByUpdatedAtDesc(
                DEFAULT_TENANT, java.util.List.of("FIRING")).isEmpty());

        // 6. Insufficient-data SLO (no traffic service must never report 100% availability)
        MvcResult noTrafficRes = mockMvc.perform(post("/api/v1/slos")
                        .with(user("admin").roles("ORG_ADMIN")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"NoTraffic %s","serviceName":"ghost-svc-%s","environment":"prod","sliType":"AVAILABILITY","evaluationWindowDays":7,"targetPercentage":99.9,"minSampleRequests":20}
                                """.formatted(suffix, suffix)))
                .andExpect(status().isCreated())
                .andReturn();
        String noTrafficId = objectMapper.readTree(noTrafficRes.getResponse().getContentAsString()).get("id").asString();
        mockMvc.perform(get("/api/v1/slos/" + noTrafficId + "/status").with(user("viewer").roles("VIEWER")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.healthState").value("INSUFFICIENT_DATA"))
                .andExpect(jsonPath("$.errorBudget.sufficientData").value(false))
                .andExpect(jsonPath("$.errorBudget.consumedBudgetPercent").value(nullValue()))
                .andExpect(jsonPath("$.errorBudget.remainingBudgetPercent").value(nullValue()));

        // 7. Record Deployment Marker with secret metadata redaction + idempotency
        String deployPayload = """
                {
                  "serviceName": "%s",
                  "environment": "prod",
                  "version": "v1.1.0",
                  "deploymentId": "dep-%s",
                  "idempotencyKey": "idem-%s",
                  "status": "COMPLETED",
                  "source": "github-actions",
                  "commitSha": "abc1234",
                  "deployedAt": "%s",
                  "metadata": {"pipeline": "ci", "api_token": "super-secret-value"}
                }
                """.formatted(service, suffix, suffix, deployedAt.toString());

        MvcResult depRes = mockMvc.perform(post("/api/v1/releases/deployments")
                        .with(user("admin").roles("ORG_ADMIN")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(deployPayload))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.deduplicated").value(false))
                .andExpect(jsonPath("$.metadata.api_token").value("[REDACTED]"))
                .andReturn();

        String depId = objectMapper.readTree(depRes.getResponse().getContentAsString()).get("id").asString();

        // Duplicate delivery returns deduplicated=true
        mockMvc.perform(post("/api/v1/releases/deployments")
                        .with(user("admin").roles("ORG_ADMIN")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(deployPayload))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value(depId))
                .andExpect(jsonPath("$.deduplicated").value(true));

        // 8. Regression Analysis classifies REGRESSION_OBSERVED
        mockMvc.perform(get("/api/v1/releases/deployments/" + depId + "/regression?windowMinutes=30")
                        .with(user("viewer").roles("VIEWER")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.classification").value("REGRESSION_OBSERVED"))
                .andExpect(jsonPath("$.errorRateDeltaPct").value(greaterThan(5.0)))
                .andExpect(jsonPath("$.p95DeltaMs").value(greaterThan(100.0)));

        // 9. RCA Integration surfaces deployment correlation
        mockMvc.perform(get("/api/v1/rca/analyze")
                        .param("service", service)
                        .param("environment", "prod")
                        .param("from", now.minus(30, ChronoUnit.MINUTES).toString())
                        .param("to", now.toString())
                        .with(user("admin").roles("ORG_ADMIN")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.deploymentCorrelations", hasSize(greaterThanOrEqualTo(1))))
                .andExpect(jsonPath("$.deploymentCorrelations[0].version").value("v1.1.0"))
                .andExpect(jsonPath("$.deploymentCorrelations[0].classification").value("REGRESSION_OBSERVED"));

        // 10. ShedLock scheduled evaluation runs cleanly without exceptions
        sloService.scheduledEvaluateAll();

        // 11. Audit events recorded and visible in /api/v1/audit
        mockMvc.perform(get("/api/v1/audit?limit=20").with(user("admin").roles("ORG_ADMIN")))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("SLO_CREATED")))
                .andExpect(content().string(containsString("DEPLOYMENT_RECORDED")));
    }

    private void insertTraceAndRollup(
            UUID tenantId, String service, String env, String version,
            Instant ts, int reqCount, int errCount, long durationNs
    ) throws Exception {
        String bucket = CH_TS.format(ts);
        String db = chProps.databaseName();
        execCh("INSERT INTO " + db + ".otel_service_red_1m "
                + "(tenant_id, service_name, environment, bucket_1m, request_count, error_count, duration_sum_ns, duration_min_ns, duration_max_ns, p95_state) "
                + "SELECT '" + tenantId + "', '" + service + "', '" + env + "', toDateTime('" + bucket + "', 'UTC'), "
                + reqCount + ", " + errCount + ", " + (reqCount * durationNs) + ", " + durationNs + ", " + durationNs + ", "
                + "quantileState(0.95)(toUInt64(" + durationNs + "))");

        String traceSql = "INSERT INTO " + db + ".otel_traces "
                + "(Timestamp, TraceId, SpanId, ParentSpanId, TraceState, SpanName, SpanKind, ServiceName, ResourceAttributes, ScopeName, ScopeVersion, SpanAttributes, Duration, StatusCode, StatusMessage) VALUES "
                + "(parseDateTime64BestEffort('" + ts + "', 9), '" + UUID.randomUUID().toString().replace("-", "") + "', "
                + "'" + UUID.randomUUID().toString().replace("-", "").substring(0, 16) + "', '', '', 'POST /checkout', 'Server', '" + service + "', "
                + "{'pulsetrace.tenant.id':'" + tenantId + "','deployment.environment.name':'" + env + "','service.version':'" + version + "'}, "
                + "'test', '1.0', {}, " + durationNs + ", '" + (errCount > 0 ? "Error" : "Ok") + "', '')";
        for (int i = 0; i < 6; i++) {
            execCh(traceSql);
        }
    }

    private void execCh(String sql) throws Exception {
        HttpClient client = HttpClient.newHttpClient();
        HttpRequest.Builder req = HttpRequest.newBuilder()
                .uri(URI.create(chProps.httpBaseUrl() + "/"))
                .header("Content-Type", "text/plain; charset=UTF-8")
                .POST(HttpRequest.BodyPublishers.ofString(sql, StandardCharsets.UTF_8));
        if (chProps.getUsername() != null && !chProps.getUsername().isBlank()) {
            String creds = Base64.getEncoder().encodeToString(
                    (chProps.getUsername() + ":" + (chProps.getPassword() == null ? "" : chProps.getPassword())).getBytes(StandardCharsets.UTF_8));
            req.header("Authorization", "Basic " + creds);
        }
        HttpResponse<String> resp = client.send(req.build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, resp.statusCode(), "ClickHouse SQL failed: " + resp.body());
    }
}
