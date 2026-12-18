package com.apm.platform.server;

import com.apm.platform.controlplane.security.ApiKeyPrincipal;
import com.apm.platform.controlplane.security.Bucket4jRateLimitFilter;
import com.apm.platform.controlplane.security.UnauthenticatedIpRateLimitFilter;
import com.apm.platform.controlplane.service.AuditService;
import com.apm.platform.storage.clickhouse.ClickHouseInfraQueryService;
import com.apm.platform.storage.clickhouse.ClickHouseInfraQueryService.CounterBucket;
import com.github.benmanes.caffeine.cache.Ticker;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = "apm.cors.allowed-origins=http://localhost:5173")
@AutoConfigureMockMvc
@ActiveProfiles("pgtest")
class Phase8RHardeningRegressionTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void f01_unauthenticatedRandomApiKeyFloodNeverAllocatesPostAuthBucketsAndEnforcesIpLimit() throws Exception {
        UnauthenticatedIpRateLimitFilter ipFilter = new UnauthenticatedIpRateLimitFilter(
                5, 100, Duration.ofMinutes(10), Set.of("127.0.0.1"), objectMapper);
        Bucket4jRateLimitFilter postAuthFilter = new Bucket4jRateLimitFilter(60, objectMapper);

        for (int i = 0; i < 6; i++) {
            MockHttpServletRequest req = new MockHttpServletRequest("POST", "/api/v1/rum/ingest");
            req.setRemoteAddr("203.0.113.10");
            req.addHeader("X-APM-API-Key", "pt_rand_" + UUID.randomUUID());
            MockHttpServletResponse res = new MockHttpServletResponse();
            ipFilter.doFilter(req, res, new MockFilterChain());
            if (i < 5) {
                assertEquals(200, res.getStatus());
                postAuthFilter.doFilter(req, res, new MockFilterChain());
            } else {
                assertEquals(429, res.getStatus());
                assertTrue(res.getContentAsString().contains("IP_RATE_LIMIT_EXCEEDED"));
            }
        }
        assertEquals(0, postAuthFilter.estimatedSize(),
                "Unauthenticated requests must never allocate post-auth buckets");
    }

    @Test
    void f01_caffeineBoundedSizeTtlEvictionUntrustedXffAndKeyIdIsolation() throws Exception {
        AtomicLong nanos = new AtomicLong(0);
        Ticker fakeTicker = nanos::get;

        UnauthenticatedIpRateLimitFilter ipFilter = new UnauthenticatedIpRateLimitFilter(
                10, 100, Duration.ofMinutes(5), Set.of("10.0.0.1"), objectMapper, fakeTicker);

        // 200 distinct IPs must stay bounded at <= 100
        for (int i = 0; i < 200; i++) {
            MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/v1/agents/config");
            req.setRemoteAddr("198.51.100." + (i % 250));
            if (i >= 100) {
                req.setRemoteAddr("192.0.2." + (i - 100));
            }
            ipFilter.doFilter(req, new MockHttpServletResponse(), new MockFilterChain());
        }
        assertTrue(ipFilter.estimatedSize() <= 100, "IP cache size must remain bounded");

        // Untrusted remoteAddr cannot spoof X-Forwarded-For
        ipFilter.clearBucketsForTest();
        MockHttpServletRequest untrusted = new MockHttpServletRequest("GET", "/api/v1/agents/config");
        untrusted.setRemoteAddr("198.51.100.77");
        untrusted.addHeader("X-Forwarded-For", "1.2.3.4");
        ipFilter.doFilter(untrusted, new MockHttpServletResponse(), new MockFilterChain());
        assertEquals(1, ipFilter.estimatedSize());

        // Trusted proxy uses X-Forwarded-For
        MockHttpServletRequest trusted = new MockHttpServletRequest("GET", "/api/v1/agents/config");
        trusted.setRemoteAddr("10.0.0.1");
        trusted.addHeader("X-Forwarded-For", "198.51.100.88");
        ipFilter.doFilter(trusted, new MockHttpServletResponse(), new MockFilterChain());
        assertEquals(2, ipFilter.estimatedSize());

        // TTL eviction
        nanos.addAndGet(Duration.ofMinutes(6).toNanos());
        assertEquals(0, ipFilter.estimatedSize(), "Idle IP buckets must evict after TTL");

        // Post-auth Bucket4jRateLimitFilter isolates by apiKeyId() even with identical keyPrefix
        Bucket4jRateLimitFilter postAuth = new Bucket4jRateLimitFilter(
                2, 100, Duration.ofMinutes(5), objectMapper, fakeTicker);
        UUID key1 = UUID.randomUUID();
        UUID key2 = UUID.randomUUID();
        UUID appId = UUID.randomUUID();
        try {
            SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                    new ApiKeyPrincipal(key1, AuditService.DEFAULT_TENANT_ID, appId, null, "pt_shared"),
                    null, List.of()));
            for (int i = 0; i < 3; i++) {
                MockHttpServletResponse r = new MockHttpServletResponse();
                postAuth.doFilter(new MockHttpServletRequest("POST", "/api/v1/rum/ingest"), r, new MockFilterChain());
                assertEquals(i < 2 ? 200 : 429, r.getStatus());
            }

            // key2 with same prefix must still have its own full quota
            SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                    new ApiKeyPrincipal(key2, AuditService.DEFAULT_TENANT_ID, appId, null, "pt_shared"),
                    null, List.of()));
            MockHttpServletResponse r2 = new MockHttpServletResponse();
            postAuth.doFilter(new MockHttpServletRequest("POST", "/api/v1/rum/ingest"), r2, new MockFilterChain());
            assertEquals(200, r2.getStatus());
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    @Test
    void f04_and_f06_rumBindsAuthoritativeAppNameRejectsArchivedAppValidatesBoundsAndScrubsPii() throws Exception {
        String authSlug = "phase8r-auth-app-" + UUID.randomUUID().toString().substring(0, 6);
        String spoofedSlug = "spoofed-victim-" + UUID.randomUUID().toString().substring(0, 6);

        MvcResult appRes = mockMvc.perform(post("/api/v1/applications")
                        .with(user("admin").roles("ADMIN"))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Phase8R Auth App\",\"serviceName\":\"" + authSlug + "\",\"language\":\"browser\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        String appId = objectMapper.readTree(appRes.getResponse().getContentAsString()).path("id").asText();

        MvcResult keyRes = mockMvc.perform(post("/api/v1/applications/{id}/api-keys", appId)
                        .with(user("admin").roles("ADMIN"))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"label\":\"Phase8R RUM Key\",\"environmentName\":\"prod\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        String rawKey = objectMapper.readTree(keyRes.getResponse().getContentAsString()).path("rawKey").asText();

        String jwt = "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.eyJzdWIiOiJ1c2VyMTIzIn0.signaturepart123";
        String batchJson = objectMapper.writeValueAsString(Map.of(
                "appName", spoofedSlug,
                "environment", "prod",
                "events", List.of(
                        Map.of(
                                "eventType", "page_load",
                                "route", "/checkout?token=abc",
                                "urlPath", "/checkout",
                                "ttfbMs", 150.0
                        ),
                        Map.of(
                                "eventType", "js_error",
                                "route", "/checkout",
                                "errorMessage", "User alice@example.com failed with " + jwt + " and bearer secrettok99"
                        )
                )
        ));

        mockMvc.perform(post("/api/v1/rum/ingest")
                        .header("X-APM-API-Key", rawKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(batchJson))
                .andExpect(status().isAccepted());

        // Spoofed appName must NOT receive events
        MvcResult spoofedOverview = mockMvc.perform(get("/api/v1/rum/overview")
                        .with(user("admin").roles("ADMIN"))
                        .param("appName", spoofedSlug))
                .andExpect(status().isOk())
                .andReturn();
        assertEquals(0, objectMapper.readTree(spoofedOverview.getResponse().getContentAsString()).path("pageViews").asLong());

        // Authoritative appName must receive the event
        MvcResult authOverview = mockMvc.perform(get("/api/v1/rum/overview")
                        .with(user("admin").roles("ADMIN"))
                        .param("appName", authSlug))
                .andExpect(status().isOk())
                .andReturn();
        assertEquals(1, objectMapper.readTree(authOverview.getResponse().getContentAsString()).path("pageViews").asLong());

        // PII scrubbing check
        MvcResult errorsRes = mockMvc.perform(get("/api/v1/rum/errors")
                        .with(user("admin").roles("ADMIN"))
                        .param("appName", authSlug))
                .andExpect(status().isOk())
                .andReturn();
        String errorsBody = errorsRes.getResponse().getContentAsString();
        assertFalse(errorsBody.contains("alice@example.com"));
        assertFalse(errorsBody.contains("signaturepart123"));
        assertFalse(errorsBody.contains("secrettok99"));

        // F-06: >50 events rejected
        List<Map<String, Object>> tooMany = new ArrayList<>();
        for (int i = 0; i < 51; i++) {
            tooMany.add(Map.of("eventType", "page_load", "route", "/p"));
        }
        mockMvc.perform(post("/api/v1/rum/ingest")
                        .header("X-APM-API-Key", rawKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("appName", authSlug, "events", tooMany))))
                .andExpect(status().isBadRequest());

        // F-06: out-of-bounds LCP vital rejected
        mockMvc.perform(post("/api/v1/rum/ingest")
                        .header("X-APM-API-Key", rawKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "appName", authSlug,
                                "events", List.of(Map.of("eventType", "web_vital", "vitalName", "LCP", "vitalValue", 999999.0))
                        ))))
                .andExpect(status().isBadRequest());

        // F-06: CORS allowlist vs untrusted origin
        mockMvc.perform(options("/api/v1/rum/ingest")
                        .header("Origin", "http://localhost:5173")
                        .header("Access-Control-Request-Method", "POST"))
                .andExpect(status().isOk())
                .andExpect(header().string("Access-Control-Allow-Origin", "http://localhost:5173"));

        mockMvc.perform(options("/api/v1/rum/ingest")
                        .header("Origin", "https://evil.example.com")
                        .header("Access-Control-Request-Method", "POST"))
                .andExpect(header().doesNotExist("Access-Control-Allow-Origin"));

        // F-04: Archive application -> subsequent RUM ingest must be rejected (403)
        mockMvc.perform(delete("/api/v1/applications/{id}", appId)
                        .with(user("admin").roles("ADMIN"))
                        .with(csrf()))
                .andExpect(status().isNoContent());

        mockMvc.perform(post("/api/v1/rum/ingest")
                        .header("X-APM-API-Key", rawKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(batchJson))
                .andExpect(status().isForbidden());
    }

    @Test
    void f07_cumulativeCounterDeltasHandleIncreasesAndResetsWithoutNegatives() {
        Instant t0 = Instant.parse("2026-12-16T10:00:00Z");
        List<CounterBucket> increasing = List.of(
                new CounterBucket(t0, 100.0, 150.0),
                new CounterBucket(t0.plusSeconds(60), 150.0, 220.0),
                new CounterBucket(t0.plusSeconds(120), 220.0, 300.0)
        );
        assertEquals(List.of(50.0, 70.0, 80.0), ClickHouseInfraQueryService.computeNonNegativeCounterDeltas(increasing));
        assertEquals(200.0, ClickHouseInfraQueryService.computeNonNegativeCounterDeltaTotal(increasing), 0.001);

        List<CounterBucket> withReset = List.of(
                new CounterBucket(t0, 100.0, 150.0),
                new CounterBucket(t0.plusSeconds(60), 0.0, 40.0),
                new CounterBucket(t0.plusSeconds(120), 40.0, 90.0)
        );
        assertEquals(List.of(50.0, 40.0, 50.0), ClickHouseInfraQueryService.computeNonNegativeCounterDeltas(withReset));
        assertEquals(140.0, ClickHouseInfraQueryService.computeNonNegativeCounterDeltaTotal(withReset), 0.001);
    }
}
