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
import java.util.*;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;

@Service
public class ClickHouseLogQueryService {

    private static final Pattern TRACE_ID_PATTERN = Pattern.compile("^[a-fA-F0-9]{32}$");
    private static final Pattern SPAN_ID_PATTERN = Pattern.compile("^[a-fA-F0-9]{16}$");
    private static final Duration MAX_RANGE = Duration.ofDays(7);
    private static final Duration DEFAULT_RANGE = Duration.ofHours(1);
    private static final int MAX_LIMIT = 200;

    private final ClickHouseProperties props;
    private final ClickHouseQueryExecutor queryExecutor;

    @org.springframework.beans.factory.annotation.Autowired
    public ClickHouseLogQueryService(ClickHouseProperties props, ClickHouseQueryExecutor queryExecutor) {
        this.props = props;
        this.queryExecutor = queryExecutor;
    }

    public ClickHouseLogQueryService(ClickHouseProperties props, ObjectMapper objectMapper) {
        this(props, new ClickHouseQueryExecutor(props, objectMapper, (io.micrometer.core.instrument.MeterRegistry) null));
    }

    public LogSearchResponseDto searchLogs(
            UUID tenantId,
            String service,
            String environment,
            String severity,
            String search,
            String traceId,
            String spanId,
            String hostName,
            String attrKey,
            String attrValue,
            Instant from,
            Instant to,
            int limit,
            int offset) {
        TimeWindow w = clampWindow(from, to);
        int safeLimit = Math.min(MAX_LIMIT, Math.max(1, limit <= 0 ? 50 : limit));
        int safeOffset = Math.max(0, offset);

        Map<String, String> params = new LinkedHashMap<>();
        String where = buildWhereClause(tenantId, service, environment, severity, search, traceId, spanId, hostName, attrKey, attrValue, w, params);

        String countSql = "SELECT toInt64(count()) AS total FROM apm_telemetry.otel_logs WHERE " + where;
        long total = 0;
        for (JsonNode row : executeQuery(countSql, params)) {
            total = row.path("total").asLong(0);
        }

        params.put("limitVal", String.valueOf(safeLimit));
        params.put("offsetVal", String.valueOf(safeOffset));
        String sql = "SELECT Timestamp, TraceId, SpanId, "
                + "if(empty(SeverityText), 'INFO', upper(SeverityText)) AS severity_text, "
                + "SeverityNumber, ServiceName, "
                + "if(empty(ResourceAttributes['deployment.environment.name']), 'default', ResourceAttributes['deployment.environment.name']) AS environment, "
                + "ResourceAttributes['host.name'] AS host_name, "
                + "ResourceAttributes['container.name'] AS container_name, "
                + "Body, ResourceAttributes, LogAttributes "
                + "FROM apm_telemetry.otel_logs "
                + "WHERE " + where + " "
                + "ORDER BY Timestamp DESC "
                + "LIMIT {limitVal:UInt32} OFFSET {offsetVal:UInt32}";

        List<LogRecordDto> logs = new ArrayList<>();
        for (JsonNode row : executeQuery(sql, params)) {
            logs.add(toLogRecord(row));
        }

        int nextOffset = safeOffset + logs.size();
        boolean hasMore = nextOffset < total;
        return new LogSearchResponseDto(logs, total, nextOffset, hasMore);
    }

