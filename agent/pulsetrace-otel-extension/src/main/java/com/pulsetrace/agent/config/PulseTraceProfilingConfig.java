package com.pulsetrace.agent.config;

import java.util.Map;
import java.util.function.Function;

/**
 * Configuration for optional continuous profiling in the PulseTrace Java agent.
 * Disabled by default (pulsetrace.profiling.enabled=false) to preserve zero-overhead baseline.
 */
public final class PulseTraceProfilingConfig {

    private final boolean enabled;
    private final String endpoint;
    private final String apiKey;
    private final boolean cpuEnabled;
    private final String alloc;
    private final String lock;
    private final int intervalMs;
    private final int uploadIntervalSec;
    private final boolean rootSpanOnly;
    private final boolean addSpanName;

    public PulseTraceProfilingConfig(
            boolean enabled,
            String endpoint,
            String apiKey,
            boolean cpuEnabled,
            String alloc,
            String lock,
            int intervalMs,
            int uploadIntervalSec,
            boolean rootSpanOnly,
            boolean addSpanName) {
        this.enabled = enabled;
        this.endpoint = endpoint;
        this.apiKey = apiKey;
        this.cpuEnabled = cpuEnabled;
        this.alloc = alloc;
        this.lock = lock;
        this.intervalMs = intervalMs;
        this.uploadIntervalSec = uploadIntervalSec;
        this.rootSpanOnly = rootSpanOnly;
        this.addSpanName = addSpanName;
    }

    public static PulseTraceProfilingConfig fromSystemAndEnv(PulseTraceAgentConfig agentConfig) {
        return from(System::getProperty, System.getenv(), agentConfig);
    }

    public static PulseTraceProfilingConfig from(
            Function<String, String> sysProps,
            Map<String, String> env,
            PulseTraceAgentConfig agentConfig) {
        boolean enabled = Boolean.parseBoolean(firstNonBlank(
                sysProps.apply("pulsetrace.profiling.enabled"),
                env.get("PULSETRACE_PROFILING_ENABLED"),
                "false"));

        String defaultEndpoint = agentConfig.hasControlPlaneUrl()
                ? agentConfig.controlPlaneUrl() + "/api/v1/agents/profiling"
                : "http://localhost:8080/api/v1/agents/profiling";

        String endpoint = stripTrailingSlash(firstNonBlank(
                sysProps.apply("pulsetrace.profiling.endpoint"),
                env.get("PULSETRACE_PROFILING_ENDPOINT"),
                defaultEndpoint));

        String apiKey = firstNonBlank(
                sysProps.apply("pulsetrace.profiling.api.key"),
                env.get("PULSETRACE_PROFILING_API_KEY"),
                agentConfig.apiKey());

        boolean cpuEnabled = Boolean.parseBoolean(firstNonBlank(
                sysProps.apply("pulsetrace.profiling.cpu.enabled"),
                env.get("PULSETRACE_PROFILING_CPU_ENABLED"),
                "true"));

        String alloc = firstNonBlank(
                sysProps.apply("pulsetrace.profiling.alloc"),
                env.get("PULSETRACE_PROFILING_ALLOC"),
                "512k");

        String lock = firstNonBlank(
                sysProps.apply("pulsetrace.profiling.lock"),
                env.get("PULSETRACE_PROFILING_LOCK"),
                "10ms");

        int intervalMs = parsePositiveInt(firstNonBlank(
                sysProps.apply("pulsetrace.profiling.interval.ms"),
                env.get("PULSETRACE_PROFILING_INTERVAL_MS"),
                "10"), 10);

        int uploadIntervalSec = parsePositiveInt(firstNonBlank(
                sysProps.apply("pulsetrace.profiling.upload.interval.sec"),
                env.get("PULSETRACE_PROFILING_UPLOAD_INTERVAL_SEC"),
                "10"), 10);

        boolean rootSpanOnly = Boolean.parseBoolean(firstNonBlank(
                sysProps.apply("pulsetrace.profiling.root.span.only"),
                env.get("PULSETRACE_PROFILING_ROOT_SPAN_ONLY"),
                "false"));

        boolean addSpanName = Boolean.parseBoolean(firstNonBlank(
                sysProps.apply("pulsetrace.profiling.add.span.name"),
                env.get("PULSETRACE_PROFILING_ADD_SPAN_NAME"),
                "true"));

        return new PulseTraceProfilingConfig(
                enabled,
                endpoint,
                apiKey,
                cpuEnabled,
                alloc,
                lock,
                intervalMs,
                uploadIntervalSec,
                rootSpanOnly,
                addSpanName);
    }

    public boolean enabled() {
        return enabled;
    }

    public String endpoint() {
        return endpoint;
    }

    public String apiKey() {
        return apiKey;
    }

    public boolean cpuEnabled() {
        return cpuEnabled;
    }

    public String alloc() {
        return alloc;
    }

    public String lock() {
        return lock;
    }

    public int intervalMs() {
        return intervalMs;
    }

    public int uploadIntervalSec() {
        return uploadIntervalSec;
    }

    public boolean rootSpanOnly() {
        return rootSpanOnly;
    }

    public boolean addSpanName() {
        return addSpanName;
    }

    private static String firstNonBlank(String... values) {
        for (String v : values) {
            if (v != null && !v.isBlank()) {
                return v.trim();
            }
        }
        return "";
    }

    private static int parsePositiveInt(String raw, int fallback) {
        try {
            int parsed = Integer.parseInt(raw);
            return parsed > 0 ? parsed : fallback;
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static String stripTrailingSlash(String url) {
        String s = url == null ? "" : url.trim();
        while (s.endsWith("/")) {
            s = s.substring(0, s.length() - 1);
        }
        return s;
    }
}
