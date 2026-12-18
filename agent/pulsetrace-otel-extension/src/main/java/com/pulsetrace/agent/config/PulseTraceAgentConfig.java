package com.pulsetrace.agent.config;

import java.net.InetAddress;
import java.util.Map;
import java.util.UUID;

/**
 * Immutable configuration for the PulseTrace Java Agent extension.
 * Precedence: System properties (-Dpulsetrace.*) > Environment variables (PULSETRACE_*) > OTel fallbacks > defaults.
 */
public final class PulseTraceAgentConfig {

    private final String serviceName;
    private final String environment;
    private final String instanceId;
    private final String controlPlaneUrl;
    private final String apiKey;
    private final String otlpEndpoint;
    private final int heartbeatIntervalSec;
    private final int configPollIntervalSec;
    private final String agentVersion;
    private final String instrumentationProfile;
    private final boolean sqlCommenterEnabled;

    private PulseTraceAgentConfig(
            String serviceName,
            String environment,
            String instanceId,
            String controlPlaneUrl,
            String apiKey,
            String otlpEndpoint,
            int heartbeatIntervalSec,
            int configPollIntervalSec,
            String agentVersion,
            String instrumentationProfile,
            boolean sqlCommenterEnabled) {
        this.serviceName = serviceName;
        this.environment = environment;
        this.instanceId = instanceId;
        this.controlPlaneUrl = normalizeUrl(controlPlaneUrl);
        this.apiKey = apiKey;
        this.otlpEndpoint = normalizeUrl(otlpEndpoint);
        this.heartbeatIntervalSec = Math.max(5, heartbeatIntervalSec);
        this.configPollIntervalSec = Math.max(5, configPollIntervalSec);
        this.agentVersion = agentVersion;
        this.instrumentationProfile = instrumentationProfile;
        this.sqlCommenterEnabled = sqlCommenterEnabled;
    }

    public static PulseTraceAgentConfig load() {
        return load(System.getProperties()::getProperty, System.getenv());
    }

    public static PulseTraceAgentConfig load(
            java.util.function.Function<String, String> sysProps,
            Map<String, String> env) {
        String serviceName = firstNonBlank(
                sysProps.apply("pulsetrace.service.name"),
                env.get("PULSETRACE_SERVICE_NAME"),
                sysProps.apply("otel.service.name"),
                env.get("OTEL_SERVICE_NAME"),
                "unknown_service:java");

        String environment = firstNonBlank(
                sysProps.apply("pulsetrace.environment"),
                env.get("PULSETRACE_ENVIRONMENT"),
                "default");

        String host = resolveHostName();
        String defaultInstanceId = host + "-" + UUID.randomUUID().toString().substring(0, 8);
        String instanceId = firstNonBlank(
                sysProps.apply("pulsetrace.instance.id"),
                env.get("PULSETRACE_INSTANCE_ID"),
                defaultInstanceId);

        String controlPlaneUrl = firstNonBlank(
                sysProps.apply("pulsetrace.control.plane.url"),
                env.get("PULSETRACE_CONTROL_PLANE_URL"),
                "");

        String apiKey = firstNonBlank(
                sysProps.apply("pulsetrace.api.key"),
                env.get("PULSETRACE_API_KEY"),
                "");

        String otlpEndpoint = firstNonBlank(
                sysProps.apply("pulsetrace.otlp.endpoint"),
                env.get("PULSETRACE_OTLP_ENDPOINT"),
                sysProps.apply("otel.exporter.otlp.endpoint"),
                env.get("OTEL_EXPORTER_OTLP_ENDPOINT"),
                "http://localhost:4318");

        int heartbeatIntervalSec = parseIntOrDefault(
                firstNonBlank(
                        sysProps.apply("pulsetrace.heartbeat.interval.sec"),
                        env.get("PULSETRACE_HEARTBEAT_INTERVAL_SEC"),
                        "30"),
                30);

        int configPollIntervalSec = parseIntOrDefault(
                firstNonBlank(
                        sysProps.apply("pulsetrace.config.poll.interval.sec"),
                        env.get("PULSETRACE_CONFIG_POLL_INTERVAL_SEC"),
                        "30"),
                30);

        String pkgVersion = PulseTraceAgentConfig.class.getPackage() != null
                ? PulseTraceAgentConfig.class.getPackage().getImplementationVersion()
                : null;
        String agentVersion = firstNonBlank(pkgVersion, "0.1.0-SNAPSHOT");

        String instrumentationProfile = firstNonBlank(
                sysProps.apply("pulsetrace.instrumentation.profile"),
                env.get("PULSETRACE_INSTRUMENTATION_PROFILE"),
                "balanced").toLowerCase(java.util.Locale.ROOT);

        boolean sqlCommenterEnabled = Boolean.parseBoolean(firstNonBlank(
                sysProps.apply("pulsetrace.sqlcommenter.enabled"),
                sysProps.apply("sqlcommenter.enabled"),
                env.get("PULSETRACE_SQLCOMMENTER_ENABLED"),
                "false"));

        return new PulseTraceAgentConfig(
                serviceName,
                environment,
                instanceId,
                controlPlaneUrl,
                apiKey,
                otlpEndpoint,
                heartbeatIntervalSec,
                configPollIntervalSec,
                agentVersion,
                instrumentationProfile,
                sqlCommenterEnabled);
    }

