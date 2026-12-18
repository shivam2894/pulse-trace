package com.apm.platform.profiling;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "apm.profiling")
public class ProfilingProperties {

    private boolean enabled = false;
    private String baseUrl = "http://localhost:4040";
    private int connectTimeoutMs = 2000;
    private int requestTimeoutMs = 5000;
    private int maxConcurrentQueries = 8;
    private int maxConcurrentIngest = 8;
    private int maxResponseBytes = 4 * 1024 * 1024;
    private int maxIngestBytes = 10 * 1024 * 1024;

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getBaseUrl() {
        return baseUrl;
    }

    public void setBaseUrl(String baseUrl) {
        this.baseUrl = baseUrl;
    }

    public int getConnectTimeoutMs() {
        return connectTimeoutMs;
    }

    public void setConnectTimeoutMs(int connectTimeoutMs) {
        this.connectTimeoutMs = connectTimeoutMs;
    }

    public int getRequestTimeoutMs() {
        return requestTimeoutMs;
    }

    public void setRequestTimeoutMs(int requestTimeoutMs) {
        this.requestTimeoutMs = requestTimeoutMs;
    }

    public int getMaxConcurrentQueries() {
        return maxConcurrentQueries;
    }

    public void setMaxConcurrentQueries(int maxConcurrentQueries) {
        this.maxConcurrentQueries = maxConcurrentQueries;
    }

    public int getMaxConcurrentIngest() {
        return maxConcurrentIngest;
    }

    public void setMaxConcurrentIngest(int maxConcurrentIngest) {
        this.maxConcurrentIngest = maxConcurrentIngest;
    }

    public int getMaxResponseBytes() {
        return maxResponseBytes;
    }

    public void setMaxResponseBytes(int maxResponseBytes) {
        this.maxResponseBytes = maxResponseBytes;
    }

    public int getMaxIngestBytes() {
        return maxIngestBytes;
    }

    public void setMaxIngestBytes(int maxIngestBytes) {
        this.maxIngestBytes = maxIngestBytes;
    }
}
