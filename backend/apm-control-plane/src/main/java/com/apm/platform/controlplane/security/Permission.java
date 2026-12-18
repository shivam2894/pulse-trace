package com.apm.platform.controlplane.security;

import java.util.Map;
import java.util.Set;

/**
 * Explicit RBAC permission matrix for PulseTrace's four standard roles.
 */
public enum Permission {
    TELEMETRY_READ,
    APPLICATION_READ,
    APPLICATION_MANAGE,
    API_KEY_MANAGE,
    AGENT_CONFIG_MANAGE,
    DASHBOARD_READ,
    DASHBOARD_WRITE,
    ALERT_READ,
    ALERT_LIFECYCLE,
    ALERT_CONFIG,
    DBM_READ,
    DBM_MANAGE,
    SYNTHETIC_READ,
    SYNTHETIC_MANAGE,
    AUDIT_READ,
    USER_MANAGE;

    private static final Map<String, Set<Permission>> ROLE_PERMISSIONS = Map.of(
            "ORG_ADMIN", Set.of(Permission.values()),
            "OPERATOR", Set.of(
                    TELEMETRY_READ, APPLICATION_READ, APPLICATION_MANAGE, API_KEY_MANAGE, AGENT_CONFIG_MANAGE,
                    DASHBOARD_READ, DASHBOARD_WRITE, ALERT_READ, ALERT_LIFECYCLE, ALERT_CONFIG,
                    DBM_READ, DBM_MANAGE, SYNTHETIC_READ, SYNTHETIC_MANAGE, AUDIT_READ
            ),
            "DEVELOPER", Set.of(
                    TELEMETRY_READ, APPLICATION_READ, APPLICATION_MANAGE, AGENT_CONFIG_MANAGE,
                    DASHBOARD_READ, DASHBOARD_WRITE, ALERT_READ, ALERT_LIFECYCLE,
                    DBM_READ, SYNTHETIC_READ
            ),
            "VIEWER", Set.of(
                    TELEMETRY_READ, APPLICATION_READ, DASHBOARD_READ, ALERT_READ, DBM_READ, SYNTHETIC_READ
            )
    );

    public static boolean roleHasPermission(String roleName, Permission permission) {
        if (roleName == null) {
            return false;
        }
        String normalized = roleName.startsWith("ROLE_") ? roleName.substring(5) : roleName;
        if ("ADMIN".equals(normalized)) {
            normalized = "ORG_ADMIN";
        }
        return ROLE_PERMISSIONS.getOrDefault(normalized, Set.of()).contains(permission);
    }
}