    public List<LogHistogramBucketDto> getLogHistogram(
            UUID tenantId,
            String service,
            String environment,
            String severity,
            String search,
            Instant from,
            Instant to) {
        TimeWindow w = clampWindow(from, to);
        Map<String, String> params = new LinkedHashMap<>();
        params.put("tenantId", tenantId.toString());
        params.put("from", w.from().toString());
        params.put("to", w.to().toString());

        StringBuilder where = new StringBuilder(
                "tenant_id = {tenantId:String} "
                        + "AND bucket_1m >= toStartOfMinute(parseDateTime64BestEffort({from:String}, 3)) "
                        + "AND bucket_1m <= parseDateTime64BestEffort({to:String}, 3)");
        if (service != null && !service.isBlank()) {
            params.put("service", service.trim());
            where.append(" AND service_name = {service:String}");
        }
        if (environment != null && !environment.isBlank()) {
            params.put("environment", environment.trim());
            where.append(" AND environment = {environment:String}");
        }
        if (severity != null && !severity.isBlank()) {
            params.put("severity", severity.trim().toUpperCase(Locale.ROOT));
            where.append(" AND severity_text = {severity:String}");
        }

        String sql = "SELECT bucket_1m, "
                + "sumIf(log_count, severity_text = 'TRACE') AS trace_cnt, "
                + "sumIf(log_count, severity_text = 'DEBUG') AS debug_cnt, "
                + "sumIf(log_count, severity_text IN ('INFO', '')) AS info_cnt, "
                + "sumIf(log_count, severity_text IN ('WARN', 'WARNING')) AS warn_cnt, "
                + "sumIf(log_count, severity_text = 'ERROR') AS error_cnt, "
                + "sumIf(log_count, severity_text = 'FATAL') AS fatal_cnt "
                + "FROM apm_telemetry.otel_logs_volume_1m "
                + "WHERE " + where + " "
                + "GROUP BY bucket_1m ORDER BY bucket_1m ASC LIMIT 1000";

        List<LogHistogramBucketDto> buckets = new ArrayList<>();
        for (JsonNode row : executeQuery(sql, params)) {
            buckets.add(new LogHistogramBucketDto(
                    parseInstant(row.path("bucket_1m").asText(null)),
                    row.path("trace_cnt").asLong(0),
                    row.path("debug_cnt").asLong(0),
                    row.path("info_cnt").asLong(0),
                    row.path("warn_cnt").asLong(0),
                    row.path("error_cnt").asLong(0),
                    row.path("fatal_cnt").asLong(0)
            ));
        }
        return buckets;
    }

    public List<LogRecordDto> getLogsForTrace(UUID tenantId, String traceId, int limit) {
        if (traceId == null || !TRACE_ID_PATTERN.matcher(traceId.trim()).matches()) {
            throw new IllegalArgumentException("traceId must be a 32-character hex W3C trace ID");
        }
        int safeLimit = Math.min(MAX_LIMIT, Math.max(1, limit <= 0 ? 100 : limit));
        Map<String, String> params = new LinkedHashMap<>();
        params.put("tenantId", tenantId.toString());
        params.put("traceId", traceId.trim().toLowerCase(Locale.ROOT));
        params.put("limitVal", String.valueOf(safeLimit));

        String sql = "SELECT Timestamp, TraceId, SpanId, "
                + "if(empty(SeverityText), 'INFO', upper(SeverityText)) AS severity_text, "
                + "SeverityNumber, ServiceName, "
                + "if(empty(ResourceAttributes['deployment.environment.name']), 'default', ResourceAttributes['deployment.environment.name']) AS environment, "
                + "ResourceAttributes['host.name'] AS host_name, "
                + "ResourceAttributes['container.name'] AS container_name, "
                + "Body, ResourceAttributes, LogAttributes "
                + "FROM apm_telemetry.otel_logs "
                + "WHERE ResourceAttributes['pulsetrace.tenant.id'] = {tenantId:String} "
                + "AND lower(TraceId) = {traceId:String} "
                + "ORDER BY Timestamp ASC "
                + "LIMIT {limitVal:UInt32}";

        List<LogRecordDto> logs = new ArrayList<>();
        for (JsonNode row : executeQuery(sql, params)) {
            logs.add(toLogRecord(row));
        }
        return logs;
    }

