package com.apm.platform.storage.clickhouse;

import com.apm.platform.storage.clickhouse.SyntheticDtos.*;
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

@Service
public class ClickHouseSyntheticService {

    private static final Duration MAX_RANGE = Duration.ofDays(30);
    private static final Duration DEFAULT_RANGE = Duration.ofHours(24);
    private static final DateTimeFormatter CH_TS_MS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS").withZone(ZoneOffset.UTC);

    private final ClickHouseProperties props;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;
    private final ClickHouseQueryExecutor queryExecutor;

    @org.springframework.beans.factory.annotation.Autowired
    public ClickHouseSyntheticService(
            ClickHouseProperties props,
            ObjectMapper objectMapper,
            ClickHouseQueryExecutor queryExecutor) {
        this.props = props;
        this.objectMapper = objectMapper;
        this.queryExecutor = queryExecutor;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(3))
                .executor(Executors.newFixedThreadPool(2, r -> {
                    Thread t = new Thread(r, "apm-ch-synth-write");
                    t.setDaemon(true);
                    return t;
                }))
                .build();
    }

    public ClickHouseSyntheticService(ClickHouseProperties props, ObjectMapper objectMapper) {
        this(props, objectMapper, new ClickHouseQueryExecutor(props, objectMapper, (io.micrometer.core.instrument.MeterRegistry) null));
    }

    public void recordRun(SyntheticRunRecord run) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("tenant_id", run.tenantId());
        row.put("monitor_id", run.monitorId());
        row.put("monitor_name", run.monitorName());
        row.put("monitor_type", run.monitorType());
        row.put("target_url", run.targetUrl());
        row.put("run_id", run.runId());
        row.put("status", run.status());
        row.put("failure_category", run.failureCategory());
        row.put("latency_ms", run.latencyMs());
        row.put("http_status", run.httpStatus());
        row.put("step_diagnostics", run.stepDiagnostics());
        row.put("console_errors", run.consoleErrors());
        row.put("trace_id", run.traceId());
        row.put("timestamp", CH_TS_MS.format(run.timestamp()));
        try {
            String ndjson = objectMapper.writeValueAsString(row) + "\n";
            String uri = props.httpBaseUrl() + "/?database=" + urlEncode(props.databaseName())
                    + "&query=" + urlEncode("INSERT INTO apm_telemetry.synthetic_runs FORMAT JSONEachRow");
            HttpRequest.Builder reqBuilder = HttpRequest.newBuilder()
                    .uri(URI.create(uri))
                    .timeout(Duration.ofSeconds(10))
                    .header("Content-Type", "application/x-ndjson; charset=utf-8")
                    .POST(HttpRequest.BodyPublishers.ofString(ndjson, StandardCharsets.UTF_8));
            addAuth(reqBuilder);
            HttpResponse<String> resp = httpClient.send(reqBuilder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (resp.statusCode() >= 400) {
                throw new IllegalStateException("ClickHouse synthetic insert failed (" + resp.statusCode() + "): " + resp.body());
            }
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to insert synthetic run: " + ex.getMessage(), ex);
        }
    }

    public SyntheticMonitorStatsDto getMonitorStats(UUID tenantId, String monitorId, Instant from, Instant to, int limit) {
        TimeWindow w = clampWindow(from, to);
        int boundedLimit = Math.max(1, Math.min(limit, 100));
        Map<String, String> params = new LinkedHashMap<>();
        params.put("tenantId", tenantId.toString());
        params.put("monitorId", monitorId);
        params.put("from", w.from().toString());
        params.put("to", w.to().toString());

        String summarySql = "SELECT count() AS total, "
                + "countIf(status = 'PASS') AS passed, "
                + "countIf(status != 'PASS') AS failed, "
                + "ifNull(quantileIf(0.95)(latency_ms, latency_ms > 0), 0) AS p95_ms "
                + "FROM apm_telemetry.synthetic_runs "
                + "WHERE tenant_id = {tenantId:String} AND monitor_id = {monitorId:String} "
                + "AND timestamp >= parseDateTime64BestEffort({from:String}, 3) "
                + "AND timestamp <= parseDateTime64BestEffort({to:String}, 3)";

        long total = 0, passed = 0, failed = 0;
        Double p95 = null;
        for (JsonNode row : executeQuery(summarySql, params)) {
            total = row.path("total").asLong(0);
            passed = row.path("passed").asLong(0);
            failed = row.path("failed").asLong(0);
            if (total > 0) {
                p95 = round2(row.path("p95_ms").asDouble(0));
            }
        }
        Double uptimePct = total > 0 ? round2((passed * 100.0) / total) : null;

        String runsSql = "SELECT run_id, monitor_id, monitor_name, monitor_type, target_url, status, "
                + "failure_category, latency_ms, http_status, step_diagnostics, console_errors, trace_id, timestamp "
                + "FROM apm_telemetry.synthetic_runs "
                + "WHERE tenant_id = {tenantId:String} AND monitor_id = {monitorId:String} "
                + "AND timestamp >= parseDateTime64BestEffort({from:String}, 3) "
                + "AND timestamp <= parseDateTime64BestEffort({to:String}, 3) "
                + "ORDER BY timestamp DESC LIMIT " + boundedLimit;

        List<SyntheticRunDto> runs = new ArrayList<>();
        for (JsonNode row : executeQuery(runsSql, params)) {
            runs.add(new SyntheticRunDto(
                    row.path("run_id").asText(""),
                    row.path("monitor_id").asText(""),
                    row.path("monitor_name").asText(""),
                    row.path("monitor_type").asText(""),
                    row.path("target_url").asText(""),
                    row.path("status").asText(""),
                    row.path("failure_category").asText(""),
                    round2(row.path("latency_ms").asDouble(0)),
                    row.path("http_status").asInt(0),
                    row.path("step_diagnostics").asText("[]"),
                    row.path("console_errors").asText("[]"),
                    row.path("trace_id").asText(""),
                    parseInstant(row.path("timestamp").asText(null))
            ));
        }

        return new SyntheticMonitorStatsDto(monitorId, total, passed, failed, uptimePct, p95, runs);
    }

    private List<JsonNode> executeQuery(String sql, Map<String, String> params) {
        JsonNode data = queryExecutor.executeJson(params != null ? params.get("tenantId") : null, sql, params);
        List<JsonNode> rows = new ArrayList<>();
        if (data != null && data.isArray()) {
            data.forEach(rows::add);
        }
        return rows;
    }

    private void addAuth(HttpRequest.Builder reqBuilder) {
        if (props.getUsername() != null && !props.getUsername().isBlank()) {
            String auth = Base64.getEncoder().encodeToString(
                    (props.getUsername() + ":" + (props.getPassword() != null ? props.getPassword() : "")).getBytes(StandardCharsets.UTF_8));
            reqBuilder.header("Authorization", "Basic " + auth);
        }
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

    private record TimeWindow(Instant from, Instant to) {
    }
}
