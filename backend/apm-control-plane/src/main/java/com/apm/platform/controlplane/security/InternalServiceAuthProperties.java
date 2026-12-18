package com.apm.platform.controlplane.security;

import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "apm.internal")
public class InternalServiceAuthProperties {

    private static final Logger log = LoggerFactory.getLogger(InternalServiceAuthProperties.class);

    private String otlpAuthSecret = "";
    private String alertmanagerSinkSecret = "";
    private String metricsScrapeSecret = "";

    @PostConstruct
    void logDiagnostics() {
        if (otlpAuthSecret == null || otlpAuthSecret.isBlank()) {
            log.warn("PULSETRACE_INTERNAL_AUTH_SECRET (apm.internal.otlp-auth-secret) is not set; "
                    + "/api/v1/internal/auth/otlp/** will fail closed (401) until configured.");
        }
        if (alertmanagerSinkSecret == null || alertmanagerSinkSecret.isBlank()) {
            log.warn("PULSETRACE_ALERTMANAGER_SINK_SECRET (apm.internal.alertmanager-sink-secret) is not set; "
                    + "/api/v1/alerts/internal/alertmanager-sink will fail closed (401) until configured.");
        }
    }

    public String getOtlpAuthSecret() {
        return otlpAuthSecret;
    }

    public void setOtlpAuthSecret(String otlpAuthSecret) {
        this.otlpAuthSecret = otlpAuthSecret;
    }

    public String getAlertmanagerSinkSecret() {
        return alertmanagerSinkSecret;
    }

    public void setAlertmanagerSinkSecret(String alertmanagerSinkSecret) {
        this.alertmanagerSinkSecret = alertmanagerSinkSecret;
    }

    public String getMetricsScrapeSecret() {
        return metricsScrapeSecret;
    }

    public void setMetricsScrapeSecret(String metricsScrapeSecret) {
        this.metricsScrapeSecret = metricsScrapeSecret;
    }
}
