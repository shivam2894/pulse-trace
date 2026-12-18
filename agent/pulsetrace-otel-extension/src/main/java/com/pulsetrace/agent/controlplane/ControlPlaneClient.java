package com.pulsetrace.agent.controlplane;

import com.pulsetrace.agent.config.DynamicAgentConfig;
import com.pulsetrace.agent.config.JsonUtil;
import com.pulsetrace.agent.config.PulseTraceAgentConfig;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * HTTP client for PulseTrace Control Plane agent endpoints (heartbeat & conditional config polling).
 * Uses JDK java.net.http.HttpClient with zero external dependencies and never logs raw API keys.
 */
public final class ControlPlaneClient {

    private static final Pattern MAX_AGE_PATTERN = Pattern.compile("max-age=(\\d+)", Pattern.CASE_INSENSITIVE);
    private static final int MIN_POLL_SECONDS = 5;
    private static final int DEFAULT_POLL_SECONDS = 300;

    private final PulseTraceAgentConfig config;
    private final HttpClient httpClient;

    public ControlPlaneClient(PulseTraceAgentConfig config) {
        this(config, HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .executor(Executors.newSingleThreadExecutor(r -> {
                    Thread t = new Thread(r, "pulsetrace-http-client");
                    t.setDaemon(true);
                    return t;
                }))
                .build());
    }

    public ControlPlaneClient(PulseTraceAgentConfig config, HttpClient httpClient) {
        this.config = config;
        this.httpClient = httpClient;
    }

    public HeartbeatResult sendHeartbeat() {
        if (!config.hasControlPlaneUrl()) {
            return HeartbeatResult.disabled();
        }
        String payload = buildHeartbeatJson();
        HttpRequest.Builder reqBuilder = HttpRequest.newBuilder()
                .uri(URI.create(config.controlPlaneUrl() + "/api/v1/agents/heartbeat"))
                .timeout(Duration.ofSeconds(5))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(payload, StandardCharsets.UTF_8));
        if (config.hasApiKey()) {
            reqBuilder.header("X-APM-API-Key", config.apiKey());
        }

        try {
            HttpResponse<String> response = httpClient.send(reqBuilder.build(), HttpResponse.BodyHandlers.ofString());
            int status = response.statusCode();
            if (status >= 200 && status < 300) {
                return HeartbeatResult.ok(status);
            }
            return HeartbeatResult.httpError(status);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return HeartbeatResult.networkError(e.getMessage());
        } catch (Exception e) {
            return HeartbeatResult.networkError(e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }

    public ConfigPollResult fetchConfig(String currentEtag) {
        if (!config.hasControlPlaneUrl()) {
            return ConfigPollResult.disabled();
        }
        String query = "serviceName=" + urlEncode(config.serviceName())
                + "&environment=" + urlEncode(config.environment());
        URI uri = URI.create(config.controlPlaneUrl() + "/api/v1/agents/config?" + query);

        HttpRequest.Builder reqBuilder = HttpRequest.newBuilder()
                .uri(uri)
                .timeout(Duration.ofSeconds(5))
                .GET();
        if (config.hasApiKey()) {
            reqBuilder.header("X-APM-API-Key", config.apiKey());
        }
        if (currentEtag != null && !currentEtag.isBlank()) {
            reqBuilder.header("If-None-Match", currentEtag);
        }

        try {
            HttpResponse<String> response = httpClient.send(reqBuilder.build(), HttpResponse.BodyHandlers.ofString());
            int status = response.statusCode();
            int maxAgeSec = parseMaxAgeSeconds(
                    response.headers().firstValue("Cache-Control").orElse(null),
                    config.configPollIntervalSec());

            if (status == 304) {
                return ConfigPollResult.notModified(maxAgeSec);
            }
            if (status >= 200 && status < 300) {
                DynamicAgentConfig parsed = DynamicAgentConfig.fromJson(response.body());
                String headerEtag = response.headers().firstValue("ETag").orElse(parsed.versionEtag());
                if (headerEtag != null && !headerEtag.equals(parsed.versionEtag())) {
                    parsed = new DynamicAgentConfig(
                            headerEtag,
                            parsed.samplingRate(),
                            parsed.slowRequestThresholdMs(),
                            parsed.captureSqlParameters(),
                            parsed.urlNormalizationRules());
                }
                return ConfigPollResult.updated(parsed, maxAgeSec);
            }
            return ConfigPollResult.httpError(status, maxAgeSec);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return ConfigPollResult.networkError(e.getMessage(), config.configPollIntervalSec());
        } catch (Exception e) {
            return ConfigPollResult.networkError(
                    e.getClass().getSimpleName() + ": " + e.getMessage(),
                    config.configPollIntervalSec());
        }
    }

    String buildHeartbeatJson() {
        String host = PulseTraceAgentConfig.resolveHostName();
        String runtimeVersion = "Java " + System.getProperty("java.version", "unknown");
        return "{"
                + "\"instanceId\":\"" + JsonUtil.escapeJson(config.instanceId()) + "\","
                + "\"serviceName\":\"" + JsonUtil.escapeJson(config.serviceName()) + "\","
                + "\"environment\":\"" + JsonUtil.escapeJson(config.environment()) + "\","
                + "\"hostName\":\"" + JsonUtil.escapeJson(host) + "\","
                + "\"agentVersion\":\"" + JsonUtil.escapeJson(config.agentVersion()) + "\","
                + "\"runtimeVersion\":\"" + JsonUtil.escapeJson(runtimeVersion) + "\""
                + "}";
    }

    public static int parseMaxAgeSeconds(String cacheControlHeader, int fallbackSeconds) {
        if (cacheControlHeader != null && !cacheControlHeader.isBlank()) {
            Matcher matcher = MAX_AGE_PATTERN.matcher(cacheControlHeader);
            if (matcher.find()) {
                try {
                    int parsed = Integer.parseInt(matcher.group(1));
                    return Math.max(MIN_POLL_SECONDS, parsed);
                } catch (NumberFormatException ignored) {
                }
            }
        }
        return Math.max(MIN_POLL_SECONDS, fallbackSeconds > 0 ? fallbackSeconds : DEFAULT_POLL_SECONDS);
    }

    private static String urlEncode(String value) {
        return URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8);
    }