    private String buildWhereClause(
            UUID tenantId,
            String service,
            String environment,
            String severity,
            String search,
            String traceId,
            String spanId,
            String hostName,
            String attrKey,
            String attrValue,
            TimeWindow w,
            Map<String, String> params) {
        params.put("tenantId", tenantId.toString());
        params.put("from", w.from().toString());
        params.put("to", w.to().toString());

        StringBuilder where = new StringBuilder(
                "ResourceAttributes['pulsetrace.tenant.id'] = {tenantId:String} "
                        + "AND Timestamp >= parseDateTime64BestEffort({from:String}, 9) "
                        + "AND Timestamp <= parseDateTime64BestEffort({to:String}, 9)");

        if (service != null && !service.isBlank()) {
            params.put("service", service.trim());
            where.append(" AND ServiceName = {service:String}");
        }
        if (environment != null && !environment.isBlank()) {
            params.put("environment", environment.trim());
            where.append(" AND ResourceAttributes['deployment.environment.name'] = {environment:String}");
        }
        if (severity != null && !severity.isBlank()) {
            params.put("severity", severity.trim().toUpperCase(Locale.ROOT));
            where.append(" AND upper(SeverityText) = {severity:String}");
        }
        if (traceId != null && !traceId.isBlank()) {
            String cleanTrace = traceId.trim();
            if (!TRACE_ID_PATTERN.matcher(cleanTrace).matches()) {
                throw new IllegalArgumentException("Invalid traceId filter; expected 32-char hex string");
            }
            params.put("traceId", cleanTrace.toLowerCase(Locale.ROOT));
            where.append(" AND lower(TraceId) = {traceId:String}");
        }
        if (spanId != null && !spanId.isBlank()) {
            String cleanSpan = spanId.trim();
            if (!SPAN_ID_PATTERN.matcher(cleanSpan).matches()) {
                throw new IllegalArgumentException("Invalid spanId filter; expected 16-char hex string");
            }
            params.put("spanId", cleanSpan.toLowerCase(Locale.ROOT));
            where.append(" AND lower(SpanId) = {spanId:String}");
        }
        if (hostName != null && !hostName.isBlank()) {
            params.put("hostName", hostName.trim());
            where.append(" AND ResourceAttributes['host.name'] = {hostName:String}");
        }
        if (search != null && !search.isBlank()) {
            params.put("search", search.trim());
            where.append(" AND (positionCaseInsensitive(Body, {search:String}) > 0 OR positionCaseInsensitive(ServiceName, {search:String}) > 0)");
        }
        if (attrKey != null && !attrKey.isBlank() && attrValue != null && !attrValue.isBlank()) {
            params.put("attrKey", attrKey.trim());
            params.put("attrValue", attrValue.trim());
            where.append(" AND (LogAttributes[{attrKey:String}] = {attrValue:String} OR ResourceAttributes[{attrKey:String}] = {attrValue:String})");
        }
        return where.toString();
    }

    private LogRecordDto toLogRecord(JsonNode row) {
        return new LogRecordDto(
                parseInstant(row.path("Timestamp").asText(null)),
                row.path("TraceId").asText(""),
                row.path("SpanId").asText(""),
                row.path("severity_text").asText("INFO"),
                row.path("SeverityNumber").asInt(9),
                row.path("ServiceName").asText(""),
                row.path("environment").asText("default"),
                row.path("host_name").asText(""),
                row.path("container_name").asText(""),
                row.path("Body").asText(""),
                readStringMap(row.path("ResourceAttributes")),
                readStringMap(row.path("LogAttributes"))
        );
    }

    private static Map<String, String> readStringMap(JsonNode node) {
        if (node == null || !node.isObject()) return Map.of();
        Map<String, String> map = new LinkedHashMap<>();
        for (Map.Entry<String, JsonNode> entry : node.properties()) {
            map.put(entry.getKey(), entry.getValue().asText(""));
        }
        return map;
    }

    private List<JsonNode> executeQuery(String sql, Map<String, String> params) {
        JsonNode data = queryExecutor.executeJson(params != null ? params.get("tenantId") : null, sql, params);
        List<JsonNode> rows = new ArrayList<>();
        if (data != null && data.isArray()) {
            data.forEach(rows::add);
        }
        return rows;
    }

    private TimeWindow clampWindow(Instant from, Instant to) {
        Instant resolvedTo = to != null ? to : Instant.now();
        Instant resolvedFrom = from != null ? from : resolvedTo.minus(DEFAULT_RANGE);
        if (resolvedFrom.isAfter(resolvedTo)) {
            resolvedFrom = resolvedTo.minus(DEFAULT_RANGE);
        }
        if (Duration.between(resolvedFrom, resolvedTo).compareTo(MAX_RANGE) > 0) {
            resolvedFrom = resolvedTo.minus(MAX_RANGE);
        }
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

    private record TimeWindow(Instant from, Instant to) {
    }
}
