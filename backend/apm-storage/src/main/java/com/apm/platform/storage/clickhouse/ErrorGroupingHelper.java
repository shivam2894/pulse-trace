package com.apm.platform.storage.clickhouse;

import com.apm.platform.storage.clickhouse.TelemetryDtos.StackFrameDto;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Deterministic error message normalization, stack-trace parsing, culprit identification,
 * and SHA-256 fingerprinting for OTel exception telemetry.
 */
public final class ErrorGroupingHelper {

    private static final Pattern UUID_PATTERN = Pattern.compile(
            "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");
    private static final Pattern ISO_TS_PATTERN = Pattern.compile(
            "\\d{4}-\\d{2}-\\d{2}[T ]\\d{2}:\\d{2}:\\d{2}(?:\\.\\d+)?Z?");
    private static final Pattern HEX_PATTERN = Pattern.compile("0x[0-9a-fA-F]+|\\b[0-9a-fA-F]{16,}\\b");
    private static final Pattern IP_PATTERN = Pattern.compile("\\b\\d{1,3}(?:\\.\\d{1,3}){3}\\b");
    private static final Pattern NUM_PATTERN = Pattern.compile("\\b\\d+\\b");
    private static final Pattern MULTI_SPACE = Pattern.compile("\\s+");

    private static final Pattern JAVA_FRAME_PATTERN = Pattern.compile(
            "^\\s*at\\s+(?:[\\w.]+/)?([\\w.$<>-]+)\\.([\\w$<>-]+)\\(([^)]*)\\)\\s*$");

    private static final List<String> LIBRARY_PREFIXES = List.of(
            "java.", "javax.", "jakarta.", "sun.", "jdk.", "com.sun.",
            "org.springframework.", "org.apache.", "org.hibernate.", "org.eclipse.",
            "io.netty.", "io.opentelemetry.", "io.micrometer.",
            "com.zaxxer.", "ch.qos.logback.", "com.fasterxml.",
            "reactor.", "kotlin.", "scala.");

    private ErrorGroupingHelper() {}

    public static String normalizeMessage(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        String s = UUID_PATTERN.matcher(raw).replaceAll("<uuid>");
        s = ISO_TS_PATTERN.matcher(s).replaceAll("<timestamp>");
        s = HEX_PATTERN.matcher(s).replaceAll("<hex>");
        s = IP_PATTERN.matcher(s).replaceAll("<ip>");
        s = NUM_PATTERN.matcher(s).replaceAll("<num>");
        s = MULTI_SPACE.matcher(s).replaceAll(" ").trim();
        return s.length() > 240 ? s.substring(0, 240) : s;
    }

    public record ParsedStackTrace(
            List<StackFrameDto> frames,
            String culprit,
            String culpritStatus) {}

    public static ParsedStackTrace parseStackTrace(String stacktrace) {
        if (stacktrace == null || stacktrace.isBlank()) {
            return new ParsedStackTrace(List.of(), null, "UNAVAILABLE");
        }
        String[] lines = stacktrace.split("\\r?\\n");
        List<StackFrameDto> frames = new ArrayList<>();
        String identifiedCulprit = null;
        String firstFrameDisplay = null;

        for (String line : lines) {
            Matcher m = JAVA_FRAME_PATTERN.matcher(line);
            if (!m.matches()) {
                continue;
            }
            String fullClass = m.group(1);
            String method = m.group(2);
            String location = m.group(3);

            String fileName = location;
            Integer lineNumber = null;
            int colon = location.lastIndexOf(':');
            if (colon > 0) {
                fileName = location.substring(0, colon);
                try {
                    lineNumber = Integer.parseInt(location.substring(colon + 1));
                } catch (NumberFormatException ignored) {
                    lineNumber = null;
                }
            }

            boolean isLibrary = isLibraryClass(fullClass);
            String display = simpleFrameDisplay(fullClass, method, location);
            if (firstFrameDisplay == null) {
                firstFrameDisplay = display;
            }

            boolean isCulprit = false;
            if (!isLibrary && identifiedCulprit == null) {
                identifiedCulprit = display;
                isCulprit = true;
            }

            frames.add(new StackFrameDto(
                    line.trim(),
                    fullClass,
                    method,
                    fileName,
                    lineNumber,
                    isLibrary,
                    isCulprit));
        }

        if (frames.isEmpty()) {
            return new ParsedStackTrace(List.of(), null, "UNAVAILABLE");
        }
        if (identifiedCulprit != null) {
            return new ParsedStackTrace(frames, identifiedCulprit, "IDENTIFIED");
        }
        return new ParsedStackTrace(frames, firstFrameDisplay, "INFERRED");
    }

    public static boolean isLibraryClass(String className) {
        if (className == null || className.isBlank()) {
            return true;
        }
        if (className.contains("$$SpringCGLIB$$") || className.contains("$$EnhancerBy")) {
            return true;
        }
        for (String prefix : LIBRARY_PREFIXES) {
            if (className.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    private static String simpleFrameDisplay(String fullClass, String method, String location) {
        int lastDot = fullClass.lastIndexOf('.');
        String simpleClass = lastDot >= 0 ? fullClass.substring(lastDot + 1) : fullClass;
        return simpleClass + "." + method + "(" + location + ")";
    }

    public static String computeFingerprint(
            String serviceName,
            String environment,
            String exceptionType,
            String normalizedMessage,
            String culprit) {
        String key = String.join("|",
                safe(serviceName),
                safe(environment),
                safe(exceptionType),
                safe(normalizedMessage),
                safe(culprit));
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(key.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest).substring(0, 16);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private static String safe(String val) {
        return val == null ? "" : val.trim();
    }
}
