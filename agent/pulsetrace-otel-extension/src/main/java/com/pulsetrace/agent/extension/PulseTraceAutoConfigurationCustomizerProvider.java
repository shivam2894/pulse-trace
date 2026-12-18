package com.pulsetrace.agent.extension;

import com.pulsetrace.agent.config.DynamicAgentConfig;
import com.pulsetrace.agent.config.PulseTraceAgentConfig;
import com.pulsetrace.agent.config.PulseTraceProfilingConfig;
import com.pulsetrace.agent.tracing.PulseTraceDynamicSampler;
import com.pulsetrace.agent.tracing.PulseTraceSpanExporter;
import io.opentelemetry.sdk.autoconfigure.spi.AutoConfigurationCustomizer;
import io.opentelemetry.sdk.autoconfigure.spi.AutoConfigurationCustomizerProvider;
import io.otel.pyroscope.PyroscopeOtelConfiguration;
import io.otel.pyroscope.PyroscopeOtelSpanProcessor;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Configures OpenTelemetry SDK defaults and hooks PulseTrace extensions into the auto-configuration lifecycle.
 */
public final class PulseTraceAutoConfigurationCustomizerProvider implements AutoConfigurationCustomizerProvider {

    private static final PulseTraceAgentConfig STATIC_CONFIG = PulseTraceAgentConfig.load();
    private static final AtomicReference<DynamicAgentConfig> DYNAMIC_CONFIG =
            new AtomicReference<>(DynamicAgentConfig.defaults());

    public static PulseTraceAgentConfig staticConfig() {
        return STATIC_CONFIG;
    }

    public static AtomicReference<DynamicAgentConfig> dynamicConfigRef() {
        return DYNAMIC_CONFIG;
    }

    @Override
    public void customize(AutoConfigurationCustomizer autoConfiguration) {
        autoConfiguration.addPropertiesSupplier(PulseTraceAutoConfigurationCustomizerProvider::buildDefaultProperties);
        autoConfiguration.addTracerProviderCustomizer((builder, config) -> {
            builder.setSampler(new PulseTraceDynamicSampler(DYNAMIC_CONFIG));
            PulseTraceProfilingConfig profilingConfig = PulseTraceProfilingConfig.fromSystemAndEnv(STATIC_CONFIG);
            if (profilingConfig.enabled()) {
                PyroscopeOtelConfiguration otelProfCfg = new PyroscopeOtelConfiguration.Builder()
                        .setRootSpanOnly(profilingConfig.rootSpanOnly())
                        .setAddSpanName(profilingConfig.addSpanName())
                        .build();
                builder.addSpanProcessor(new PyroscopeOtelSpanProcessor(otelProfCfg));
            }
            return builder;
        });
        autoConfiguration.addSpanExporterCustomizer((exporter, config) ->
                new PulseTraceSpanExporter(exporter, DYNAMIC_CONFIG));
    }

