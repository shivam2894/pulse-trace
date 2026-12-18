package com.apm.platform.server;

import com.apm.platform.controlplane.domain.RoleEntity;
import com.apm.platform.controlplane.domain.TenantEntity;
import com.apm.platform.controlplane.domain.UserEntity;
import com.apm.platform.controlplane.repository.RoleRepository;
import com.apm.platform.controlplane.repository.TenantRepository;
import com.apm.platform.controlplane.repository.UserRepository;
import com.apm.platform.controlplane.security.InternalServiceAuthProperties;
import com.apm.platform.controlplane.security.SecurityConfig;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("pgtest")
class Phase13AOpampFleetTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private InternalServiceAuthProperties internalAuthProps;
    @Autowired private TenantRepository tenantRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private RoleRepository roleRepository;
    @Autowired private PasswordEncoder passwordEncoder;

    private MockHttpSession loginAs(String username, String password) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"" + username + "\",\"password\":\"" + password + "\"}"))
                .andExpect(status().isOk())
                .andReturn();
        return (MockHttpSession) res.getRequest().getSession(false);
    }

    private UserEntity createTenantUser(TenantEntity tenant, String username, String roleName, String rawPassword) {
        RoleEntity role = roleRepository.findByName(roleName).orElseThrow();
        UserEntity user = new UserEntity();
        user.setTenantId(tenant.getId());
        user.setUsername(username);
        user.setEmail(username + "@pulsetrace.test");
        user.setDisplayName(username);
        user.setPasswordHash(passwordEncoder.encode(rawPassword));
        user.setAuthProvider("LOCAL");
        user.setStatus("ACTIVE");
        user.setRoles(Set.of(role));
        return userRepository.save(user);
    }

    @Test
    void internalOpampAuthRejectsMissingOrWrongSecretAndInvalidApiKey() throws Exception {
        // Missing internal secret -> 401
        mockMvc.perform(post("/api/v1/internal/opamp/authenticate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"apiKey\":\"pt_invalid\"}"))
                .andExpect(status().isUnauthorized());

        // Wrong internal secret -> 401
        mockMvc.perform(post("/api/v1/internal/opamp/authenticate")
                        .header(SecurityConfig.INTERNAL_OTLP_SECRET_HEADER, "wrong-secret")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"apiKey\":\"pt_invalid\"}"))
                .andExpect(status().isUnauthorized());

        // Valid internal secret + invalid API key -> 401
        mockMvc.perform(post("/api/v1/internal/opamp/authenticate")
                        .header(SecurityConfig.INTERNAL_OTLP_SECRET_HEADER, internalAuthProps.getOtlpAuthSecret())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"apiKey\":\"pt_invalid_key_12345\"}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void opampLifecycleTenantIsolationRbacAndSecretRedaction() throws Exception {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String internalSecret = internalAuthProps.getOtlpAuthSecret();
        assertNotNull(internalSecret);
        assertFalse(internalSecret.isBlank());

        // Tenant A (default) admin & viewer
        TenantEntity tenantA = tenantRepository.findBySlug("default").orElseThrow();
        String adminAUser = "p13a-admin-a-" + suffix;
        String viewerAUser = "p13a-viewer-a-" + suffix;
        createTenantUser(tenantA, adminAUser, "ORG_ADMIN", "Pass1234!");
        createTenantUser(tenantA, viewerAUser, "VIEWER", "Pass1234!");

        // Tenant B admin
        TenantEntity tenantB = new TenantEntity();
        tenantB.setSlug("tenant-b-" + suffix);
        tenantB.setName("Tenant B " + suffix);
        tenantB = tenantRepository.save(tenantB);
        String adminBUser = "p13a-admin-b-" + suffix;
        createTenantUser(tenantB, adminBUser, "ORG_ADMIN", "Pass1234!");

        MockHttpSession sessionAdminA = loginAs(adminAUser, "Pass1234!");
        MockHttpSession sessionViewerA = loginAs(viewerAUser, "Pass1234!");
        MockHttpSession sessionAdminB = loginAs(adminBUser, "Pass1234!");

        // Create app + API key in Tenant A
        MvcResult appRes = mockMvc.perform(post("/api/v1/applications").session(sessionAdminA).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Fleet App\",\"serviceName\":\"fleet-svc-" + suffix + "\",\"language\":\"java\",\"environment\":\"default\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        String appIdA = objectMapper.readTree(appRes.getResponse().getContentAsString()).get("id").asText();

        MvcResult keyRes = mockMvc.perform(post("/api/v1/applications/" + appIdA + "/api-keys").session(sessionAdminA).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"label\":\"opamp-key\",\"environmentName\":\"default\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        String rawKeyA = objectMapper.readTree(keyRes.getResponse().getContentAsString()).get("rawKey").asText();

        // Authenticate via internal OpAMP endpoint
        MvcResult authRes = mockMvc.perform(post("/api/v1/internal/opamp/authenticate")
                        .header(SecurityConfig.INTERNAL_OTLP_SECRET_HEADER, internalSecret)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"apiKey\":\"" + rawKeyA + "\"}"))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode authJson = objectMapper.readTree(authRes.getResponse().getContentAsString());
        assertEquals(tenantA.getId().toString(), authJson.get("tenantId").asText());
        assertEquals(appIdA, authJson.get("applicationId").asText());

        // Report OpAMP agent status with sensitive YAML secret to verify redaction
        String instanceUid = "01945000-0000-7000-8000-" + suffix + "0001";
        String reportBody = """
                {
                  "tenantId": "%s",
                  "applicationId": "%s",
                  "instanceUid": "%s",
                  "agentType": "OTEL_SUPERVISOR",
                  "agentName": "collector-%s",
                  "serviceIdentity": "otelcol-contrib",
                  "agentVersion": "0.167.0",
                  "runtimePlatform": "linux/amd64",
                  "hostName": "node-1",
                  "connectionStatus": "CONNECTED",
                  "capabilities": {"acceptsRemoteConfig": true, "reportsEffectiveConfig": true, "reportsHealth": true},
                  "healthStatus": "HEALTHY",
                  "effectiveConfigYaml": "exporters:\\n  otlp:\\n    headers:\\n      x-apm-api-key: pt_secret_value_do_not_leak",
                  "effectiveConfigHash": "hash-v1",
                  "configStatus": "APPLIED"
                }
                """.formatted(tenantA.getId(), appIdA, instanceUid, suffix);
        mockMvc.perform(post("/api/v1/internal/opamp/agents/report")
                        .header(SecurityConfig.INTERNAL_OTLP_SECRET_HEADER, internalSecret)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(reportBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.instanceUid").value(instanceUid));

        // Tenant A admin lists unified fleet and sees the OpAMP agent
        MvcResult listRes = mockMvc.perform(get("/api/v1/fleet/agents").session(sessionAdminA))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode listJson = objectMapper.readTree(listRes.getResponse().getContentAsString());
        assertTrue(listJson.get("overview").get("totalAgents").asInt() >= 1);
        String agentId = null;
        for (JsonNode item : listJson.get("agents")) {
            if (instanceUid.equals(item.get("instanceUid").asText())) {
                agentId = item.get("id").asText();
                break;
            }
        }
        assertNotNull(agentId, "OpAMP agent should appear in unified fleet inventory");

        // Detail endpoint must redact secret in effectiveConfigYaml
        MvcResult detailRes = mockMvc.perform(get("/api/v1/fleet/agents/" + agentId).session(sessionAdminA))
                .andExpect(status().isOk())
                .andReturn();
        String effectiveYaml = objectMapper.readTree(detailRes.getResponse().getContentAsString())
                .get("effectiveConfigYaml").asText();
        assertFalse(effectiveYaml.contains("pt_secret_value_do_not_leak"));
        assertTrue(effectiveYaml.contains("[REDACTED]"));

        // Tenant B admin must NOT see or access Tenant A's agent (404)
        mockMvc.perform(get("/api/v1/fleet/agents/" + agentId).session(sessionAdminB))
                .andExpect(status().isNotFound());
        mockMvc.perform(put("/api/v1/fleet/agents/" + agentId + "/config").session(sessionAdminB).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"configYaml\":\"receivers:\\n  otlp: {}\"}"))
                .andExpect(status().isNotFound());

        // VIEWER in Tenant A must be rejected (403) when trying to update config
        mockMvc.perform(put("/api/v1/fleet/agents/" + agentId + "/config").session(sessionViewerA).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"configYaml\":\"receivers:\\n  otlp: {}\"}"))
                .andExpect(status().isForbidden());

        // Admin in Tenant A updates desired config -> configStatus APPLYING
        MvcResult updateRes = mockMvc.perform(put("/api/v1/fleet/agents/" + agentId + "/config").session(sessionAdminA).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"configYaml\":\"receivers:\\n  otlp:\\n    protocols:\\n      grpc: {}\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.configStatus").value("APPLYING"))
                .andReturn();
        String desiredHash = objectMapper.readTree(updateRes.getResponse().getContentAsString())
                .get("desiredConfigHash").asText();
        assertNotNull(desiredHash);

        // Agent reports invalid config failure -> configStatus FAILED, lastConfigError captured, effectiveConfigHash preserved
        String failReport = """
                {
                  "tenantId": "%s",
                  "instanceUid": "%s",
                  "agentType": "OTEL_SUPERVISOR",
                  "agentName": "collector-%s",
                  "connectionStatus": "CONNECTED",
                  "effectiveConfigHash": "bad-hash-ignored",
                  "configStatus": "FAILED",
                  "lastConfigError": "invalid receiver configuration: unknown type foo"
                }
                """.formatted(tenantA.getId(), instanceUid, suffix);
        mockMvc.perform(post("/api/v1/internal/opamp/agents/report")
                        .header(SecurityConfig.INTERNAL_OTLP_SECRET_HEADER, internalSecret)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(failReport))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/v1/fleet/agents/" + agentId).session(sessionAdminA))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.configStatus").value("FAILED"))
                .andExpect(jsonPath("$.effectiveConfigHash").value("hash-v1"))
                .andExpect(jsonPath("$.lastConfigError").value("invalid receiver configuration: unknown type foo"));
    }
}
