package com.apm.platform.controlplane.security;

import java.util.UUID;
import java.util.function.Supplier;

/**
 * Trusted request/task-scoped tenant context.
 * Never populated from untrusted client headers or query parameters;
 * populated only from authenticated user/OIDC/API-key principals or explicit background iteration.
 */
public final class TenantContext {

    private static final ThreadLocal<UUID> CURRENT_TENANT = new ThreadLocal<>();

    private TenantContext() {}

    public static void setTenantId(UUID tenantId) {
        if (tenantId == null) {
            throw new IllegalArgumentException("tenantId must not be null");
        }
        CURRENT_TENANT.set(tenantId);
    }

    public static UUID getTenantIdOrNull() {
        return CURRENT_TENANT.get();
    }

    public static UUID requireTenantId() {
        UUID id = CURRENT_TENANT.get();
        if (id == null) {
            throw new IllegalStateException("No trusted TenantContext bound to current execution thread");
        }
        return id;
    }

    public static void clear() {
        CURRENT_TENANT.remove();
    }

    public static <T> T runWithTenant(UUID tenantId, Supplier<T> action) {
        UUID previous = CURRENT_TENANT.get();
        setTenantId(tenantId);
        try {
            return action.get();
        } finally {
            if (previous != null) {
                CURRENT_TENANT.set(previous);
            } else {
                CURRENT_TENANT.remove();
            }
        }
    }

    public static void runWithTenant(UUID tenantId, Runnable action) {
        runWithTenant(tenantId, () -> {
            action.run();
            return null;
        });
    }
}
