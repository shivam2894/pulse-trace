package com.pulsetrace.agent.tracing;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Opt-in PostgreSQL SQLCommenter helper (disabled by default: sqlcommenter.enabled=false).
 * Emits safe /*traceparent='...',route='...'*\/ comments without SQL parameter values or PII.
 */
public final class PostgresSqlCommenter {

    private static final Pattern TRACEPARENT_PATTERN = Pattern.compile("^00-[a-fA-F0-9]{32}-[a-fA-F0-9]{16}-[0-9]{2}$");

    private PostgresSqlCommenter() {
    }

    public static String appendCommentIfEnabled(
            boolean enabled,
            String jdbcUrl,
            String sql,
            String traceparent,
            String route) {
        if (!enabled || sql == null || sql.isBlank()) {
            return sql;
        }
        if (jdbcUrl == null || !jdbcUrl.toLowerCase(Locale.ROOT).startsWith("jdbc:postgresql:")) {
            return sql;
        }
        if (traceparent == null || !TRACEPARENT_PATTERN.matcher(traceparent.trim()).matches()) {
            return sql;
        }
        // Avoid double-commenting if already annotated
        if (sql.contains("traceparent=")) {
            return sql;
        }
        String safeRoute = sanitizeCommentValue(route, 120);
        String comment = "/*traceparent='" + traceparent.trim().toLowerCase(Locale.ROOT) + "'"
                + (safeRoute.isEmpty() ? "" : ",route='" + safeRoute + "'")
                + "*/";
        return sql + " " + comment;
    }

    private static String sanitizeCommentValue(String raw, int maxLen) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        String clean = raw.trim()
                .replace("*/", "")
                .replace("/*", "")
                .replace("'", "")
                .replaceAll("[\\r\\n\\t]", " ");
        int q = clean.indexOf('?');
        if (q >= 0) {
            clean = clean.substring(0, q);
        }
        return clean.length() > maxLen ? clean.substring(0, maxLen) : clean;
    }
}
