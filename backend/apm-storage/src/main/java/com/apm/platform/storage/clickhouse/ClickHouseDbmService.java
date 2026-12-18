package com.apm.platform.storage.clickhouse;

import com.apm.platform.storage.clickhouse.DbmDtos.*;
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
public class ClickHouseDbmService {

    private static final Duration MAX_RANGE = Duration.ofDays(7);
    private static final Duration DEFAULT_RANGE = Duration.ofHours(1);
    private static final DateTimeFormatter CH_TS_SEC = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneOffset.UTC);
    private static final DateTimeFormatter CH_TS_MS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS").withZone(ZoneOffset.UTC);

    private final ClickHouseProperties props;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;
    private final ClickHouseQueryExecutor queryExecutor;

    @org.springframework.beans.factory.annotation.Autowired
    public ClickHouseDbmService(
            ClickHouseProperties props,
            ObjectMapper objectMapper,
            ClickHouseQueryExecutor queryExecutor) {
        this.props = props;
        this.objectMapper = objectMapper;
        this.queryExecutor = queryExecutor;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(3))
                .executor(Executors.newFixedThreadPool(2, r -> {
                    Thread t = new Thread(r, "apm-ch-dbm-write");
                    t.setDaemon(true);
                    return t;
                }))
                .build();
    }

    public ClickHouseDbmService(ClickHouseProperties props, ObjectMapper objectMapper) {
        this(props, objectMapper, new ClickHouseQueryExecutor(props, objectMapper, (io.micrometer.core.instrument.MeterRegistry) null));
    }

    public void insertMetrics(List<DbmMetricSample> samples) {
        if (samples == null || samples.isEmpty()) return;
        StringBuilder ndjson = new StringBuilder();
        for (DbmMetricSample s : samples) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("tenant_id", s.tenantId());
            row.put("target_id", s.targetId());
            row.put("target_name", s.targetName());
            row.put("engine", s.engine());
            row.put("metric_name", s.metricName());
            row.put("bucket_1m", CH_TS_SEC.format(s.bucket1m()));
            row.put("value", s.value());
            ndjson.append(toJson(row)).append('\n');
        }
        executeInsert("INSERT INTO apm_telemetry.otel_dbm_metrics_1m FORMAT JSONEachRow", ndjson.toString());
    }

    public void insertQueries(List<DbmQuerySample> samples) {
        if (samples == null || samples.isEmpty()) return;
        StringBuilder ndjson = new StringBuilder();
        for (DbmQuerySample s : samples) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("tenant_id", s.tenantId());
            row.put("target_id", s.targetId());
            row.put("target_name", s.targetName());
            row.put("engine", s.engine());
            row.put("query_id", s.queryId());
            row.put("normalized_sql", s.normalizedSql());
            row.put("calls", s.calls());
            row.put("total_time_ms", s.totalTimeMs());
            row.put("mean_time_ms", s.meanTimeMs());
            row.put("rows_affected", s.rowsAffected());
            row.put("timestamp", CH_TS_MS.format(s.timestamp()));
            ndjson.append(toJson(row)).append('\n');
        }
        executeInsert("INSERT INTO apm_telemetry.otel_dbm_queries FORMAT JSONEachRow", ndjson.toString());
    }

    public void insertSessions(List<DbmSessionSample> samples) {
        if (samples == null || samples.isEmpty()) return;
        StringBuilder ndjson = new StringBuilder();
        for (DbmSessionSample s : samples) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("tenant_id", s.tenantId());
            row.put("target_id", s.targetId());
            row.put("target_name", s.targetName());
            row.put("engine", s.engine());
            row.put("pid", s.pid());
            row.put("username", s.username());
            row.put("state", s.state());
            row.put("wait_event", s.waitEvent());
            row.put("blocking_pid", s.blockingPid());
            row.put("duration_ms", s.durationMs());
            row.put("query_id", s.queryId());
            row.put("normalized_sql", s.normalizedSql());
            row.put("trace_id", s.traceId());
            row.put("timestamp", CH_TS_MS.format(s.timestamp()));
            ndjson.append(toJson(row)).append('\n');
        }
        executeInsert("INSERT INTO apm_telemetry.otel_dbm_sessions FORMAT JSONEachRow", ndjson.toString());
    }

    public DbmOverviewDto getOverview(UUID tenantId, String targetId, String engine, Instant from, Instant to) {
        TimeWindow w = clampWindow(from, to);
        Map<String, String> params = new LinkedHashMap<>();
        params.put("tenantId", tenantId.toString());
        params.put("targetId", targetId);
        params.put("from", w.from().toString());
        params.put("to", w.to().toString());

        String sql = "SELECT metric_name, bucket_1m, avg(value) AS val "
                + "FROM apm_telemetry.otel_dbm_metrics_1m "
                + "WHERE tenant_id = {tenantId:String} AND target_id = {targetId:String} "
                + "AND bucket_1m >= toStartOfMinute(parseDateTime64BestEffort({from:String}, 3)) "
                + "AND bucket_1m <= parseDateTime64BestEffort({to:String}, 3) "
                + "GROUP BY metric_name, bucket_1m ORDER BY bucket_1m ASC LIMIT 5000";

        Map<String, Double> latest = new LinkedHashMap<>();
        List<DbmTimeseriesPointDto> series = new ArrayList<>();
        for (JsonNode row : executeQuery(sql, params)) {
            String metric = row.path("metric_name").asText("");
            double val = round2(row.path("val").asDouble(0));
            Instant ts = parseInstant(row.path("bucket_1m").asText(null));
            latest.put(metric, val);
            series.add(new DbmTimeseriesPointDto(ts, metric, val));
        }
        return new DbmOverviewDto(targetId, engine != null ? engine : "", latest, series);
    }

    public List<DbmQuerySummaryDto> getTopQueries(UUID tenantId, String targetId, Instant from, Instant to, int limit) {
        TimeWindow w = clampWindow(from, to);
        int boundedLimit = Math.max(1, Math.min(limit, 100));
        Map<String, String> params = new LinkedHashMap<>();
        params.put("tenantId", tenantId.toString());
        params.put("targetId", targetId);
        params.put("from", w.from().toString());
        params.put("to", w.to().toString());

        String sql = "SELECT query_id, any(normalized_sql) AS sql_text, "
                + "max(calls) AS total_calls, max(total_time_ms) AS total_ms, "
                + "avg(mean_time_ms) AS mean_ms, max(rows_affected) AS total_rows, max(timestamp) AS last_seen "
                + "FROM apm_telemetry.otel_dbm_queries "
                + "WHERE tenant_id = {tenantId:String} AND target_id = {targetId:String} "
                + "AND timestamp >= parseDateTime64BestEffort({from:String}, 3) "
                + "AND timestamp <= parseDateTime64BestEffort({to:String}, 3) "
                + "GROUP BY query_id ORDER BY total_ms DESC LIMIT " + boundedLimit;

        List<DbmQuerySummaryDto> out = new ArrayList<>();
        for (JsonNode row : executeQuery(sql, params)) {
            out.add(new DbmQuerySummaryDto(
                    row.path("query_id").asText(""),
                    row.path("sql_text").asText(""),
                    row.path("total_calls").asLong(0),
                    round2(row.path("total_ms").asDouble(0)),
                    round2(row.path("mean_ms").asDouble(0)),
                    row.path("total_rows").asLong(0),
                    parseInstant(row.path("last_seen").asText(null))
            ));
        }
        return out;
    }

    public List<DbmSessionDto> getRecentSessions(UUID tenantId, String targetId, Instant from, Instant to, int limit) {
        TimeWindow w = clampWindow(from, to);
        int boundedLimit = Math.max(1, Math.min(limit, 200));
        Map<String, String> params = new LinkedHashMap<>();
        params.put("tenantId", tenantId.toString());
        params.put("targetId", targetId);
        params.put("from", w.from().toString());
        params.put("to", w.to().toString());

        String sql = "SELECT pid, username, state, wait_event, blocking_pid, duration_ms, query_id, normalized_sql, trace_id, timestamp "
                + "FROM apm_telemetry.otel_dbm_sessions "
                + "WHERE tenant_id = {tenantId:String} AND target_id = {targetId:String} "
                + "AND timestamp >= parseDateTime64BestEffort({from:String}, 3) "
                + "AND timestamp <= parseDateTime64BestEffort({to:String}, 3) "
                + "ORDER BY timestamp DESC LIMIT " + boundedLimit;

        List<DbmSessionDto> out = new ArrayList<>();
        for (JsonNode row : executeQuery(sql, params)) {
            out.add(new DbmSessionDto(
                    row.path("pid").asText(""),
                    row.path("username").asText(""),
                    row.path("state").asText(""),
                    row.path("wait_event").asText(""),
                    row.path("blocking_pid").asText(""),
                    round2(row.path("duration_ms").asDouble(0)),
                    row.path("query_id").asText(""),
                    row.path("normalized_sql").asText(""),
                    row.path("trace_id").asText(""),
                    parseInstant(row.path("timestamp").asText(null))
            ));
        }
        return out;
    }

    public List<DbmTraceSpanLinkDto> findDbTracesForQuery(
            UUID tenantId, String targetId, String queryId, String normalizedSql, Instant from, Instant to, int limit) {
        TimeWindow w = clampWindow(from, to);
        int boundedLimit = Math.max(1, Math.min(limit, 50));
        Map<String, String> params = new LinkedHashMap<>();
        params.put("tenantId", tenantId.toString());
        params.put("targetId", targetId);
        params.put("queryId", queryId != null ? queryId : "");
        params.put("from", w.from().toString());
        params.put("to", w.to().toString());

        // 1. Exact trace_id links from otel_dbm_sessions (SQLCommenter / Oracle DBMS_SESSION / driver traceparent)
        String sessionSql = "SELECT DISTINCT trace_id FROM apm_telemetry.otel_dbm_sessions "
                + "WHERE tenant_id = {tenantId:String} AND target_id = {targetId:String} "
                + "AND query_id = {queryId:String} AND trace_id != '' "
                + "AND timestamp >= parseDateTime64BestEffort({from:String}, 3) "
                + "AND timestamp <= parseDateTime64BestEffort({to:String}, 3) "
                + "LIMIT 20";
        Set<String> exactTraceIds = new LinkedHashSet<>();
        for (JsonNode row : executeQuery(sessionSql, params)) {
            String tid = row.path("trace_id").asText("");
            if (!tid.isBlank()) {
                exactTraceIds.add(tid);
            }
        }

        List<DbmTraceSpanLinkDto> out = new ArrayList<>();
        if (!exactTraceIds.isEmpty()) {
            String inClause = exactTraceIds.stream()
                    .map(t -> "'" + t.replace("'", "") + "'")
                    .reduce((a, b) -> a + "," + b)
                    .orElse("''");
            String traceSql = "SELECT TraceId, SpanId, ServiceName, SpanName, "
                    + "SpanAttributes['db.system'] AS db_system, "
                    + "SpanAttributes['db.statement'] AS db_statement, "
                    + "Duration / 1000000.0 AS duration_ms, Timestamp "
                    + "FROM apm_telemetry.otel_traces "
                    + "WHERE tenant_id = {tenantId:String} AND TraceId IN (" + inClause + ") "
                    + "ORDER BY Timestamp DESC LIMIT " + boundedLimit;
            for (JsonNode row : executeQuery(traceSql, params)) {
                out.add(new DbmTraceSpanLinkDto(
                        row.path("TraceId").asText(""),
                        row.path("SpanId").asText(""),
                        row.path("ServiceName").asText(""),
                        row.path("SpanName").asText(""),
                        row.path("db_system").asText(""),
                        row.path("db_statement").asText(""),
                        round2(row.path("duration_ms").asDouble(0)),
                        "EXACT_TRACE_ID",
                        parseInstant(row.path("Timestamp").asText(null))
                ));
            }
        }

        if (out.isEmpty() && normalizedSql != null && !normalizedSql.isBlank()) {
            String keyword = normalizedSql.trim();
            if (keyword.length() > 48) {
                keyword = keyword.substring(0, 48);
            }
            params.put("sqlPrefix", keyword);
            String fallbackSql = "SELECT TraceId, SpanId, ServiceName, SpanName, "
                    + "SpanAttributes['db.system'] AS db_system, "
                    + "SpanAttributes['db.statement'] AS db_statement, "
                    + "Duration / 1000000.0 AS duration_ms, Timestamp "
                    + "FROM apm_telemetry.otel_traces "
                    + "WHERE tenant_id = {tenantId:String} "
                    + "AND SpanAttributes['db.system'] != '' "
                    + "AND positionCaseInsensitive(SpanAttributes['db.statement'], {sqlPrefix:String}) > 0 "
                    + "AND Timestamp >= parseDateTime64BestEffort({from:String}, 3) "
                    + "AND Timestamp <= parseDateTime64BestEffort({to:String}, 3) "
                    + "ORDER BY Timestamp DESC LIMIT " + boundedLimit;
            for (JsonNode row : executeQuery(fallbackSql, params)) {
                out.add(new DbmTraceSpanLinkDto(
                        row.path("TraceId").asText(""),
                        row.path("SpanId").asText(""),
                        row.path("ServiceName").asText(""),
                        row.path("SpanName").asText(""),
                        row.path("db_system").asText(""),
                        row.path("db_statement").asText(""),
                        round2(row.path("duration_ms").asDouble(0)),
                        "TEMPORAL_DIGEST_CORRELATION",
                        parseInstant(row.path("Timestamp").asText(null))
                ));
            }
        }
        return out;
    }

    public DbmWaitEvidenceDto getDbmWaitEvidenceSummary(UUID tenantId, Instant from, Instant to) {
        TimeWindow w = clampWindow(from, to);
        Map<String, String> params = new LinkedHashMap<>();
        params.put("tenantId", tenantId.toString());
        params.put("from", w.from().toString());
        params.put("to", w.to().toString());
        String sql = "SELECT countIf(blocking_pid != '') AS blocked_cnt, "
                + "max(duration_ms) AS max_wait_ms, "
                + "anyIf(wait_event, wait_event != '') AS top_wait, "
                + "anyIf(blocking_pid, blocking_pid != '') AS sample_blocker, "
                + "anyIf(query_id, blocking_pid != '') AS sample_query "
                + "FROM apm_telemetry.otel_dbm_sessions "
                + "WHERE tenant_id = {tenantId:String} "
                + "AND timestamp >= parseDateTime64BestEffort({from:String}, 3) "
                + "AND timestamp <= parseDateTime64BestEffort({to:String}, 3)";
        List<JsonNode> rows = executeQuery(sql, params);
        if (rows.isEmpty()) {
            return new DbmWaitEvidenceDto(0, 0, "", "", "");
        }
        JsonNode r = rows.get(0);
        return new DbmWaitEvidenceDto(
                r.path("blocked_cnt").asLong(0),
                round2(r.path("max_wait_ms").asDouble(0)),
                r.path("top_wait").asText(""),
                r.path("sample_blocker").asText(""),
                r.path("sample_query").asText("")
        );
    }

    private String toJson(Map<String, Object> row) {
        try {
            return objectMapper.writeValueAsString(row);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to serialize DBM row", e);
        }
    }

    private void executeInsert(String sqlPrefix, String ndjsonBody) {
        try {
            String uri = props.httpBaseUrl() + "/?database=" + urlEncode(props.databaseName())
                    + "&query=" + urlEncode(sqlPrefix);
            HttpRequest.Builder reqBuilder = HttpRequest.newBuilder()
                    .uri(URI.create(uri))
                    .timeout(Duration.ofSeconds(10))
                    .header("Content-Type", "application/x-ndjson; charset=utf-8")
                    .POST(HttpRequest.BodyPublishers.ofString(ndjsonBody, StandardCharsets.UTF_8));
            addAuth(reqBuilder);
            HttpResponse<String> resp = httpClient.send(reqBuilder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (resp.statusCode() >= 400) {
                throw new IllegalStateException("ClickHouse DBM insert failed (" + resp.statusCode() + "): " + resp.body());
            }
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to insert DBM telemetry: " + ex.getMessage(), ex);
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
