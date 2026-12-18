package com.pulsetrace.agent.tracing;

import java.sql.CallableStatement;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Locale;

/**
 * Opt-in Oracle session context correlation using DBMS_SESSION and DBMS_APPLICATION_INFO
 * (CLIENT_IDENTIFIER, MODULE, ACTION) rather than dynamic SQL comments.
 * Preserves Oracle shared-pool cursor caching and cleans up pooled connections on return.
 */
public final class OracleSessionContextHelper {

    private static final String SET_CTX_PLSQL =
            "BEGIN DBMS_SESSION.SET_IDENTIFIER(?); DBMS_APPLICATION_INFO.SET_MODULE(?, ?); END;";
    private static final String CLEAR_CTX_PLSQL =
            "BEGIN DBMS_SESSION.CLEAR_IDENTIFIER; DBMS_APPLICATION_INFO.SET_MODULE(NULL, NULL); END;";

    private OracleSessionContextHelper() {
    }

    public static boolean applySessionContext(
            boolean enabled,
            Connection connection,
            String traceId,
            String serviceName,
            String route) {
        if (!enabled || connection == null) {
            return false;
        }
        try {
            String url = connection.getMetaData().getURL();
            if (url == null || !url.toLowerCase(Locale.ROOT).startsWith("jdbc:oracle:")) {
                return false;
            }
            String safeTraceId = sanitize(traceId, 64);
            String safeModule = sanitize(serviceName, 48);
            String safeAction = sanitize(route, 32);
            try (CallableStatement cs = connection.prepareCall(SET_CTX_PLSQL)) {
                cs.setString(1, safeTraceId);
                cs.setString(2, safeModule);
                cs.setString(3, safeAction);
                cs.execute();
            }
            return true;
        } catch (SQLException | RuntimeException ignored) {
            // Never break application SQL execution if Oracle correlation fails or lacks privileges
            return false;
        }
    }

    public static void clearSessionContext(boolean enabled, Connection connection) {
        if (!enabled || connection == null) {
            return;
        }
        try {
            String url = connection.getMetaData().getURL();
            if (url == null || !url.toLowerCase(Locale.ROOT).startsWith("jdbc:oracle:")) {
                return;
            }
            try (CallableStatement cs = connection.prepareCall(CLEAR_CTX_PLSQL)) {
                cs.execute();
            }
        } catch (SQLException | RuntimeException ignored) {
            // Safe no-op on pool cleanup
        }
    }

    static String sanitize(String raw, int maxLen) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        String clean = raw.trim().replaceAll("[\\r\\n\\t\\u0000]", " ");
        int q = clean.indexOf('?');
        if (q >= 0) {
            clean = clean.substring(0, q);
        }
        return clean.length() > maxLen ? clean.substring(0, maxLen) : clean;
    }
}
