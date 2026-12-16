package com.apm.platform.storage;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "apm.storage.clickhouse")
public class ClickHouseProperties {
    private String url = "jdbc:clickhouse://localhost:8123/apm_telemetry";
    private String username = "";
    private String password = "";
    private int traceRetentionDays = 7;
    private int metricRetentionDays = 30;

    public String getUrl() { return url; }
    public void setUrl(String url) { this.url = url; }
    public String getUsername() { return username; }
    public void setUsername(String username) { this.username = username; }
    public String getPassword() { return password; }
    public void setPassword(String password) { this.password = password; }
    public int getTraceRetentionDays() { return traceRetentionDays; }
    public void setTraceRetentionDays(int traceRetentionDays) { this.traceRetentionDays = traceRetentionDays; }
    public int getMetricRetentionDays() { return metricRetentionDays; }
    public void setMetricRetentionDays(int metricRetentionDays) { this.metricRetentionDays = metricRetentionDays; }
}