    public static final class HeartbeatResult {
        private final boolean success;
        private final boolean disabled;
        private final int statusCode;
        private final String error;

        private HeartbeatResult(boolean success, boolean disabled, int statusCode, String error) {
            this.success = success;
            this.disabled = disabled;
            this.statusCode = statusCode;
            this.error = error;
        }

        public static HeartbeatResult ok(int statusCode) {
            return new HeartbeatResult(true, false, statusCode, null);
        }

        public static HeartbeatResult httpError(int statusCode) {
            return new HeartbeatResult(false, false, statusCode, "HTTP " + statusCode);
        }

        public static HeartbeatResult networkError(String message) {
            return new HeartbeatResult(false, false, -1, message);
        }

        public static HeartbeatResult disabled() {
            return new HeartbeatResult(false, true, 0, null);
        }

        public boolean isSuccess() { return success; }
        public boolean isDisabled() { return disabled; }
        public int statusCode() { return statusCode; }
        public boolean isAuthError() { return statusCode == 401 || statusCode == 403; }
        public Optional<String> error() { return Optional.ofNullable(error); }
    }

    public static final class ConfigPollResult {
        public enum Status { DISABLED, UPDATED, NOT_MODIFIED, HTTP_ERROR, NETWORK_ERROR }

        private final Status status;
        private final int statusCode;
        private final int nextPollDelaySec;
        private final DynamicAgentConfig config;
        private final String error;

        private ConfigPollResult(Status status, int statusCode, int nextPollDelaySec, DynamicAgentConfig config, String error) {
            this.status = status;
            this.statusCode = statusCode;
            this.nextPollDelaySec = nextPollDelaySec;
            this.config = config;
            this.error = error;
        }

        public static ConfigPollResult disabled() {
            return new ConfigPollResult(Status.DISABLED, 0, DEFAULT_POLL_SECONDS, null, null);
        }

        public static ConfigPollResult updated(DynamicAgentConfig config, int maxAgeSec) {
            return new ConfigPollResult(Status.UPDATED, 200, maxAgeSec, config, null);
        }

        public static ConfigPollResult notModified(int maxAgeSec) {
            return new ConfigPollResult(Status.NOT_MODIFIED, 304, maxAgeSec, null, null);
        }

        public static ConfigPollResult httpError(int statusCode, int nextPollDelaySec) {
            return new ConfigPollResult(Status.HTTP_ERROR, statusCode, nextPollDelaySec, null, "HTTP " + statusCode);
        }

        public static ConfigPollResult networkError(String error, int nextPollDelaySec) {
            return new ConfigPollResult(Status.NETWORK_ERROR, -1, nextPollDelaySec, null, error);
        }

        public Status status() { return status; }
        public int statusCode() { return statusCode; }
        public int nextPollDelaySec() { return nextPollDelaySec; }
        public Optional<DynamicAgentConfig> config() { return Optional.ofNullable(config); }
        public Optional<String> error() { return Optional.ofNullable(error); }
        public boolean isAuthError() { return statusCode == 401 || statusCode == 403; }
    }
}