    static Map<String, String> buildDefaultProperties() {
        Map<String, String> props = new HashMap<>();

        if (isUnset("otel.service.name", "OTEL_SERVICE_NAME")) {
            props.put("otel.service.name", STATIC_CONFIG.serviceName());
        }

        if (isUnset("otel.resource.attributes", "OTEL_RESOURCE_ATTRIBUTES")) {
            props.put("otel.resource.attributes",
                    "deployment.environment.name=" + STATIC_CONFIG.environment()
                            + ",service.instance.id=" + STATIC_CONFIG.instanceId());
        }

        if (isUnset("otel.exporter.otlp.endpoint", "OTEL_EXPORTER_OTLP_ENDPOINT")) {
            props.put("otel.exporter.otlp.endpoint", STATIC_CONFIG.otlpEndpoint());
        }

        if (STATIC_CONFIG.otlpEndpoint().endsWith(":4317")
                && isUnset("otel.exporter.otlp.protocol", "OTEL_EXPORTER_OTLP_PROTOCOL")) {
            props.put("otel.exporter.otlp.protocol", "grpc");
        }

        if (STATIC_CONFIG.hasApiKey() && isUnset("otel.exporter.otlp.headers", "OTEL_EXPORTER_OTLP_HEADERS")) {
            props.put("otel.exporter.otlp.headers", "X-APM-API-Key=" + STATIC_CONFIG.apiKey());
        }

        // Bounded queue and export defaults for failure resilience (P2-M5)
        if (isUnset("otel.bsp.max.queue.size", "OTEL_BSP_MAX_QUEUE_SIZE")) {
            props.put("otel.bsp.max.queue.size", "2048");
        }
        if (isUnset("otel.bsp.max.export.batch.size", "OTEL_BSP_MAX_EXPORT_BATCH_SIZE")) {
            props.put("otel.bsp.max.export.batch.size", "512");
        }
        if (isUnset("otel.bsp.schedule.delay", "OTEL_BSP_SCHEDULE_DELAY")) {
            props.put("otel.bsp.schedule.delay", "5000");
        }
        if (isUnset("otel.bsp.export.timeout", "OTEL_BSP_EXPORT_TIMEOUT")) {
            props.put("otel.bsp.export.timeout", "10000");
        }
        if (isUnset("otel.metric.export.interval", "OTEL_METRIC_EXPORT_INTERVAL")) {
            props.put("otel.metric.export.interval", "15000");
        }
        // Opt-in PostgreSQL SQLCommenter (disabled by default per Phase 9 architecture)
        if (isUnset("otel.instrumentation.jdbc.experimental.sqlcommenter.enabled",
                "OTEL_INSTRUMENTATION_JDBC_EXPERIMENTAL_SQLCOMMENTER_ENABLED")) {
            props.put("otel.instrumentation.jdbc.experimental.sqlcommenter.enabled",
                    String.valueOf(STATIC_CONFIG.sqlCommenterEnabled()));
        }

        applyInstrumentationProfile(props, STATIC_CONFIG.instrumentationProfile());

        return props;
    }

    static void applyInstrumentationProfile(Map<String, String> props, String profile) {
        if ("full".equals(profile)) {
            return;
        }
        if (isUnset("otel.instrumentation.common.default-enabled", "OTEL_INSTRUMENTATION_COMMON_DEFAULT_ENABLED")) {
            props.put("otel.instrumentation.common.default-enabled", "false");
        }

        // Core enterprise Java observability allowlist (minimal & balanced)
        enableIfUnset(props, "spring-webmvc");
        enableIfUnset(props, "servlet");
        enableIfUnset(props, "tomcat");
        enableIfUnset(props, "jdbc");
        enableIfUnset(props, "hikaricp");
        enableIfUnset(props, "runtime-telemetry");

        if (!"minimal".equals(profile)) {
            // Balanced profile (default): adds HTTP clients, Spring Web, async executors, and OTel annotations
            enableIfUnset(props, "spring-web");
            enableIfUnset(props, "apache-httpclient");
            enableIfUnset(props, "java-http-client");
            enableIfUnset(props, "executors");
            enableIfUnset(props, "opentelemetry-instrumentation-annotations");
            enableIfUnset(props, "methods");
        }
    }

    private static void enableIfUnset(Map<String, String> props, String instrumentationName) {
        String sysProp = "otel.instrumentation." + instrumentationName + ".enabled";
        String envVar = "OTEL_INSTRUMENTATION_"
                + instrumentationName.toUpperCase(java.util.Locale.ROOT).replace('-', '_')
                + "_ENABLED";
        if (isUnset(sysProp, envVar)) {
            props.put(sysProp, "true");
        }
    }

    private static boolean isUnset(String sysProp, String envVar) {
        String p = System.getProperty(sysProp);
        if (p != null && !p.isBlank()) {
            return false;
        }
        String e = System.getenv(envVar);
        return e == null || e.isBlank();
    }
}
