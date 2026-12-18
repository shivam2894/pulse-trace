package com.apm.platform.server;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("pgtest")
class Phase10ASelfObservabilityTest {

    @Autowired
    private MockMvc mockMvc;

    @Test
    void healthIsPublicWhilePrometheusAndSensitiveActuatorEndpointsAreProtected() throws Exception {
        mockMvc.perform(get("/actuator/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"));

        // Unauthenticated Prometheus scrape must be rejected (401)
        mockMvc.perform(get("/actuator/prometheus"))
                .andExpect(status().isUnauthorized());

        // Wrong metrics secret must be rejected (401)
        mockMvc.perform(get("/actuator/prometheus")
                        .header("X-PulseTrace-Metrics-Secret", "wrong-metrics-secret"))
                .andExpect(status().isUnauthorized());

        // Sensitive endpoints like /actuator/env must not be exposed
        mockMvc.perform(get("/actuator/env"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void prometheusMetricsAreScrapeableWithDedicatedMetricsSecret() throws Exception {
        MvcResult res = mockMvc.perform(get("/actuator/prometheus")
                        .header("X-PulseTrace-Metrics-Secret", "test-metrics-scrape-secret-10a"))
                .andExpect(status().isOk())
                .andReturn();
        String body = res.getResponse().getContentAsString();
        assertTrue(body.contains("jvm_memory_used_bytes"), "Expected JVM memory metric");
        assertTrue(body.contains("jvm_threads_live_threads"), "Expected JVM thread metric");
        assertTrue(body.contains("hikaricp_connections"), "Expected HikariCP connection metric");
        assertTrue(body.contains("process_cpu_usage"), "Expected CPU usage metric");
    }

    @Test
    @WithMockUser(username = "test-admin", roles = "ADMIN")
    void authenticatedAdminCanAccessPrometheusMetrics() throws Exception {
        mockMvc.perform(get("/actuator/prometheus"))
                .andExpect(status().isOk());
    }
}
