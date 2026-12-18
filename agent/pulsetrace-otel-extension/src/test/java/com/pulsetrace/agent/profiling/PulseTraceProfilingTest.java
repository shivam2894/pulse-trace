package com.pulsetrace.agent.profiling;

import com.pulsetrace.agent.config.PulseTraceAgentConfig;
import com.pulsetrace.agent.config.PulseTraceProfilingConfig;
import io.pyroscope.javaagent.config.Config;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class PulseTraceProfilingTest {

    private static PulseTraceAgentConfig sampleAgentConfig() {
        Map<String, String> props = Map.of(
                "pulsetrace.service.name", "orders-service",
                "pulsetrace.environment", "prod",
                "pulsetrace.control.plane.url", "http://localhost:8080",
                "pulsetrace.api.key", "pt_test_123456");
        return PulseTraceAgentConfig.load(props::get, Map.of());
    }

    @Test
    void profilingIsDisabledByDefaultAndDoesNotStartAgent() {
        PulseTraceAgentConfig agentConfig = sampleAgentConfig();
        PulseTraceProfilingConfig profilingConfig = PulseTraceProfilingConfig.from(k -> null, Map.of(), agentConfig);

        assertFalse(profilingConfig.enabled());
        assertEquals("http://localhost:8080/api/v1/agents/profiling", profilingConfig.endpoint());
        assertEquals("pt_test_123456", profilingConfig.apiKey());
        assertFalse(PulseTraceProfilingManager.startIfEnabled(agentConfig, profilingConfig));
    }

    @Test
    void sysPropsOverrideEnvVarsAndDefaults() {
        PulseTraceAgentConfig agentConfig = sampleAgentConfig();
        Map<String, String> sysProps = Map.of(
                "pulsetrace.profiling.enabled", "true",
                "pulsetrace.profiling.endpoint", "http://127.0.0.1:4040/",
                "pulsetrace.profiling.interval.ms", "20");
        PulseTraceProfilingConfig cfg = PulseTraceProfilingConfig.from(
                sysProps::get,
                Map.of(
                        "PULSETRACE_PROFILING_ENABLED", "false",
                        "PULSETRACE_PROFILING_ENDPOINT", "http://env-should-lose:4040",
                        "PULSETRACE_PROFILING_ALLOC", "256k"
                ),
                agentConfig);

        assertTrue(cfg.enabled());
        assertEquals("http://127.0.0.1:4040", cfg.endpoint());
        assertEquals(20, cfg.intervalMs());
        assertEquals("256k", cfg.alloc());
    }

    @Test
    void invalidEndpointSchemeHandledSafelyWithoutThrowing() {
        PulseTraceAgentConfig agentConfig = sampleAgentConfig();
        PulseTraceProfilingConfig invalidCfg = new PulseTraceProfilingConfig(
                true, "ftp://invalid-endpoint:4040", "pt_test_123456",
                true, "512k", "10ms", 10, 10, false, true);

        assertDoesNotThrow(() -> {
            boolean started = PulseTraceProfilingManager.startIfEnabled(agentConfig, invalidCfg);
            assertFalse(started);
        });
    }

    @Test
    void buildPyroscopeConfigPopulatesServiceEndpointAndApiKeyHeader() {
        PulseTraceAgentConfig agentConfig = sampleAgentConfig();
        PulseTraceProfilingConfig cfg = new PulseTraceProfilingConfig(
                true, "http://localhost:8080/api/v1/agents/profiling", "pt_test_123456",
                true, "512k", "10ms", 10, 10, false, true);

        Config pyroConfig = PulseTraceProfilingManager.buildPyroscopeConfig(agentConfig, cfg);
        assertNotNull(pyroConfig);
        assertEquals("orders-service", pyroConfig.applicationName);
        assertEquals("http://localhost:8080/api/v1/agents/profiling", pyroConfig.serverAddress);
        assertEquals("pt_test_123456", pyroConfig.httpHeaders.get("X-APM-API-Key"));
    }
}
