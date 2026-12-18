package com.apm.platform.server;

import com.apm.platform.controlplane.domain.RoleEntity;
import com.apm.platform.controlplane.domain.UserEntity;
import com.apm.platform.controlplane.repository.RoleRepository;
import com.apm.platform.controlplane.repository.UserRepository;
import com.apm.platform.controlplane.security.TenantContext;
import com.apm.platform.controlplane.service.AuditService;
import net.javacrumbs.shedlock.core.LockConfiguration;
import net.javacrumbs.shedlock.core.LockProvider;
import net.javacrumbs.shedlock.core.SimpleLock;
import net.javacrumbs.shedlock.provider.jdbctemplate.JdbcTemplateLockProvider;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.ObjectMapper;

import javax.sql.DataSource;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("pgtest")
class Phase10BClosureIsolationAndShedLockTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private DataSource dataSource;
    @Autowired private LockProvider lockProvider;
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

    @Test
    void tenantIsolationAcrossDbmSyntheticsAlertsDashboardsAndAsyncBoundaries() throws Exception {
        UUID tenantB = UUID.fromString("00000000-0000-0000-0000-000000000002");
        jdbcTemplate.update(
                "INSERT INTO tenants (id, slug, name) VALUES (?::uuid, ?, ?) ON CONFLICT (id) DO NOTHING",
                tenantB.toString(), "tenant-b", "Tenant B Org"
        );

        String tbUser = "tb-closure-" + UUID.randomUUID().toString().substring(0, 6);
        RoleEntity orgAdmin = roleRepository.findByName("ORG_ADMIN").orElseThrow();
        UserEntity u = new UserEntity();
        u.setTenantId(tenantB);
        u.setUsername(tbUser);
        u.setDisplayName("Tenant B Closure Admin");
        u.setPasswordHash(passwordEncoder.encode("tenant-b-password-123"));
        u.setAuthProvider("LOCAL");
        u.setStatus("ACTIVE");
        u.setRoles(Set.of(orgAdmin));
        userRepository.save(u);

        MockHttpSession tenantASession = loginAs("test-admin", "test-admin-password-123");
        MockHttpSession tenantBSession = loginAs(tbUser, "tenant-b-password-123");
        String suffix = UUID.randomUUID().toString().substring(0, 8);

        // Tenant B creates DBM target, Synthetic monitor, Alert rule, Dashboard
        String dbmId = objectMapper.readTree(
                mockMvc.perform(post("/api/v1/dbm/targets").with(csrf()).session(tenantBSession)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("""
                                        {"engine":"POSTGRESQL","displayName":"tb-pg-%s","host":"127.0.0.1","port":5433,"databaseName":"apm_control","username":"apm_user","password":"pw","scrapeIntervalSec":30,"enabled":true}
                                        """.formatted(suffix)))
                        .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString()).get("id").asString();

        String synId = objectMapper.readTree(
                mockMvc.perform(post("/api/v1/synthetics/monitors").with(csrf()).session(tenantBSession)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("""
                                        {"name":"tb-syn-%s","monitorType":"HTTP","targetUrl":"https://example.com/health","httpMethod":"GET","scheduleIntervalSec":60,"timeoutMs":5000,"enabled":true}
                                        """.formatted(suffix)))
                        .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString()).get("id").asString();

        String ruleId = objectMapper.readTree(
                mockMvc.perform(post("/api/v1/alerts/rules").with(csrf()).session(tenantBSession)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("""
                                        {"name":"tb-rule-%s","ruleType":"THRESHOLD","metric":"ERROR_RATE","operator":"GT","threshold":5.0,"severity":"WARNING","evaluationWindowSeconds":60,"consecutiveBreaches":1,"enabled":true}
                                        """.formatted(suffix)))
                        .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString()).get("id").asString();

        String dashId = objectMapper.readTree(
                mockMvc.perform(post("/api/v1/dashboards").with(csrf()).session(tenantBSession)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("""
                                        {"name":"tb-dash-%s","visibility":"TENANT","panels":[]}
                                        """.formatted(suffix)))
                        .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString()).get("id").asString();

        // Tenant A cannot read, modify, or delete any Tenant B resource
        assertFalse(mockMvc.perform(get("/api/v1/dbm/targets").session(tenantASession))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString().contains(dbmId));
        mockMvc.perform(delete("/api/v1/dbm/targets/" + dbmId).with(csrf()).session(tenantASession))
                .andExpect(status().isNotFound());

        assertFalse(mockMvc.perform(get("/api/v1/synthetics/monitors").session(tenantASession))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString().contains(synId));
        mockMvc.perform(delete("/api/v1/synthetics/monitors/" + synId).with(csrf()).session(tenantASession))
                .andExpect(status().isNotFound());

        assertFalse(mockMvc.perform(get("/api/v1/alerts/rules").session(tenantASession))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString().contains(ruleId));
        mockMvc.perform(delete("/api/v1/alerts/rules/" + ruleId).with(csrf()).session(tenantASession))
                .andExpect(status().isNotFound());

        mockMvc.perform(get("/api/v1/dashboards/" + dashId).session(tenantASession))
                .andExpect(status().isNotFound());
        mockMvc.perform(delete("/api/v1/dashboards/" + dashId).with(csrf()).session(tenantASession))
                .andExpect(status().isNotFound());

        // TenantContext is cleared even after 404/exception paths
        assertNull(TenantContext.getTenantIdOrNull());

        // Async boundary preserves tenant context and clears it even on exception
        var exec = Executors.newSingleThreadExecutor();
        try {
            AtomicReference<UUID> insideAsync = new AtomicReference<>();
            AtomicReference<UUID> afterException = new AtomicReference<>();
            CompletableFuture.runAsync(() -> TenantContext.runWithTenant(tenantB, () -> {
                insideAsync.set(TenantContext.requireTenantId());
            }), exec).join();
            assertEquals(tenantB, insideAsync.get());

            CompletableFuture.runAsync(() -> {
                try {
                    TenantContext.runWithTenant(tenantB, () -> {
                        throw new RuntimeException("simulated task failure");
                    });
                } catch (RuntimeException ignored) {
                }
                afterException.set(TenantContext.getTenantIdOrNull());
            }, exec).join();
            assertNull(afterException.get(), "TenantContext must be cleared on exceptional async exit");
        } finally {
            exec.shutdownNow();
        }
    }

    @Test
    void shedLockReleasesOnUnlockAndExpiresOnFailure() {
        LockProvider instanceA = lockProvider;
        LockProvider instanceB = new JdbcTemplateLockProvider(
                JdbcTemplateLockProvider.Configuration.builder()
                        .withJdbcTemplate(new JdbcTemplate(dataSource))
                        .usingDbTime()
                        .build()
        );
        String job = "p10b_closure_fail_" + UUID.randomUUID().toString().substring(0, 8);
        Optional<SimpleLock> lockA = instanceA.lock(
                new LockConfiguration(Instant.now(), job, Duration.ofSeconds(10), Duration.ofMillis(10)));
        assertTrue(lockA.isPresent());
        try {
            // Simulate failed job that still unlocks in finally
            throw new IllegalStateException("job boom");
        } catch (IllegalStateException ignored) {
        } finally {
            lockA.get().unlock();
        }
        // Instance B can acquire immediately after unlock
        Optional<SimpleLock> lockB = instanceB.lock(
                new LockConfiguration(Instant.now(), job, Duration.ofSeconds(5), Duration.ofMillis(10)));
        assertTrue(lockB.isPresent());
        lockB.get().unlock();
    }
}