    public String serviceName() {
        return serviceName;
    }

    public String environment() {
        return environment;
    }

    public String instanceId() {
        return instanceId;
    }

    public String controlPlaneUrl() {
        return controlPlaneUrl;
    }

    public boolean hasControlPlaneUrl() {
        return controlPlaneUrl != null && !controlPlaneUrl.isEmpty();
    }

    public String apiKey() {
        return apiKey;
    }

    public boolean hasApiKey() {
        return apiKey != null && !apiKey.isEmpty();
    }

    public String maskedApiKey() {
        if (!hasApiKey()) {
            return "<none>";
        }
        if (apiKey.length() <= 7) {
            return "***";
        }
        return apiKey.substring(0, 7) + "***";
    }

    public String otlpEndpoint() {
        return otlpEndpoint;
    }

    public int heartbeatIntervalSec() {
        return heartbeatIntervalSec;
    }

    public int configPollIntervalSec() {
        return configPollIntervalSec;
    }

    public String agentVersion() {
        return agentVersion;
    }

    public String instrumentationProfile() {
        return instrumentationProfile;
    }

    public boolean sqlCommenterEnabled() {
        return sqlCommenterEnabled;
    }

    public static String resolveHostName() {
        String envHost = System.getenv("HOSTNAME");
        if (envHost != null && !envHost.isBlank()) {
            return envHost.trim();
        }
        try {
            String host = InetAddress.getLocalHost().getHostName();
            if (host != null && !host.isBlank()) {
                return host;
            }
        } catch (Exception ignored) {
        }
        return "unknown-host";
    }

    private static String normalizeUrl(String url) {
        if (url == null) {
            return "";
        }
        String trimmed = url.trim();
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }

    private static String firstNonBlank(String... values) {
        for (String v : values) {
            if (v != null && !v.isBlank()) {
                return v.trim();
            }
        }
        return "";
    }

    private static int parseIntOrDefault(String value, int fallback) {
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    @Override
    public String toString() {
        return "PulseTraceAgentConfig{" +
                "serviceName='" + serviceName + '\'' +
                ", environment='" + environment + '\'' +
                ", instanceId='" + instanceId + '\'' +
                ", controlPlaneUrl='" + controlPlaneUrl + '\'' +
                ", apiKey='" + maskedApiKey() + '\'' +
                ", otlpEndpoint='" + otlpEndpoint + '\'' +
                ", heartbeatIntervalSec=" + heartbeatIntervalSec +
                ", configPollIntervalSec=" + configPollIntervalSec +
                ", agentVersion='" + agentVersion + '\'' +
                '}';
    }
}
