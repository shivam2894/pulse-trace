package com.apm.platform.controlplane.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class DbmSqlNormalizer {

    private static final Pattern TRACEPARENT_COMMENT =
            Pattern.compile("/\\*\\s*traceparent\\s*=\\s*'00-([a-fA-F0-9]{32})-[a-fA-F0-9]{16}-[0-9]{2}'[^*]*\\*/");
    private static final Pattern ORACLE_Q_LITERAL = Pattern.compile("(?i)\\bq'\\[.*?\\]'");
    private static final Pattern NATIONAL_STRING_LITERAL = Pattern.compile("(?i)N'([^']|'')*'");
    private static final Pattern STRING_LITERAL = Pattern.compile("'([^']|'')*'");
    private static final Pattern NUMERIC_LITERAL = Pattern.compile("\\b\\d+(\\.\\d+)?\\b");
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");
    private static final Pattern MONGO_SENSITIVE_KV = Pattern.compile(
            "(?i)(\"(?:password|pwd|secret|token|apikey|api_key|ssn|email|creditcard)\"\\s*:\\s*)(\"[^\"]*\"|\\d+|true|false)");
    private static final Pattern MONGO_JSON_STRING_VAL = Pattern.compile(":\\s*\"([^\"\\\\]|\\\\.)*\"");
    private static final Pattern MONGO_JSON_ARRAY_VAL = Pattern.compile(":\\s*\\[[^\\]]*\\]");

    private DbmSqlNormalizer() {
    }

    public static String extractTraceId(String sql) {
        if (sql == null || sql.isBlank()) return "";
        Matcher m = TRACEPARENT_COMMENT.matcher(sql);
        return m.find() ? m.group(1).toLowerCase(Locale.ROOT) : "";
    }

    public static String normalizeForEngine(String engine, String statement) {
        if (statement == null || statement.isBlank()) return "";
        if (engine != null && "MONGODB".equalsIgnoreCase(engine.trim())) {
            return normalizeMongoCommand(statement);
        }
        return normalizeSql(statement);
    }

    public static String normalizeSql(String sql) {
        if (sql == null || sql.isBlank()) return "";
        String stripped = TRACEPARENT_COMMENT.matcher(sql).replaceAll(" ");
        stripped = ORACLE_Q_LITERAL.matcher(stripped).replaceAll("?");
        stripped = NATIONAL_STRING_LITERAL.matcher(stripped).replaceAll("?");
        stripped = STRING_LITERAL.matcher(stripped).replaceAll("?");
        stripped = NUMERIC_LITERAL.matcher(stripped).replaceAll("?");
        stripped = WHITESPACE.matcher(stripped).replaceAll(" ").trim();
        return stripped.length() > 500 ? stripped.substring(0, 500) : stripped;
    }

    public static String normalizeMongoCommand(String rawCommand) {
        if (rawCommand == null || rawCommand.isBlank()) return "";
        String s = MONGO_SENSITIVE_KV.matcher(rawCommand).replaceAll("$1\"?\"");
        s = MONGO_JSON_STRING_VAL.matcher(s).replaceAll(": \"?\"");
        s = MONGO_JSON_ARRAY_VAL.matcher(s).replaceAll(": [?]");
        s = NUMERIC_LITERAL.matcher(s).replaceAll("?");
        s = WHITESPACE.matcher(s).replaceAll(" ").trim();
        return s.length() > 500 ? s.substring(0, 500) : s;
    }

    public static String fingerprint(String normalizedSql) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest((normalizedSql == null ? "" : normalizedSql).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest).substring(0, 16);
        } catch (Exception e) {
            return "unknown";
        }
    }
}
