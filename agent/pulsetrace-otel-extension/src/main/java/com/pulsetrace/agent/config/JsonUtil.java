package com.pulsetrace.agent.config;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Minimal zero-dependency JSON helpers for agent control-plane payloads.
 */
public final class JsonUtil {

    private JsonUtil() {
    }

    public static String escapeJson(String value) {
        if (value == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(value.length() + 8);
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"':
                    sb.append("\\\"");
                    break;
                case '\\':
                    sb.append("\\\\");
                    break;
                case '\b':
                    sb.append("\\b");
                    break;
                case '\f':
                    sb.append("\\f");
                    break;
                case '\n':
                    sb.append("\\n");
                    break;
                case '\r':
                    sb.append("\\r");
                    break;
                case '\t':
                    sb.append("\\t");
                    break;
                default:
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
            }
        }
        return sb.toString();
    }

    public static String extractString(String json, String key) {
        if (json == null || key == null) {
            return null;
        }
        int idx = findKeyValueStart(json, key);
        if (idx < 0 || idx >= json.length()) {
            return null;
        }
        if (json.charAt(idx) != '"') {
            return null;
        }
        return readQuotedString(json, idx).value;
    }

    public static Double extractDouble(String json, String key) {
        String raw = extractPrimitive(json, key);
        if (raw == null || raw.equals("null")) {
            return null;
        }
        try {
            return Double.parseDouble(raw);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    public static Long extractLong(String json, String key) {
        String raw = extractPrimitive(json, key);
        if (raw == null || raw.equals("null")) {
            return null;
        }
        try {
            return Long.parseLong(raw);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    public static Boolean extractBoolean(String json, String key) {
        String raw = extractPrimitive(json, key);
        if ("true".equalsIgnoreCase(raw)) {
            return Boolean.TRUE;
        }
        if ("false".equalsIgnoreCase(raw)) {
            return Boolean.FALSE;
        }
        return null;
    }

    public static List<String> extractStringArray(String json, String key) {
        if (json == null || key == null) {
            return Collections.emptyList();
        }
        int idx = findKeyValueStart(json, key);
        if (idx < 0 || idx >= json.length() || json.charAt(idx) != '[') {
            return Collections.emptyList();
        }
        List<String> result = new ArrayList<>();
        int i = idx + 1;
        while (i < json.length()) {
            i = skipWhitespace(json, i);
            if (i >= json.length()) {
                break;
            }
            char c = json.charAt(i);
            if (c == ']') {
                break;
            }
            if (c == ',') {
                i++;
                continue;
            }
            if (c == '"') {
                ParsedString parsed = readQuotedString(json, i);
                result.add(parsed.value);
                i = parsed.nextIndex;
            } else {
                i++;
            }
        }
        return Collections.unmodifiableList(result);
    }

    private static String extractPrimitive(String json, String key) {
        if (json == null || key == null) {
            return null;
        }
        int idx = findKeyValueStart(json, key);
        if (idx < 0 || idx >= json.length()) {
            return null;
        }
        int end = idx;
        while (end < json.length()) {
            char c = json.charAt(end);
            if (c == ',' || c == '}' || c == ']' || Character.isWhitespace(c)) {
                break;
            }
            end++;
        }
        return json.substring(idx, end).trim();
    }

    private static int findKeyValueStart(String json, String key) {
        String pattern = "\"" + key + "\"";
        int searchFrom = 0;
        while (searchFrom < json.length()) {
            int keyPos = json.indexOf(pattern, searchFrom);
            if (keyPos < 0) {
                return -1;
            }
            int afterKey = skipWhitespace(json, keyPos + pattern.length());
            if (afterKey < json.length() && json.charAt(afterKey) == ':') {
                return skipWhitespace(json, afterKey + 1);
            }
            searchFrom = keyPos + pattern.length();
        }
        return -1;
    }

    private static int skipWhitespace(String s, int idx) {
        while (idx < s.length() && Character.isWhitespace(s.charAt(idx))) {
            idx++;
        }
        return idx;
    }

    private static ParsedString readQuotedString(String s, int openQuoteIdx) {
        StringBuilder sb = new StringBuilder();
        int i = openQuoteIdx + 1;
        while (i < s.length()) {
            char c = s.charAt(i);
            if (c == '\\' && i + 1 < s.length()) {
                char next = s.charAt(i + 1);
                switch (next) {
                    case '"': sb.append('"'); i += 2; break;
                    case '\\': sb.append('\\'); i += 2; break;
                    case '/': sb.append('/'); i += 2; break;
                    case 'b': sb.append('\b'); i += 2; break;
                    case 'f': sb.append('\f'); i += 2; break;
                    case 'n': sb.append('\n'); i += 2; break;
                    case 'r': sb.append('\r'); i += 2; break;
                    case 't': sb.append('\t'); i += 2; break;
                    case 'u':
                        if (i + 5 < s.length()) {
                            String hex = s.substring(i + 2, i + 6);
                            try {
                                sb.append((char) Integer.parseInt(hex, 16));
                                i += 6;
                            } catch (NumberFormatException e) {
                                sb.append("\\u");
                                i += 2;
                            }
                        } else {
                            sb.append("\\u");
                            i += 2;
                        }
                        break;
                    default:
                        sb.append(next);
                        i += 2;
                }
            } else if (c == '"') {
                return new ParsedString(sb.toString(), i + 1);
            } else {
                sb.append(c);
                i++;
            }
        }
        return new ParsedString(sb.toString(), s.length());
    }

    private static final class ParsedString {
        final String value;
        final int nextIndex;

        ParsedString(String value, int nextIndex) {
            this.value = value;
            this.nextIndex = nextIndex;
        }
    }
}
