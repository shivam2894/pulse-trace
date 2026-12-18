package com.apm.platform.controlplane.security;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "apm.oidc")
public class OidcProperties {
    private boolean jitProvisioning = false;
    private String defaultRole = "VIEWER";
    private boolean localLoginEnabled = true;
    private String frontendRedirectUrl = "/";

    public boolean isJitProvisioning() { return jitProvisioning; }
    public void setJitProvisioning(boolean jitProvisioning) { this.jitProvisioning = jitProvisioning; }
    public String getDefaultRole() { return defaultRole; }
    public void setDefaultRole(String defaultRole) { this.defaultRole = defaultRole; }
    public boolean isLocalLoginEnabled() { return localLoginEnabled; }
    public void setLocalLoginEnabled(boolean localLoginEnabled) { this.localLoginEnabled = localLoginEnabled; }
    public String getFrontendRedirectUrl() { return frontendRedirectUrl; }
    public void setFrontendRedirectUrl(String frontendRedirectUrl) { this.frontendRedirectUrl = frontendRedirectUrl; }
}
