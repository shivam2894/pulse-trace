package com.apm.platform.storage.clickhouse;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "apm.storage.clickhouse")
public class ClickHouseProperties {

    private String url = "http://localhost:8123";
    private String username = "apm_ch_user";
    private String password = "";
    private int traceRetentionDays = 7;
    private int metricRetentionDays = 30;
    private Query query = new Query();

    public Query getQuery() {
        return query;
    }

    public void setQuery(Query query) {
        this.query = query != null ? query : new Query();
    }

    public static class Query {
        private int maxConcurrent = 16;
        private int queueCapacity = 64;
        private int maxPerTenant = 6;
        private int timeoutSeconds = 10;
        private int maxExecutionTimeSeconds = 10;

        public int getMaxConcurrent() {
            return maxConcurrent;
        }

        public void setMaxConcurrent(int maxConcurrent) {
            this.maxConcurrent = Math.max(1, maxConcurrent);
        }

        public int getQueueCapacity() {
            return queueCapacity;
        }

        public void setQueueCapacity(int queueCapacity) {
            this.queueCapacity = Math.max(0, queueCapacity);
        }

        public int getMaxPerTenant() {
            return maxPerTenant;
        }

        public void setMaxPerTenant(int maxPerTenant) {
            this.maxPerTenant = Math.max(1, maxPerTenant);
        }

        public int getTimeoutSeconds() {
            return timeoutSeconds;
        }

        public void setTimeoutSeconds(int timeoutSeconds) {
            this.timeoutSeconds = Math.max(1, timeoutSeconds);
        }

        public int getMaxExecutionTimeSeconds() {
            return maxExecutionTimeSeconds;
        }

        public void setMaxExecutionTimeSeconds(int maxExecutionTimeSeconds) {
            this.maxExecutionTimeSeconds = Math.max(1, maxExecutionTimeSeconds);
        }
    }

    public String getUrl() {
        return url;
    }

    public void setUrl(String url) {
        this.url = url;
    }

    public String getUsername() {
        return username;
    }

    public void setUsername(String username) {
        this.username = username;
    }

    public String getPassword() {
        return password;
    }

    public void setPassword(String password) {
        this.password = password;
    }

    public int getTraceRetentionDays() {
        return traceRetentionDays;
    }

    public void setTraceRetentionDays(int traceRetentionDays) {
        this.traceRetentionDays = traceRetentionDays;
    }

    public int getMetricRetentionDays() {
        return metricRetentionDays;
    }

    public void setMetricRetentionDays(int metricRetentionDays) {
        this.metricRetentionDays = metricRetentionDays;
    }

    public String httpBaseUrl() {
        String u = url == null ? "http://localhost:8123" : url.trim();
        if (u.startsWith("jdbc:clickhouse://")) {
            u = "http://" + u.substring("jdbc:clickhouse://".length());
        } else if (u.startsWith("jdbc:ch://")) {
            u = "http://" + u.substring("jdbc:ch://".length());
        }
        int slashIdx = u.indexOf('/', u.indexOf("://") + 3);
        return slashIdx > 0 ? u.substring(0, slashIdx) : u;
    }

    public String databaseName() {
        String u = url == null ? "" : url.trim();
        int schemeEnd = u.indexOf("://");
        if (schemeEnd < 0) {
            return "apm_telemetry";
        }
        int slashIdx = u.indexOf('/', schemeEnd + 3);
        if (slashIdx < 0 || slashIdx + 1 >= u.length()) {
            return "apm_telemetry";
        }
        String db = u.substring(slashIdx + 1);
        int qIdx = db.indexOf('?');
        return qIdx >= 0 ? db.substring(0, qIdx) : db;
    }
}
