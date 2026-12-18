package com.apm.platform.server;

import com.apm.platform.controlplane.domain.ApiKeyEntity;
import com.apm.platform.controlplane.repository.ApiKeyRepository;
import com.apm.platform.controlplane.service.ApiKeyService;
import com.apm.platform.controlplane.service.AuditService;
import com.apm.platform.storage.clickhouse.ClickHouseProperties;
import com.apm.platform.storage.clickhouse.ClickHouseTelemetryQueryService;
import com.apm.platform.storage.clickhouse.TelemetryDtos.ServiceSummaryDto;
import com.apm.platform.storage.clickhouse.TelemetryDtos.TraceDetailDto;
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
import java.util.Base64;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("pgtest")
class Phase3OtlpAuthAndClickHouseTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private ApiKeyRepository apiKeyRepository;

    @Autowired
    private ClickHouseProperties clickHouseProperties;

    @Autowired
    private ClickHouseTelemetryQueryService queryService;

    @Test
    @WithMockUser(username = "test-admin", roles = "ADMIN")
    void internalOtlpAuthValidatesCachesAndEvictsOnRevocation() throws Exception {
        String svc = "p3-auth-" + UUID.randomUUID().toString().substring(0, 8);
        MvcResult appRes = mockMvc.perform(post("/api/v1/applications").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"P3 Auth App\",\"serviceName\":\"" + svc + "\",\"language\":\"java\",\"environment\":\"default\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        String appId = objectMapper.readTree(appRes.getResponse().getContentAsString()).get("id").asString();

        MvcResult keyRes = mockMvc.perform(post("/api/v1/applications/" + appId + "/api-keys").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"label\":\"p3-auth-key\",\"environmentName\":\"default\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        JsonNode keyJson = objectMapper.readTree(keyRes.getResponse().getContentAsString());
        String keyId = keyJson.get("id").asString();
        String rawKey = keyJson.get("rawKey").asString();

        // Missing & invalid keys fail closed (401)
        mockMvc.perform(post("/api/v1/internal/auth/otlp/v1/traces")
                        .header("X-PulseTrace-Internal-Secret", "test-internal-otlp-secret-10a"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/v1/internal/auth/otlp/v1/traces")
                        .header("X-PulseTrace-Internal-Secret", "test-internal-otlp-secret-10a")
                        .header("X-APM-API-Key", "pt_invalid_0000"))
                .andExpect(status().isUnauthorized());

        // Valid key returns 200 with authoritative tenant, app, and env headers
        mockMvc.perform(post("/api/v1/internal/auth/otlp/v1/traces")
                        .header("X-PulseTrace-Internal-Secret", "test-internal-otlp-secret-10a")
                        .header("X-APM-API-Key", rawKey))
                .andExpect(status().isOk())
                .andExpect(header().string("X-PulseTrace-Tenant-Id", AuditService.DEFAULT_TENANT_ID.toString()))
                .andExpect(header().string("X-PulseTrace-Application-Id", appId))
                .andExpect(header().exists("X-PulseTrace-Environment-Id"));

        // Revoke key -> cache invalidated immediately -> 401
        mockMvc.perform(post("/api/v1/api-keys/" + keyId + "/revoke").with(csrf()))
                .andExpect(status().isNoContent());

        mockMvc.perform(post("/api/v1/internal/auth/otlp/v1/traces")
                        .header("X-PulseTrace-Internal-Secret", "test-internal-otlp-secret-10a")
                        .header("X-APM-API-Key", rawKey))
                .andExpect(status().isUnauthorized());

        // Expired key -> 401
        MvcResult key2Res = mockMvc.perform(post("/api/v1/applications/" + appId + "/api-keys").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"label\":\"p3-exp-key\",\"environmentName\":\"default\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        JsonNode key2Json = objectMapper.readTree(key2Res.getResponse().getContentAsString());
        String expRawKey = key2Json.get("rawKey").asString();
        ApiKeyEntity expEntity = apiKeyRepository.findById(UUID.fromString(key2Json.get("id").asString())).orElseThrow();
        expEntity.setExpiresAt(Instant.now().minusSeconds(60));
        apiKeyRepository.save(expEntity);

        mockMvc.perform(post("/api/v1/internal/auth/otlp/v1/traces")
                        .header("X-PulseTrace-Internal-Secret", "test-internal-otlp-secret-10a")
                        .header("X-APM-API-Key", expRawKey))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @WithMockUser(username = "test-admin", roles = "ADMIN")
    void clickHouseQueriesEnforceTenantIsolation() throws Exception {
        UUID tenant1 = AuditService.DEFAULT_TENANT_ID;
        UUID tenant2 = UUID.fromString("00000000-0000-0000-0000-000000000002");

        String t1TraceId = UUID.randomUUID().toString().replace("-", "");
        String t2TraceId = UUID.randomUUID().toString().replace("-", "");
        String t1Service = "t1-svc-" + t1TraceId.substring(0, 6);
        String t2Service = "t2-svc-" + t2TraceId.substring(0, 6);

        insertTestSpan(tenant1, t1TraceId, t1Service);
        insertTestSpan(tenant2, t2TraceId, t2Service);

        List<ServiceSummaryDto> t1Services = queryService.listServices(
                tenant1, null, null, Instant.now().minusSeconds(300), Instant.now().plusSeconds(60));
        assertTrue(t1Services.stream().anyMatch(s -> s.serviceName().equals(t1Service)));
        assertFalse(t1Services.stream().anyMatch(s -> s.serviceName().equals(t2Service)),
                "Tenant 1 must never observe Tenant 2 services");

        TraceDetailDto detail = queryService.getTraceDetail(tenant1, t1TraceId);
        assertEquals(t1Service, detail.rootServiceName());

        // Tenant 1 HTTP endpoint cannot access Tenant 2 trace
        mockMvc.perform(get("/api/v1/telemetry/traces/" + t2TraceId))
                .andExpect(status().isNotFound());

        mockMvc.perform(get("/api/v1/telemetry/services"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.serviceName=='" + t2Service + "')]").isEmpty());
    }

    private void insertTestSpan(UUID tenantId, String traceId, String serviceName) throws Exception {
        String spanId = UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        String sql = String.format(
                "INSERT INTO %s.otel_traces (Timestamp, TraceId, SpanId, ParentSpanId, SpanName, SpanKind, ServiceName, ResourceAttributes, SpanAttributes, Duration, StatusCode) "
                        + "VALUES (now64(9), '%s', '%s', '', 'GET /test', 'Server', '%s', {'pulsetrace.tenant.id':'%s','deployment.environment.name':'prod'}, {'http.request.method':'GET','http.route':'/test'}, 15000000, 'Ok')",
                clickHouseProperties.databaseName(), traceId, spanId, serviceName, tenantId);

        HttpRequest.Builder req = HttpRequest.newBuilder()
                .uri(URI.create(clickHouseProperties.httpBaseUrl() + "/"))
                .POST(HttpRequest.BodyPublishers.ofString(sql, StandardCharsets.UTF_8));
        if (clickHouseProperties.getUsername() != null && !clickHouseProperties.getUsername().isBlank()) {
            String creds = clickHouseProperties.getUsername() + ":" +
                    (clickHouseProperties.getPassword() != null ? clickHouseProperties.getPassword() : "");
            req.header("Authorization", "Basic " + Base64.getEncoder().encodeToString(creds.getBytes(StandardCharsets.UTF_8)));
        }
        HttpResponse<String> resp = HttpClient.newHttpClient().send(req.build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, resp.statusCode(), "ClickHouse test insert failed: " + resp.body());
    }
}
