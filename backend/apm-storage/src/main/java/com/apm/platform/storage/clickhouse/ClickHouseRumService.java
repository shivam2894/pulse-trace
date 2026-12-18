package com.apm.platform.storage.clickhouse;

import com.apm.platform.storage.clickhouse.Phase8Dtos.*;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;

@Service
public class ClickHouseRumService {

    private static final Duration MAX_RANGE = Duration.ofDays(7);
    private static final Duration DEFAULT_RANGE = Duration.ofHours(1);
    private static final int MAX_BATCH_EVENTS = 50;
    private static final int MAX_BATCH_BYTES = 262_144;
    private static final double MAX_TIMING_MS = 300_000.0;
    private static final double MAX_CLS = 100.0;
    private static final Set<String> ALLOWED_EVENT_TYPES = Set.of("web_vital", "page_load", "js_error", "api_request");
    private static final Set<String> ALLOWED_VITALS = Set.of("LCP", "INP", "CLS", "FCP", "TTFB");
    private static final Pattern TRACE_ID_PATTERN = Pattern.compile("^[a-fA-F0-9]{32}$");
    private static final Pattern SPAN_ID_PATTERN = Pattern.compile("^[a-fA-F0-9]{16}$");
    private static final DateTimeFormatter CH_TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS").withZone(ZoneOffset.UTC);

    private final ClickHouseProperties props;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;
    private final ClickHouseQueryExecutor queryExecutor;

