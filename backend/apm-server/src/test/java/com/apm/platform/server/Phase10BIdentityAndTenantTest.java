package com.apm.platform.server;

import com.apm.platform.controlplane.domain.RoleEntity;
import com.apm.platform.controlplane.domain.TenantEntity;
import com.apm.platform.controlplane.domain.UserEntity;
import com.apm.platform.controlplane.repository.RoleRepository;
import com.apm.platform.controlplane.repository.TenantRepository;
import com.apm.platform.controlplane.repository.UserRepository;
import com.apm.platform.controlplane.security.OidcProperties;
import com.apm.platform.controlplane.security.PulseTraceOidcUserService;
import com.apm.platform.controlplane.security.TenantContext;
import com.apm.platform.controlplane.service.AuditService;
import com.apm.platform.storage.clickhouse.ClickHouseJvmQueryService;
import com.apm.platform.storage.clickhouse.ClickHouseLogQueryService;
import com.apm.platform.storage.clickhouse.ClickHouseProperties;
import com.apm.platform.storage.clickhouse.ClickHouseTelemetryQueryService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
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
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("pgtest")
class Phase10BIdentityAndTenantTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private UserRepository userRepository;
    @Autowired private RoleRepository roleRepository;
    @Autowired private TenantRepository tenantRepository;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private PulseTraceOidcUserService oidcUserService;
    @Autowired private OidcProperties oidcProperties;
    @Autowired private ClickHouseProperties clickHouseProperties;
    @Autowired private ClickHouseTelemetryQueryService telemetryQueryService;
    @Autowired private ClickHouseLogQueryService logQueryService;
    @Autowired private ClickHouseJvmQueryService jvmQueryService;
    @Autowired private org.springframework.jdbc.core.JdbcTemplate jdbcTemplate;

    private MockHttpSession loginAs(String username, String password) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"" + username + "\",\"password\":\"" + password + "\"}"))
                .andExpect(status().isOk())
                .andReturn();
        return (MockHttpSession) res.getRequest().getSession(false);
    }

    @Test
    void rbacEnforcesRoleMatrixLastAdminProtectionAndSessionInvalidation() throws Exception {
        MockHttpSession adminSession = loginAs("test-admin", "test-admin-password-123");
        String suffix = UUID.randomUUID().toString().substring(0, 8);

        // /api/v1/auth/providers is public and advertises localLoginEnabled
        mockMvc.perform(get("/api/v1/auth/providers"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.localLoginEnabled").value(true));

        // Create a VIEWER user
        String viewerName = "viewer-" + suffix;
        MvcResult viewerRes = mockMvc.perform(post("/api/v1/users").with(csrf()).session(adminSession)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "username": "%s",
                                  "displayName": "Viewer User",
                                  "password": "viewer-password-123",
                                  "roles": ["VIEWER"]
                                }
                                """.formatted(viewerName)))
                .andExpect(status().isCreated())
                .andReturn();
        String viewerId = objectMapper.readTree(viewerRes.getResponse().getContentAsString()).get("id").asString();

        // Create an OPERATOR user
        String opName = "operator-" + suffix;
        mockMvc.perform(post("/api/v1/users").with(csrf()).session(adminSession)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "username": "%s",
                                  "displayName": "Operator User",
                                  "password": "operator-password-123",
                                  "roles": ["OPERATOR"]
                                }
                                """.formatted(opName)))
                .andExpect(status().isCreated());

        // VIEWER can read /api/v1/applications, but gets 403 on /api/v1/users, /api/v1/audit, and DBM POST
        MockHttpSession viewerSession = loginAs(viewerName, "viewer-password-123");
        mockMvc.perform(get("/api/v1/applications").session(viewerSession))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/users").session(viewerSession))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/audit").session(viewerSession))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/v1/dbm/targets").with(csrf()).session(viewerSession)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"engine\":\"POSTGRESQL\",\"displayName\":\"viewer-blocked-" + suffix + "\",\"host\":\"127.0.0.1\",\"port\":5432,\"databaseName\":\"d\",\"username\":\"u\",\"password\":\"p\",\"scrapeIntervalSec\":30,\"enabled\":true}"))
                .andExpect(status().isForbidden());

        // OPERATOR can read /api/v1/audit, but gets 403 on /api/v1/users
        MockHttpSession opSession = loginAs(opName, "operator-password-123");
        mockMvc.perform(get("/api/v1/audit").session(opSession))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/users").session(opSession))
                .andExpect(status().isForbidden());

        // Disabling VIEWER invalidates their active session immediately (401 SESSION_INVALIDATED)
        mockMvc.perform(post("/api/v1/users/" + viewerId + "/disable").with(csrf()).session(adminSession))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DISABLED"));
        mockMvc.perform(get("/api/v1/applications").session(viewerSession))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("SESSION_INVALIDATED"));

        // Re-enable works
        mockMvc.perform(post("/api/v1/users/" + viewerId + "/enable").with(csrf()).session(adminSession))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACTIVE"));

        // Last active ORG_ADMIN protection (if only 1 active ORG_ADMIN in tenant)
        long adminCount = userRepository.countActiveOrgAdmins(AuditService.DEFAULT_TENANT_ID);
        if (adminCount == 1) {
            UserEntity soleAdmin = userRepository.findByTenantIdAndUsername(AuditService.DEFAULT_TENANT_ID, "test-admin").orElseThrow();
            mockMvc.perform(post("/api/v1/users/" + soleAdmin.getId() + "/disable").with(csrf()).session(adminSession))
                    .andExpect(status().isBadRequest());
            mockMvc.perform(put("/api/v1/users/" + soleAdmin.getId() + "/roles").with(csrf()).session(adminSession)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"roles\":[\"VIEWER\"]}"))
                    .andExpect(status().isBadRequest());
        }

        // TenantContext is always cleared after HTTP requests
        assertNull(TenantContext.getTenantIdOrNull());
        assertThrows(IllegalStateException.class, TenantContext::requireTenantId);
    }

    @Test
    void oidcIdentityMappingEnforcesIssSubAndBlocksPrivilegeEscalation() {
        String issuer = "https://idp.pulsetrace.test/realms/main";
        String sub = "sub-" + UUID.randomUUID();
        OidcIdToken token = new OidcIdToken(
                "mock-id-token-value",
                Instant.now(),
                Instant.now().plusSeconds(300),
                Map.of(
                        "iss", issuer,
                        "sub", sub,
                        "email", "test-admin@pulsetrace.local",
                        "preferred_username", "oidc-user-" + sub.substring(0, 10),
                        "name", "OIDC Test User"
                )
        );
        OidcUser oidcUser = new DefaultOidcUser(List.of(new SimpleGrantedAuthority("ROLE_USER")), token);

        // 1. JIT disabled -> rejects unknown iss+sub (even if email matches an existing local user)
        oidcProperties.setJitProvisioning(false);
        assertThrows(OAuth2AuthenticationException.class, () -> oidcUserService.mapOidcUser(oidcUser));

        // 2. JIT enabled with defaultRole=ORG_ADMIN -> still provisions VIEWER only (never ORG_ADMIN)
        oidcProperties.setJitProvisioning(true);
        oidcProperties.setDefaultRole("ORG_ADMIN");
        OidcUser mapped = oidcUserService.mapOidcUser(oidcUser);
        assertTrue(mapped.getAuthorities().stream().anyMatch(a -> "ROLE_VIEWER".equals(a.getAuthority())));
        assertFalse(mapped.getAuthorities().stream().anyMatch(a -> "ROLE_ORG_ADMIN".equals(a.getAuthority())));
        oidcProperties.setJitProvisioning(false);
        oidcProperties.setDefaultRole("VIEWER");
    }

    @Test
    void multiTenantIsolationEnforcedAcrossControlPlaneAndClickHouse() throws Exception {
        UUID tenantA = AuditService.DEFAULT_TENANT_ID;
        UUID tenantB = UUID.fromString("00000000-0000-0000-0000-000000000002");

        if (tenantRepository.findById(tenantB).isEmpty()) {
            jdbcTemplate.update(
                    "INSERT INTO tenants (id, slug, name) VALUES (?::uuid, ?, ?) ON CONFLICT (id) DO NOTHING",
                    tenantB.toString(), "tenant-b", "Tenant B Org"
            );
        }

        String tbUser = "tb-admin-" + UUID.randomUUID().toString().substring(0, 6);
        RoleEntity orgAdmin = roleRepository.findByName("ORG_ADMIN").orElseThrow();
        UserEntity u = new UserEntity();
        u.setTenantId(tenantB);
        u.setUsername(tbUser);
        u.setDisplayName("Tenant B Admin");
        u.setPasswordHash(passwordEncoder.encode("tenant-b-password-123"));
        u.setAuthProvider("LOCAL");
        u.setStatus("ACTIVE");
        u.setRoles(Set.of(orgAdmin));
        userRepository.save(u);

        MockHttpSession tenantASession = loginAs("test-admin", "test-admin-password-123");
        MockHttpSession tenantBSession = loginAs(tbUser, "tenant-b-password-123");

        String bSvc = "tb-svc-" + UUID.randomUUID().toString().substring(0, 8);
        MvcResult bAppRes = mockMvc.perform(post("/api/v1/applications").with(csrf()).session(tenantBSession)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Tenant B App\",\"serviceName\":\"" + bSvc + "\",\"language\":\"java\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        String bAppId = objectMapper.readTree(bAppRes.getResponse().getContentAsString()).get("id").asString();

        // Tenant A cannot see or fetch or mutate Tenant B's application
        MvcResult aApps = mockMvc.perform(get("/api/v1/applications").session(tenantASession))
                .andExpect(status().isOk())
                .andReturn();
        assertFalse(aApps.getResponse().getContentAsString().contains(bAppId));
        mockMvc.perform(get("/api/v1/applications/" + bAppId).session(tenantASession))
                .andExpect(status().isNotFound());
        mockMvc.perform(delete("/api/v1/applications/" + bAppId).with(csrf()).session(tenantASession))
                .andExpect(status().isNotFound());

        // Tenant A cannot see Tenant B's audit events
        MvcResult aAudit = mockMvc.perform(get("/api/v1/audit").param("actor", tbUser).session(tenantASession))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode aAuditItems = objectMapper.readTree(aAudit.getResponse().getContentAsString()).get("items");
        assertEquals(0, aAuditItems.size());

        // ClickHouse isolation: Tenant B log & JVM metrics are invisible to Tenant A (and empty tenantId is NOT leaked)
        String bTraceId = UUID.randomUUID().toString().replace("-", "");
        insertClickHouseLog(tenantB, bTraceId, bSvc, "tenant-b-secret-log");
        insertClickHouseLog(null, UUID.randomUUID().toString().replace("-", ""), "untagged-svc", "untagged-log-line");

        var aLogs = logQueryService.searchLogs(tenantA, null, null, null, "tenant-b-secret-log", null, null, null, null, null, null, null, 20, 0);
        assertTrue(aLogs.logs().isEmpty());
        var bLogs = logQueryService.searchLogs(tenantB, null, null, null, "tenant-b-secret-log", null, null, null, null, null, null, null, 20, 0);
        assertFalse(bLogs.logs().isEmpty());

        var untaggedForA = jvmQueryService.listJvmServices(tenantA, Instant.now().minusSeconds(300), Instant.now().plusSeconds(60));
        assertFalse(untaggedForA.stream().anyMatch(s -> "untagged-svc".equals(s.serviceName())));
    }

    private void insertClickHouseLog(UUID tenantId, String traceId, String serviceName, String body) throws Exception {
        String tenantAttr = tenantId != null ? "'pulsetrace.tenant.id':'" + tenantId + "'" : "";
        String sql = "INSERT INTO " + clickHouseProperties.databaseName() + ".otel_logs "
                + "(Timestamp, TraceId, SpanId, TraceFlags, SeverityText, SeverityNumber, ServiceName, Body, ResourceAttributes, LogAttributes) VALUES "
                + "(now64(9), '" + traceId + "', '0102030405060708', 1, 'INFO', 9, '" + serviceName + "', '" + body + "', {" + tenantAttr + "}, {})";
        String url = clickHouseProperties.httpBaseUrl() + "/";
        String auth = Base64.getEncoder().encodeToString(
                (clickHouseProperties.getUsername() + ":" + clickHouseProperties.getPassword()).getBytes(StandardCharsets.UTF_8));
        HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                .header("Authorization", "Basic " + auth)
                .POST(HttpRequest.BodyPublishers.ofString(sql))
                .build();
        HttpResponse<String> resp = HttpClient.newHttpClient().send(req, HttpResponse.BodyHandlers.ofString());
        assertEquals(200, resp.statusCode(), "ClickHouse log insert failed: " + resp.body());
    }
}
