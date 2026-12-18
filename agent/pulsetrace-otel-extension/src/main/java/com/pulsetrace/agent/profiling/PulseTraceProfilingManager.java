package com.pulsetrace.agent.profiling;

import com.pulsetrace.agent.config.PulseTraceAgentConfig;
import com.pulsetrace.agent.config.PulseTraceProfilingConfig;
import io.pyroscope.http.Format;
import io.pyroscope.javaagent.EventType;
import io.pyroscope.javaagent.PyroscopeAgent;
import io.pyroscope.javaagent.config.Config;

import java.net.URI;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Manages optional Pyroscope continuous profiling lifecycle for PulseTrace Java Agent.
 * Designed to be non-blocking and fail-safe so profiling outages or misconfiguration
 * never impact host application startup or request execution.
 */
public final class PulseTraceProfilingManager {

    private static final Logger LOGGER = Logger.getLogger(PulseTraceProfilingManager.class.getName());

    private PulseTraceProfilingManager() {}

    public static boolean startIfEnabled(
            PulseTraceAgentConfig agentConfig,
            PulseTraceProfilingConfig profilingConfig) {
        if (!profilingConfig.enabled()) {
            return false;
        }
        try {
            URI uri = URI.create(profilingConfig.endpoint());
            if (uri.getScheme() == null || (!"http".equalsIgnoreCase(uri.getScheme()) && !"https".equalsIgnoreCase(uri.getScheme()))) {
                LOGGER.warning("[PulseTrace] Continuous profiling disabled due to invalid endpoint scheme: " + profilingConfig.endpoint());
                return false;
            }
            Config pyroConfig = buildPyroscopeConfig(agentConfig, profilingConfig);
            Thread starter = new Thread(() -> {
                try {
                    PyroscopeAgent.start(pyroConfig);
                    LOGGER.info("[PulseTrace] Continuous profiling started for service="
                            + agentConfig.serviceName() + " endpoint=" + profilingConfig.endpoint());
                } catch (Throwable t) {
                    LOGGER.log(Level.WARNING, "[PulseTrace] Failed to start continuous profiling (non-fatal): " + t.getMessage(), t);
                }
            }, "pulsetrace-profiling-init");
            starter.setDaemon(true);
            starter.start();
            return true;
        } catch (Throwable t) {
            LOGGER.log(Level.WARNING, "[PulseTrace] Continuous profiling initialization skipped (non-fatal): " + t.getMessage(), t);
            return false;
        }
    }

    public static Config buildPyroscopeConfig(
            PulseTraceAgentConfig agentConfig,
            PulseTraceProfilingConfig profilingConfig) {
        Config.Builder builder = new Config.Builder()
                .setAgentEnabled(true)
                .setApplicationName(agentConfig.serviceName())
                .setServerAddress(profilingConfig.endpoint())
                .setFormat(Format.JFR)
                .setProfilingInterval(Duration.ofMillis(profilingConfig.intervalMs()))
                .setUploadInterval(Duration.ofSeconds(profilingConfig.uploadIntervalSec()))
                .setIngestMaxRetries(1)
                .setPushQueueCapacity(8);

        if (profilingConfig.cpuEnabled()) {
            builder.setProfilingEvent(EventType.ITIMER);
        }
        if (profilingConfig.alloc() != null && !profilingConfig.alloc().isBlank()
                && !"none".equalsIgnoreCase(profilingConfig.alloc())
                && !"off".equalsIgnoreCase(profilingConfig.alloc())) {
            builder.setProfilingAlloc(profilingConfig.alloc());
        }
        if (profilingConfig.lock() != null && !profilingConfig.lock().isBlank()
                && !"none".equalsIgnoreCase(profilingConfig.lock())
                && !"off".equalsIgnoreCase(profilingConfig.lock())) {
            builder.setProfilingLock(profilingConfig.lock());
        }
        if (profilingConfig.apiKey() != null && !profilingConfig.apiKey().isBlank()) {
            builder.addHTTPHeader("X-APM-API-Key", profilingConfig.apiKey());
        }

        Map<String, String> labels = new LinkedHashMap<>();
        labels.put("environment", agentConfig.environment());
        labels.put("instance_id", agentConfig.instanceId());
        builder.setLabels(labels);

        return builder.build();
    }
}