    @org.springframework.beans.factory.annotation.Autowired
    public ClickHouseRumService(
            ClickHouseProperties props,
            ObjectMapper objectMapper,
            ClickHouseQueryExecutor queryExecutor) {
        this.props = props;
        this.objectMapper = objectMapper;
        this.queryExecutor = queryExecutor;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(3))
                .executor(Executors.newFixedThreadPool(2, r -> {
                    Thread t = new Thread(r, "apm-ch-rum-write");
                    t.setDaemon(true);
                    return t;
                }))
                .build();
    }

    public ClickHouseRumService(ClickHouseProperties props, ObjectMapper objectMapper) {
        this(props, objectMapper, new ClickHouseQueryExecutor(props, objectMapper, (io.micrometer.core.instrument.MeterRegistry) null));
    }

    public int ingestEvents(
            UUID tenantId,
            UUID applicationId,
            String authoritativeAppName,
            String defaultEnv,
            RumIngestBatchRequestDto batch) {
        if (batch == null || batch.events() == null || batch.events().isEmpty()) {
            throw new IllegalArgumentException("RUM batch must contain at least 1 event");
        }
        if (batch.events().size() > MAX_BATCH_EVENTS) {
            throw new IllegalArgumentException("RUM batch exceeds maximum of " + MAX_BATCH_EVENTS + " events");
        }
        if (authoritativeAppName == null || authoritativeAppName.isBlank()) {
            throw new IllegalArgumentException("Authoritative application identity is required");
        }

        String appName = bound(authoritativeAppName, 120, "pulsetrace-web");
        String env = bound(batch.environment(), 64, defaultEnv != null && !defaultEnv.isBlank() ? defaultEnv : "default");

        StringBuilder ndjson = new StringBuilder();
        int accepted = 0;
        for (RumIngestEventDto ev : batch.events()) {
            if (ev == null) continue;
            String eventType = ev.eventType() != null ? ev.eventType().trim().toLowerCase(Locale.ROOT) : "";
            if (!ALLOWED_EVENT_TYPES.contains(eventType)) {
                throw new IllegalArgumentException("Unsupported RUM eventType: " + eventType);
            }
            String vitalName = ev.vitalName() != null ? ev.vitalName().trim().toUpperCase(Locale.ROOT) : "";
            if (!vitalName.isEmpty() && !ALLOWED_VITALS.contains(vitalName)) {
                throw new IllegalArgumentException("Unsupported Core Web Vital name: " + vitalName);
            }

            double vitalMax = "CLS".equals(vitalName) ? MAX_CLS : MAX_TIMING_MS;
            double vitalValue = validateMetricValue(ev.vitalValue(), "vitalValue", vitalMax);
            double ttfbMs = validateMetricValue(ev.ttfbMs(), "ttfbMs", MAX_TIMING_MS);
            double fcpMs = validateMetricValue(ev.fcpMs(), "fcpMs", MAX_TIMING_MS);
            double domLoadMs = validateMetricValue(ev.domLoadMs(), "domLoadMs", MAX_TIMING_MS);

            Map<String, Object> row = new LinkedHashMap<>();
            row.put("tenant_id", tenantId.toString());
            row.put("application_id", applicationId.toString());
            row.put("app_name", appName);
            row.put("environment", env);
            row.put("timestamp", CH_TS.format(ev.timestamp() != null ? ev.timestamp() : Instant.now()));
            row.put("session_id", bound(ev.sessionId(), 64, ""));
            row.put("event_type", eventType);
            row.put("route", scrubUrlPath(ev.route(), 256, "/"));
            row.put("url_path", scrubUrlPath(ev.urlPath(), 512, "/"));
            row.put("vital_name", vitalName);
            row.put("vital_value", vitalValue);
            row.put("vital_rating", sanitizeRating(ev.vitalRating(), vitalName, vitalValue));
            row.put("ttfb_ms", ttfbMs);
            row.put("fcp_ms", fcpMs);
            row.put("dom_load_ms", domLoadMs);
            row.put("error_message", scrubSensitiveText(ev.errorMessage(), 1024));
            row.put("error_stack", scrubSensitiveText(ev.errorStack(), 4096));
            row.put("browser_name", bound(ev.browserName(), 64, "Unknown"));
            row.put("os_name", bound(ev.osName(), 64, "Unknown"));
            row.put("device_type", bound(ev.deviceType(), 32, "desktop"));
            row.put("trace_id", sanitizeTraceId(ev.traceId()));
            row.put("span_id", sanitizeSpanId(ev.spanId()));

            try {
                ndjson.append(objectMapper.writeValueAsString(row)).append('\n');
                if (ndjson.length() > MAX_BATCH_BYTES) {
                    throw new IllegalArgumentException("RUM batch exceeds maximum payload size of " + MAX_BATCH_BYTES + " bytes");
                }
                accepted++;
            } catch (IllegalArgumentException ex) {
                throw ex;
            } catch (Exception ex) {
                throw new IllegalStateException("Failed to serialize RUM event", ex);
            }
        }

        if (accepted > 0) {
            executeInsert("INSERT INTO apm_telemetry.rum_events FORMAT JSONEachRow", ndjson.toString());
        }
        return accepted;
    }

    public RumOverviewDto getOverview(UUID tenantId, String appName, String environment, Instant from, Instant to) {
        TimeWindow w = clampWindow(from, to);
        Map<String, String> params = baseParams(tenantId, appName, environment, w);
        String eventWhere = buildEventWhere(appName, environment);
        String vitalWhere = buildVitalWhere(appName, environment);

        long pageViews = 0;
        long jsErrors = 0;
        String summarySql = "SELECT "
                + "countIf(event_type = 'page_load') AS page_views, "
                + "countIf(event_type = 'js_error') AS js_errors "
                + "FROM apm_telemetry.rum_events WHERE " + eventWhere;
        for (JsonNode row : executeQuery(summarySql, params)) {
            pageViews = row.path("page_views").asLong(0);
            jsErrors = row.path("js_errors").asLong(0);
        }
        double errorRatePct = pageViews > 0 ? round2((jsErrors * 100.0) / pageViews) : 0.0;

        String vitalsSql = "SELECT vital_name, "
                + "quantileMerge(0.75)(p75_state) AS p75_val, "
                + "avgMerge(avg_state) AS avg_val, "
                + "sum(sample_count) AS samples, "
                + "sum(good_count) AS good_cnt, "
                + "sum(poor_count) AS poor_cnt "
                + "FROM apm_telemetry.rum_vitals_1m WHERE " + vitalWhere + " "
                + "GROUP BY vital_name ORDER BY vital_name ASC";
        List<RumVitalSummaryDto> vitals = new ArrayList<>();
        for (JsonNode row : executeQuery(vitalsSql, params)) {
            String vName = row.path("vital_name").asText("");
            double p75 = round2(row.path("p75_val").asDouble(0));
            double avg = round2(row.path("avg_val").asDouble(0));
            long samples = row.path("samples").asLong(0);
            long good = row.path("good_cnt").asLong(0);
            long poor = row.path("poor_cnt").asLong(0);
            vitals.add(new RumVitalSummaryDto(
                    vName, p75, avg, samples,
                    samples > 0 ? round2((good * 100.0) / samples) : 0.0,
                    samples > 0 ? round2((poor * 100.0) / samples) : 0.0,
                    rateVital(vName, p75)
            ));
        }

        String tsSql = "SELECT toStartOfMinute(timestamp) AS bucket, "
                + "countIf(event_type = 'page_load') AS pv, "
                + "countIf(event_type = 'js_error') AS errs, "
                + "ifNull(quantileIf(0.75)(vital_value, event_type = 'web_vital' AND vital_name = 'LCP'), 0) AS lcp_p75, "
                + "ifNull(quantileIf(0.75)(vital_value, event_type = 'web_vital' AND vital_name = 'INP'), 0) AS inp_p75, "
                + "ifNull(quantileIf(0.75)(vital_value, event_type = 'web_vital' AND vital_name = 'CLS'), 0) AS cls_p75 "
                + "FROM apm_telemetry.rum_events WHERE " + eventWhere + " "
                + "GROUP BY bucket ORDER BY bucket ASC LIMIT 500";
        List<RumTimeseriesPointDto> timeseries = new ArrayList<>();
        for (JsonNode row : executeQuery(tsSql, params)) {
            timeseries.add(new RumTimeseriesPointDto(
                    parseInstant(row.path("bucket").asText(null)),
                    row.path("pv").asLong(0),
                    row.path("errs").asLong(0),
                    round2(row.path("lcp_p75").asDouble(0)),
                    round2(row.path("inp_p75").asDouble(0)),
                    round3(row.path("cls_p75").asDouble(0))
            ));
        }

        List<RumBreakdownDto> browsers = queryBreakdown("browser_name", eventWhere, params);
        List<RumBreakdownDto> devices = queryBreakdown("device_type", eventWhere, params);

        return new RumOverviewDto(
                appName != null ? appName : "",
                environment != null ? environment : "",
                pageViews,
                jsErrors,
                errorRatePct,
                vitals,
                timeseries,
                browsers,
                devices
        );
    }

    public List<RumRoutePerformanceDto> getRoutes(UUID tenantId, String appName, String environment, Instant from, Instant to, int limit) {
        TimeWindow w = clampWindow(from, to);
        Map<String, String> params = baseParams(tenantId, appName, environment, w);
        params.put("limitVal", String.valueOf(Math.min(100, Math.max(1, limit <= 0 ? 30 : limit))));
        String eventWhere = buildEventWhere(appName, environment);

        String sql = "SELECT route, "
                + "countIf(event_type = 'page_load') AS pv, "
                + "ifNull(quantileIf(0.75)(vital_value, event_type = 'web_vital' AND vital_name = 'LCP'), 0) AS lcp_p75, "
                + "ifNull(quantileIf(0.75)(vital_value, event_type = 'web_vital' AND vital_name = 'INP'), 0) AS inp_p75, "
                + "ifNull(quantileIf(0.75)(vital_value, event_type = 'web_vital' AND vital_name = 'CLS'), 0) AS cls_p75, "
                + "ifNull(avgIf(ttfb_ms, event_type = 'page_load' AND ttfb_ms > 0), 0) AS ttfb_avg, "
                + "countIf(event_type = 'js_error') AS errs "
                + "FROM apm_telemetry.rum_events WHERE " + eventWhere + " "
                + "GROUP BY route ORDER BY pv DESC, errs DESC LIMIT {limitVal:UInt32}";

        List<RumRoutePerformanceDto> routes = new ArrayList<>();
        for (JsonNode row : executeQuery(sql, params)) {
            routes.add(new RumRoutePerformanceDto(
                    row.path("route").asText("/"),
                    row.path("pv").asLong(0),
                    round2(row.path("lcp_p75").asDouble(0)),
                    round2(row.path("inp_p75").asDouble(0)),
                    round3(row.path("cls_p75").asDouble(0)),
                    round2(row.path("ttfb_avg").asDouble(0)),
                    row.path("errs").asLong(0)
            ));
        }
        return routes;
    }

    public List<RumErrorSummaryDto> getErrors(UUID tenantId, String appName, String environment, Instant from, Instant to, int limit) {
        TimeWindow w = clampWindow(from, to);
        Map<String, String> params = baseParams(tenantId, appName, environment, w);
        params.put("limitVal", String.valueOf(Math.min(100, Math.max(1, limit <= 0 ? 50 : limit))));
        String eventWhere = buildEventWhere(appName, environment);

        String sql = "SELECT error_message, any(route) AS route, any(browser_name) AS browser_name, "
                + "count() AS occurrences, max(timestamp) AS last_seen, anyIf(trace_id, trace_id != '') AS sample_trace_id "
                + "FROM apm_telemetry.rum_events "
                + "WHERE " + eventWhere + " AND event_type = 'js_error' AND error_message != '' "
                + "GROUP BY error_message ORDER BY occurrences DESC, last_seen DESC LIMIT {limitVal:UInt32}";

        List<RumErrorSummaryDto> errors = new ArrayList<>();
        for (JsonNode row : executeQuery(sql, params)) {
            errors.add(new RumErrorSummaryDto(
                    row.path("error_message").asText(""),
                    row.path("route").asText("/"),
                    row.path("browser_name").asText("Unknown"),
                    row.path("occurrences").asLong(0),
                    parseInstant(row.path("last_seen").asText(null)),
                    row.path("sample_trace_id").asText("")
            ));
        }
        return errors;
    }

    private List<RumBreakdownDto> queryBreakdown(String col, String eventWhere, Map<String, String> params) {
        String sql = "SELECT " + col + " AS name, count() AS cnt "
                + "FROM apm_telemetry.rum_events WHERE " + eventWhere + " "
                + "GROUP BY name ORDER BY cnt DESC LIMIT 10";
        List<JsonNode> rows = executeQuery(sql, params);
        long total = rows.stream().mapToLong(r -> r.path("cnt").asLong(0)).sum();
        List<RumBreakdownDto> result = new ArrayList<>();
        for (JsonNode r : rows) {
            long cnt = r.path("cnt").asLong(0);
            result.add(new RumBreakdownDto(r.path("name").asText("Unknown"), cnt, total > 0 ? round2((cnt * 100.0) / total) : 0.0));
        }
        return result;
    }

    private Map<String, String> baseParams(UUID tenantId, String appName, String environment, TimeWindow w) {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("tenantId", tenantId.toString());
        params.put("from", w.from().toString());
        params.put("to", w.to().toString());
        if (appName != null && !appName.isBlank()) params.put("appName", appName.trim());
        if (environment != null && !environment.isBlank()) params.put("environment", environment.trim());
        return params;
    }

    private String buildEventWhere(String appName, String environment) {
        StringBuilder sb = new StringBuilder("tenant_id = toUUID({tenantId:String}) "
                + "AND timestamp >= parseDateTime64BestEffort({from:String}, 3) "
                + "AND timestamp <= parseDateTime64BestEffort({to:String}, 3)");
        if (appName != null && !appName.isBlank()) sb.append(" AND app_name = {appName:String}");
        if (environment != null && !environment.isBlank()) sb.append(" AND environment = {environment:String}");
        return sb.toString();
    }

    private String buildVitalWhere(String appName, String environment) {
        StringBuilder sb = new StringBuilder("tenant_id = {tenantId:String} "
                + "AND bucket_1m >= toStartOfMinute(parseDateTime64BestEffort({from:String}, 3)) "
                + "AND bucket_1m <= parseDateTime64BestEffort({to:String}, 3)");
        if (appName != null && !appName.isBlank()) sb.append(" AND app_name = {appName:String}");
        if (environment != null && !environment.isBlank()) sb.append(" AND environment = {environment:String}");
        return sb.toString();
    }

    private void executeInsert(String sql, String body) {
        try {
            String uri = props.httpBaseUrl() + "/?database=" + urlEncode(props.databaseName()) + "&query=" + urlEncode(sql);
            HttpRequest.Builder reqBuilder = HttpRequest.newBuilder()
                    .uri(URI.create(uri))
                    .timeout(Duration.ofSeconds(10))
                    .header("Content-Type", "application/x-ndjson; charset=utf-8")
                    .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
            if (props.getUsername() != null && !props.getUsername().isBlank()) {
                String auth = Base64.getEncoder().encodeToString(
                        (props.getUsername() + ":" + (props.getPassword() != null ? props.getPassword() : "")).getBytes(StandardCharsets.UTF_8));
                reqBuilder.header("Authorization", "Basic " + auth);
            }
            HttpResponse<String> resp = httpClient.send(reqBuilder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (resp.statusCode() >= 400) {
                throw new IllegalStateException("ClickHouse RUM insert failed (" + resp.statusCode() + "): " + resp.body());
            }
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to insert RUM events: " + ex.getMessage(), ex);
        }
    }

    private List<JsonNode> executeQuery(String sql, Map<String, String> params) {
        JsonNode data = queryExecutor.executeJson(params != null ? params.get("tenantId") : null, sql, params);
        List<JsonNode> rows = new ArrayList<>();
        if (data != null && data.isArray()) {
            data.forEach(rows::add);
        }
        return rows;
    }

    private static String scrubUrlPath(String raw, int maxLen, String fallback) {
        if (raw == null || raw.isBlank()) return fallback;
        String clean = raw.trim();
        int qIdx = clean.indexOf('?');
        if (qIdx >= 0) clean = clean.substring(0, qIdx);
        int hIdx = clean.indexOf('#');
        if (hIdx >= 0) clean = clean.substring(0, hIdx);
        return clean.length() > maxLen ? clean.substring(0, maxLen) : clean;
    }

    private static String scrubSensitiveText(String raw, int maxLen) {
        if (raw == null || raw.isBlank()) return "";
        String clean = raw
                .replaceAll("(?i)bearer\\s+[a-z0-9._~+/=-]+", "[REDACTED_TOKEN]")
                .replaceAll("eyJ[A-Za-z0-9_-]{8,}\\.[A-Za-z0-9_-]{8,}\\.[A-Za-z0-9_-]{8,}", "[REDACTED_JWT]")
                .replaceAll("[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+\\.[a-zA-Z]{2,}", "[REDACTED_EMAIL]")
                .replaceAll("(?i)(password|passwd|pwd|secret|token|api[_-]?key|access[_-]?token|authorization|session[_-]?id)\\s*[=:]\\s*[^\\s&;,\"']+", "$1=[REDACTED]");
        return clean.length() > maxLen ? clean.substring(0, maxLen) : clean;
    }

    private static String bound(String raw, int maxLen, String fallback) {
        if (raw == null || raw.isBlank()) return fallback;
        String t = raw.trim();
        return t.length() > maxLen ? t.substring(0, maxLen) : t;
    }

    private static double validateMetricValue(Double val, String fieldName, double maxAllowed) {
        if (val == null) return 0.0;
        if (val.isNaN() || val.isInfinite() || val < 0 || val > maxAllowed) {
            throw new IllegalArgumentException(fieldName + " must be between 0 and " + maxAllowed);
        }
        return val;
    }

    private static String sanitizeRating(String rating, String vitalName, double value) {
        if (rating != null && Set.of("good", "needs-improvement", "poor").contains(rating.toLowerCase(Locale.ROOT))) {
            return rating.toLowerCase(Locale.ROOT);
        }
        return rateVital(vitalName, value);
    }

    public static String rateVital(String vitalName, double value) {
        return switch (vitalName) {
            case "LCP" -> value <= 2500.0 ? "good" : (value <= 4000.0 ? "needs-improvement" : "poor");
            case "INP" -> value <= 200.0 ? "good" : (value <= 500.0 ? "needs-improvement" : "poor");
            case "CLS" -> value <= 0.1 ? "good" : (value <= 0.25 ? "needs-improvement" : "poor");
            case "FCP" -> value <= 1800.0 ? "good" : (value <= 3000.0 ? "needs-improvement" : "poor");
            case "TTFB" -> value <= 800.0 ? "good" : (value <= 1800.0 ? "needs-improvement" : "poor");
            default -> "good";
        };
    }

    private static String sanitizeTraceId(String traceId) {
        if (traceId == null) return "";
        String t = traceId.trim().toLowerCase(Locale.ROOT);
        return TRACE_ID_PATTERN.matcher(t).matches() ? t : "";
    }

    private static String sanitizeSpanId(String spanId) {
        if (spanId == null) return "";
        String s = spanId.trim().toLowerCase(Locale.ROOT);
        return SPAN_ID_PATTERN.matcher(s).matches() ? s : "";
    }

    private TimeWindow clampWindow(Instant from, Instant to) {
        Instant resolvedTo = to != null ? to : Instant.now();
        Instant resolvedFrom = from != null ? from : resolvedTo.minus(DEFAULT_RANGE);
        if (resolvedFrom.isAfter(resolvedTo)) resolvedFrom = resolvedTo.minus(DEFAULT_RANGE);
        if (Duration.between(resolvedFrom, resolvedTo).compareTo(MAX_RANGE) > 0) resolvedFrom = resolvedTo.minus(MAX_RANGE);
        return new TimeWindow(resolvedFrom, resolvedTo);
    }

    private static String urlEncode(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    private static Instant parseInstant(String val) {
        if (val == null || val.isBlank()) return Instant.now();
        try {
            return Instant.parse(val.contains("T") ? val : val.replace(" ", "T") + "Z");
        } catch (Exception e) {
            return Instant.now();
        }
    }

    private static double round2(double val) {
        return Math.round(val * 100.0) / 100.0;
    }

    private static double round3(double val) {
        return Math.round(val * 1000.0) / 1000.0;
    }

    private record TimeWindow(Instant from, Instant to) {
    }
}
