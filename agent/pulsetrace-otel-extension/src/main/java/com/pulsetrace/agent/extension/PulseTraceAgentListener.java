package com.pulsetrace.agent.extension;

import com.pulsetrace.agent.config.PulseTraceAgentConfig;
import com.pulsetrace.agent.config.PulseTraceProfilingConfig;
import com.pulsetrace.agent.controlplane.PulseTraceControlPlaneManager;
import com.pulsetrace.agent.metrics.TomcatThreadPoolMetrics;
import com.pulsetrace.agent.profiling.PulseTraceProfilingManager;
import io.opentelemetry.javaagent.extension.AgentListener;
import io.opentelemetry.sdk.autoconfigure.AutoConfiguredOpenTelemetrySdk;

import java.util.logging.Logger;

/**
 * Entry point discovered by OpenTelemetry Java Agent's AgentClassLoader via SPI.
 * Starts PulseTrace background control-plane tasks (heartbeat & dynamic configuration polling)
 * and registers Tomcat JMX thread-pool gauges.
 */
public final class PulseTraceAgentListener implements AgentListener {

    private static final Logger LOGGER = Logger.getLogger(PulseTraceAgentListener.class.getName());

    @Override
    public void afterAgent(AutoConfiguredOpenTelemetrySdk autoConfiguredOpenTelemetrySdk) {
        PulseTraceAgentConfig config = PulseTraceAutoConfigurationCustomizerProvider.staticConfig();
        LOGGER.info("[PulseTrace] Java Agent extension initialized successfully: " + config);

        TomcatThreadPoolMetrics.register(
                autoConfiguredOpenTelemetrySdk.getOpenTelemetrySdk().getMeter("com.pulsetrace.agent.tomcat"));

        PulseTraceControlPlaneManager manager = new PulseTraceControlPlaneManager(
                config,
                PulseTraceAutoConfigurationCustomizerProvider.dynamicConfigRef());
        manager.start();

        PulseTraceProfilingManager.startIfEnabled(
                config,
                PulseTraceProfilingConfig.fromSystemAndEnv(config));
    }
}
