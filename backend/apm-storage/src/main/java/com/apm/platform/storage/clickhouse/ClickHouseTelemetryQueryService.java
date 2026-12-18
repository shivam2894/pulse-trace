package com.apm.platform.storage.clickhouse;

import com.apm.platform.shared.exception.ResourceNotFoundException;
import com.apm.platform.storage.clickhouse.TelemetryDtos.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.regex.Pattern;

/**
 * Isolated ClickHouse analytical query service using parameterized HTTP JSON queries
 * on a dedicated bounded executor (independent of PostgreSQL HikariCP and Control Plane pools).
 */
@Service
@EnableConfigurationProperties(ClickHouseProperties.class)
public class ClickHouseTelemetryQueryService {

    private static final Pattern TRACE_ID_PATTERN = Pattern.compile("^[a-fA-F0-9]{32}$");
    private static final Duration MAX_RANGE = Duration.ofDays(7);
    private static final Duration DEFAULT_RANGE = Duration.ofHours(1);

    private final ClickHouseProperties props;
    private final ClickHouseQueryExecutor queryExecutor;

    @Autowired
    public ClickHouseTelemetryQueryService(ClickHouseProperties props, ClickHouseQueryExecutor queryExecutor) {
        this.props = props;
        this.queryExecutor = queryExecutor;
    }

    public ClickHouseTelemetryQueryService(ClickHouseProperties props, ObjectMapper objectMapper) {
        this(props, new ClickHouseQueryExecutor(props, objectMapper, (io.micrometer.core.instrument.MeterRegistry) null));
    }

    public List<ServiceSummaryDto> listServices(
            UUID tenantId,
            String environment,
            String search,
            Instant from,
            Instant to) {
        return listServices(tenantId, environment, search, from, to, false);
    }

    public List<ServiceSummaryDto> listServices(
            UUID tenantId,
            String environment,
            String search,
            Instant from,
            Instant to,
            boolean compareDayBefore) {
        TimeWindow window = clampWindow(from, to);
        RollupLevel rollup = selectRollupLevel(window);
        Map<String, String> params = new LinkedHashMap<>();
        params.put("tenantId", tenantId.toString());
        params.put("from", window.from().toString());
        params.put("to", window.to().toString());

        StringBuilder where = new StringBuilder(
                "tenant_id = {tenantId:String} "
                        + "AND " + rollup.bucketCol() + " >= " + rollup.floorFn() + "(parseDateTime64BestEffort({from:String}, 9)) "
                        + "AND " + rollup.bucketCol() + " <= parseDateTime64BestEffort({to:String}, 9)");
        if (environment != null && !environment.isBlank()) {
            params.put("environment", environment.trim());
            where.append(" AND environment = {environment:String}");
        }
        if (search != null && !search.isBlank()) {
            params.put("search", "%" + search.trim().toLowerCase(Locale.ROOT) + "%");
            where.append(" AND lower(service_name) LIKE {search:String}");
        }

        String db = props.databaseName();
        String sql = "SELECT service_name AS serviceName, "
                + "environment, "
                + "sum(request_count) AS requestCount, "
                + "sum(error_count) AS errorCount, "
                + "if(sum(request_count) > 0, round((sum(duration_sum_ns) / sum(request_count)) / 1000000.0, 2), 0) AS avgLatencyMs, "
                + "round(quantileMerge(0.95)(p95_state) / 1000000.0, 2) AS p95LatencyMs "
                + "FROM " + db + "." + rollup.table() + " "
                + "WHERE " + where + " "
                + "GROUP BY serviceName, environment "
                + "ORDER BY requestCount DESC "
                + "LIMIT 100 "
                + "FORMAT JSON";

        JsonNode rows = executeQuery(sql, params);
        Map<String, List<Long>> sparklines = fetchSparklines(db, rollup, where.toString(), params, window);
        Map<String, long[]> preTailSpanMetrics = fetchPreTailSpanMetricsCounts(db, tenantId, environment, search, window);

        Map<String, JsonNode> prevByKey = new HashMap<>();
        if (compareDayBefore) {
            TimeWindow prevWindow = new TimeWindow(
                    window.from().minus(Duration.ofHours(24)),
                    window.to().minus(Duration.ofHours(24)));
            Map<String, String> prevParams = new LinkedHashMap<>(params);
            prevParams.put("from", prevWindow.from().toString());
            prevParams.put("to", prevWindow.to().toString());
            JsonNode prevRows = executeQuery(sql, prevParams);
            for (JsonNode prevRow : prevRows) {
                String k = prevRow.path("serviceName").asString() + "|" + prevRow.path("environment").asString("default");
                prevByKey.put(k, prevRow);
            }
        }

        List<ServiceSummaryDto> result = new ArrayList<>();
        for (JsonNode row : rows) {
            String svc = row.path("serviceName").asString();
            String env = row.path("environment").asString("default");
            long rollupReqs = row.path("requestCount").asLong(0);
            long rollupErrs = row.path("errorCount").asLong(0);
            long[] preTail = preTailSpanMetrics.get(svc + "|" + env);
            boolean hasPreTail = preTail != null && preTail[0] > 0;
            long reqs = hasPreTail ? preTail[0] : rollupReqs;
            long errs = hasPreTail ? preTail[1] : rollupErrs;
            double errRate = reqs > 0 ? Math.round((errs * 10000.0) / reqs) / 100.0 : 0.0;
            double avgMs = row.path("avgLatencyMs").asDouble(0.0);
            double p95Ms = row.path("p95LatencyMs").asDouble(0.0);
            List<Long> series = sparklines.getOrDefault(svc + "|" + env, List.of());

            ServiceComparisonDto comparison = null;
            if (compareDayBefore) {
                JsonNode prev = prevByKey.get(svc + "|" + env);
                long pReqs = prev != null ? prev.path("requestCount").asLong(0) : 0;
                long pErrs = prev != null ? prev.path("errorCount").asLong(0) : 0;
                double pAvg = prev != null ? prev.path("avgLatencyMs").asDouble(0.0) : 0.0;
                double pP95 = prev != null ? prev.path("p95LatencyMs").asDouble(0.0) : 0.0;
                comparison = buildServiceComparison(reqs, errRate, avgMs, p95Ms, pReqs, pErrs, pAvg, pP95);
            }

            SamplingMetadataDto sampling = new SamplingMetadataDto(
                    hasPreTail ? "PRE_TAIL_SAMPLED" : "TAIL_SAMPLED_ROLLUP",
                    hasPreTail ? "otel_metrics_sum (spanmetrics) + " + rollup.table() : rollup.table(),
                    "100% errors, 100% >=500ms, 25% baseline",
                    true,
                    false,
                    rollup.label());

            result.add(new ServiceSummaryDto(svc, env, reqs, errs, errRate, avgMs, p95Ms, series, comparison, sampling));
        }
        return result;
    }

    public static ServiceComparisonDto buildServiceComparison(
            long reqs, double errRate, double avgMs, double p95Ms,
            long prevReqs, long prevErrs, double prevAvgMs, double prevP95Ms) {
        if (prevReqs <= 0) {
            return new ServiceComparisonDto(0, 0, 0.0, 0.0, 0.0, null, null, null, null, false);
        }
        double prevErrRate = Math.round((prevErrs * 10000.0) / prevReqs) / 100.0;
        Double reqDelta = round2(((reqs - prevReqs) * 100.0) / prevReqs);
        Double avgDelta = prevAvgMs > 0 ? round2(((avgMs - prevAvgMs) * 100.0) / prevAvgMs) : null;
        Double p95Delta = prevP95Ms > 0 ? round2(((p95Ms - prevP95Ms) * 100.0) / prevP95Ms) : null;
        Double errDelta = round2(errRate - prevErrRate);
        return new ServiceComparisonDto(
                prevReqs, prevErrs, prevErrRate, prevAvgMs, prevP95Ms,
                reqDelta, avgDelta, p95Delta, errDelta, true);
    }

    public ServiceTimeSeriesDto getServiceTimeSeries(
            UUID tenantId,
            String serviceName,
            String environment,
            Instant from,
            Instant to,
            boolean compareDayBefore) {
        TimeWindow window = clampWindow(from, to);
        RollupLevel rollup = selectRollupLevel(window);
        int bucketCount = 24;
        long totalSec = Math.max(120, Duration.between(window.from(), window.to()).getSeconds());
        long bucketSec = Math.max(60, totalSec / bucketCount);

        List<ServiceTimeSeriesPointDto> points = queryTimeSeriesBuckets(
                tenantId, serviceName, environment, rollup, window, bucketCount, bucketSec, Duration.ZERO);
        List<ServiceTimeSeriesPointDto> dayBeforePoints = List.of();
        if (compareDayBefore) {
            TimeWindow prevWindow = new TimeWindow(
                    window.from().minus(Duration.ofHours(24)),
                    window.to().minus(Duration.ofHours(24)));
            dayBeforePoints = queryTimeSeriesBuckets(
                    tenantId, serviceName, environment, rollup, prevWindow, bucketCount, bucketSec, Duration.ofHours(24));
        }
        SamplingMetadataDto sampling = new SamplingMetadataDto(
                "TAIL_SAMPLED_ROLLUP",
                rollup.table(),
                "100% errors, 100% >=500ms, 25% baseline",
                true,
                false,
                rollup.label());
        return new ServiceTimeSeriesDto(
                emptyToNull(serviceName) != null ? serviceName.trim() : "all-services",
                emptyToNull(environment) != null ? environment.trim() : "all",
                bucketSec,
                points,
                dayBeforePoints,
                sampling);
    }

    private List<ServiceTimeSeriesPointDto> queryTimeSeriesBuckets(
            UUID tenantId,
            String serviceName,
            String environment,
            RollupLevel rollup,
            TimeWindow window,
            int bucketCount,
            long bucketSec,
            Duration displayShift) {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("tenantId", tenantId.toString());
        params.put("from", window.from().toString());
        params.put("to", window.to().toString());
        params.put("bucketSec", String.valueOf(bucketSec));

        StringBuilder where = new StringBuilder(
                "tenant_id = {tenantId:String} "
                        + "AND " + rollup.bucketCol() + " >= " + rollup.floorFn() + "(parseDateTime64BestEffort({from:String}, 9)) "
                        + "AND " + rollup.bucketCol() + " <= parseDateTime64BestEffort({to:String}, 9)");
        if (serviceName != null && !serviceName.isBlank()) {
            params.put("serviceName", serviceName.trim());
            where.append(" AND service_name = {serviceName:String}");
        }
        if (environment != null && !environment.isBlank()) {
            params.put("environment", environment.trim());
            where.append(" AND environment = {environment:String}");
        }

        String db = props.databaseName();
        String sql = "SELECT intDiv(toUnixTimestamp(" + rollup.bucketCol() + ") - toUnixTimestamp(parseDateTime64BestEffort({from:String}, 9)), {bucketSec:Int64}) AS bucket, "
                + "sum(request_count) AS requestCount, "
                + "sum(error_count) AS errorCount, "
                + "if(sum(request_count) > 0, round((sum(duration_sum_ns) / sum(request_count)) / 1000000.0, 2), 0) AS avgLatencyMs, "
                + "round(quantileMerge(0.95)(p95_state) / 1000000.0, 2) AS p95LatencyMs "
                + "FROM " + db + "." + rollup.table() + " "
                + "WHERE " + where + " "
                + "GROUP BY bucket "
                + "ORDER BY bucket ASC "
                + "FORMAT JSON";

        JsonNode rows = executeQuery(sql, params);
        Map<Integer, JsonNode> byBucket = new HashMap<>();
        for (JsonNode row : rows) {
            int b = (int) Math.max(0, Math.min(bucketCount - 1, row.path("bucket").asLong(0)));
            byBucket.put(b, row);
        }

        List<ServiceTimeSeriesPointDto> points = new ArrayList<>(bucketCount);
        for (int b = 0; b < bucketCount; b++) {
            Instant ts = window.from().plusSeconds(b * bucketSec).plus(displayShift);
            JsonNode row = byBucket.get(b);
            if (row == null) {
                points.add(new ServiceTimeSeriesPointDto(ts.toString(), 0, 0, 0.0, 0.0, 0.0));
            } else {
                long reqs = row.path("requestCount").asLong(0);
                long errs = row.path("errorCount").asLong(0);
                double errRate = reqs > 0 ? round2((errs * 100.0) / reqs) : 0.0;
                points.add(new ServiceTimeSeriesPointDto(
                        ts.toString(),
                        reqs,
                        errs,
                        errRate,
                        row.path("avgLatencyMs").asDouble(0.0),
                        row.path("p95LatencyMs").asDouble(0.0)));
            }
        }
        return points;
    }

    private Map<String, List<Long>> fetchSparklines(
            String db, RollupLevel rollup, String whereClause, Map<String, String> baseParams, TimeWindow window) {
        long totalSec = Math.max(60, Duration.between(window.from(), window.to()).getSeconds());
        long bucketSec = Math.max(60, totalSec / 12);
        Map<String, String> params = new LinkedHashMap<>(baseParams);
        params.put("bucketSec", String.valueOf(bucketSec));

        String sql = "SELECT service_name AS serviceName, "
                + "environment, "
                + "intDiv(toUnixTimestamp(" + rollup.bucketCol() + ") - toUnixTimestamp(parseDateTime64BestEffort({from:String}, 9)), {bucketSec:Int64}) AS bucket, "
                + "sum(request_count) AS cnt "
                + "FROM " + db + "." + rollup.table() + " "
                + "WHERE " + whereClause + " "
                + "GROUP BY serviceName, environment, bucket "
                + "ORDER BY serviceName, environment, bucket "
                + "FORMAT JSON";

        JsonNode rows = executeQuery(sql, params);
        Map<String, long[]> bucketsByKey = new HashMap<>();
        for (JsonNode row : rows) {
            String key = row.path("serviceName").asString() + "|" + row.path("environment").asString("default");
            int b = (int) Math.max(0, Math.min(11, row.path("bucket").asLong(0)));
            long cnt = row.path("cnt").asLong(0);
            bucketsByKey.computeIfAbsent(key, k -> new long[12])[b] += cnt;
        }
        Map<String, List<Long>> out = new HashMap<>();
        bucketsByKey.forEach((k, arr) -> {
            List<Long> list = new ArrayList<>(12);
            for (long v : arr) list.add(v);
            out.put(k, list);
        });
        return out;
    }

    private Map<String, long[]> fetchPreTailSpanMetricsCounts(
            String db, UUID tenantId, String environment, String search, TimeWindow window) {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("tenantId", tenantId.toString());
        params.put("from", window.from().toString());
        params.put("to", window.to().toString());

        StringBuilder where = new StringBuilder(
                "MetricName = 'pulsetrace.spanmetrics.calls' "
                        + "AND (Attributes['pulsetrace.tenant.id'] = {tenantId:String} OR ResourceAttributes['pulsetrace.tenant.id'] = {tenantId:String}) "
                        + "AND TimeUnix >= parseDateTime64BestEffort({from:String}, 9) "
                        + "AND TimeUnix <= parseDateTime64BestEffort({to:String}, 9) "
                        + "AND Attributes['span.kind'] = 'SPAN_KIND_SERVER'");
        if (environment != null && !environment.isBlank()) {
            params.put("environment", environment.trim());
            where.append(" AND (Attributes['deployment.environment.name'] = {environment:String} "
                    + "OR ResourceAttributes['deployment.environment.name'] = {environment:String})");
        }
        if (search != null && !search.isBlank()) {
            params.put("search", "%" + search.trim().toLowerCase(Locale.ROOT) + "%");
            where.append(" AND lower(ServiceName) LIKE {search:String}");
        }

        String sql = "SELECT ServiceName AS serviceName, "
                + "if(empty(Attributes['deployment.environment.name']), if(empty(ResourceAttributes['deployment.environment.name']), 'default', ResourceAttributes['deployment.environment.name']), Attributes['deployment.environment.name']) AS environment, "
                + "toUInt64(sum(Value)) AS reqCount, "
                + "toUInt64(sumIf(Value, Attributes['status.code'] = 'STATUS_CODE_ERROR')) AS errCount "
                + "FROM " + db + ".otel_metrics_sum "
                + "WHERE " + where + " "
                + "GROUP BY serviceName, environment "
                + "FORMAT JSON";

        Map<String, long[]> out = new HashMap<>();
        try {
            JsonNode rows = executeQuery(sql, params);
            for (JsonNode row : rows) {
                String key = row.path("serviceName").asString() + "|" + row.path("environment").asString("default");
                out.put(key, new long[]{row.path("reqCount").asLong(0), row.path("errCount").asLong(0)});
            }
        } catch (Exception ignored) {
            // otel_metrics_sum may be empty/unavailable before first spanmetrics flush
        }
        return out;
    }

    public TraceSearchResponse searchTraces(
            UUID tenantId,
            String serviceName,
            String environment,
            String status,
            Double minDurationMs,
            String search,
            Instant from,
            Instant to,
            int limit,
            int offset) {
        TimeWindow window = clampWindow(from, to);
        int boundedLimit = Math.max(1, Math.min(100, limit));
        int boundedOffset = Math.max(0, offset);

        Map<String, String> params = new LinkedHashMap<>();
        params.put("tenantId", tenantId.toString());
        params.put("from", window.from().toString());
        params.put("to", window.to().toString());
        params.put("limit", String.valueOf(boundedLimit));
        params.put("offset", String.valueOf(boundedOffset));

        StringBuilder where = new StringBuilder(
                "ResourceAttributes['pulsetrace.tenant.id'] = {tenantId:String} "
                        + "AND Timestamp >= parseDateTime64BestEffort({from:String}, 9) "
                        + "AND Timestamp <= parseDateTime64BestEffort({to:String}, 9)");

        if (serviceName != null && !serviceName.isBlank()) {
            params.put("serviceName", serviceName.trim());
            where.append(" AND ServiceName = {serviceName:String}");
        }
        if (environment != null && !environment.isBlank()) {
            params.put("environment", environment.trim());
            where.append(" AND (ResourceAttributes['deployment.environment.name'] = {environment:String} "
                    + "OR ResourceAttributes['pulsetrace.environment.id'] = {environment:String})");
        }
        if (search != null && !search.isBlank()) {
            params.put("search", "%" + search.trim().toLowerCase(Locale.ROOT) + "%");
            where.append(" AND (lower(SpanName) LIKE {search:String} "
                    + "OR lower(SpanAttributes['http.route']) LIKE {search:String} "
                    + "OR lower(TraceId) LIKE {search:String})");
        }

        StringBuilder having = new StringBuilder("1 = 1");
        if ("ERROR".equalsIgnoreCase(status)) {
            having.append(" AND errorCount > 0");
        } else if ("OK".equalsIgnoreCase(status)) {
            having.append(" AND errorCount = 0");
        }
        if (minDurationMs != null && minDurationMs > 0) {
            params.put("minDurationNs", String.valueOf((long) (minDurationMs * 1_000_000L)));
            having.append(" AND maxDurationNs >= {minDurationNs:UInt64}");
        }

        String db = props.databaseName();
        String sql = "SELECT TraceId AS traceId, "
                + "argMin(ServiceName, Timestamp) AS rootServiceName, "
                + "argMin(SpanName, Timestamp) AS rootSpanName, "
                + "argMin(if(empty(ResourceAttributes['deployment.environment.name']), 'default', ResourceAttributes['deployment.environment.name']), Timestamp) AS environment, "
                + "toString(min(Timestamp)) AS startTime, "
                + "round(max(Duration) / 1000000.0, 2) AS durationMs, "
                + "max(Duration) AS maxDurationNs, "
                + "count() AS spanCount, "
                + "countIf(StatusCode = 'Error') AS errorCount, "
                + "argMin(SpanAttributes['http.request.method'], Timestamp) AS httpMethod, "
                + "argMin(SpanAttributes['http.route'], Timestamp) AS httpRoute, "
                + "argMin(SpanAttributes['http.response.status_code'], Timestamp) AS httpStatusCode "
                + "FROM " + db + ".otel_traces "
                + "WHERE " + where + " "
                + "GROUP BY TraceId "
                + "HAVING " + having + " "
                + "ORDER BY min(Timestamp) DESC "
                + "LIMIT {limit:Int32} OFFSET {offset:Int32} "
                + "FORMAT JSON";

        JsonNode rows = executeQuery(sql, params);
        List<TraceSummaryDto> items = new ArrayList<>();
        for (JsonNode row : rows) {
            items.add(new TraceSummaryDto(
                    row.path("traceId").asString(),
                    row.path("rootServiceName").asString(),
                    row.path("rootSpanName").asString(),
                    row.path("environment").asString("default"),
                    row.path("startTime").asString(),
                    row.path("durationMs").asDouble(0.0),
                    row.path("spanCount").asLong(0),
                    row.path("errorCount").asLong(0),
                    emptyToNull(row.path("httpMethod").asString("")),
                    emptyToNull(row.path("httpRoute").asString("")),
                    emptyToNull(row.path("httpStatusCode").asString(""))
            ));
        }
        return new TraceSearchResponse(items, boundedLimit, boundedOffset);
    }

    public TraceDetailDto getTraceDetail(UUID tenantId, String traceId) {
        if (traceId == null || !TRACE_ID_PATTERN.matcher(traceId.trim()).matches()) {
            throw new IllegalArgumentException("Invalid traceId format");
        }
        Map<String, String> params = Map.of(
                "tenantId", tenantId.toString(),
                "traceId", traceId.trim().toLowerCase(Locale.ROOT)
        );
        String db = props.databaseName();
        String sql = "SELECT SpanId AS spanId, ParentSpanId AS parentSpanId, ServiceName AS serviceName, "
                + "SpanName AS spanName, SpanKind AS spanKind, "
                + "toUnixTimestamp64Nano(Timestamp) AS startNs, "
                + "toString(Timestamp) AS startTime, "
                + "Duration AS durationNs, StatusCode AS statusCode, StatusMessage AS statusMessage, "
                + "ResourceAttributes AS resourceAttributes, SpanAttributes AS spanAttributes, "
                + "Events.Timestamp AS eventTimestamps, Events.Name AS eventNames, Events.Attributes AS eventAttributes "
                + "FROM " + db + ".otel_traces "
                + "WHERE ResourceAttributes['pulsetrace.tenant.id'] = {tenantId:String} "
                + "AND TraceId = {traceId:String} "
                + "ORDER BY Timestamp ASC "
                + "LIMIT 2000 "
                + "FORMAT JSON";

        JsonNode rows = executeQuery(sql, params);
        if (rows.isEmpty()) {
            throw new ResourceNotFoundException("TRACE_NOT_FOUND", "Trace not found: " + traceId);
        }

        long traceStartNs = Long.MAX_VALUE;
        long traceEndNs = Long.MIN_VALUE;
        for (JsonNode row : rows) {
            long s = row.path("startNs").asLong(0);
            long d = row.path("durationNs").asLong(0);
            if (s < traceStartNs) traceStartNs = s;
            if (s + d > traceEndNs) traceEndNs = s + d;
        }

        List<SpanDto> spans = new ArrayList<>(rows.size());
        long errorCount = 0;
        for (JsonNode row : rows) {
            long s = row.path("startNs").asLong(0);
            long d = row.path("durationNs").asLong(0);
            String statusCode = row.path("statusCode").asString("Unset");
            if ("Error".equalsIgnoreCase(statusCode)) {
                errorCount++;
            }
            Map<String, String> resAttrs = readStringMap(row.path("resourceAttributes"));
            Map<String, String> spanAttrs = readStringMap(row.path("spanAttributes"));
            List<SpanEventDto> events = readEvents(
                    row.path("eventTimestamps"), row.path("eventNames"), row.path("eventAttributes"));

            spans.add(new SpanDto(
                    row.path("spanId").asString(),
                    row.path("parentSpanId").asString(""),
                    row.path("serviceName").asString(),
                    row.path("spanName").asString(),
                    row.path("spanKind").asString(),
                    row.path("startTime").asString(),
                    Math.round(((s - traceStartNs) / 1_000_000.0) * 100.0) / 100.0,
                    Math.round((d / 1_000_000.0) * 100.0) / 100.0,
                    statusCode,
                    row.path("statusMessage").asString(""),
                    resAttrs,
                    spanAttrs,
                    events
            ));
        }

        SpanDto root = spans.stream()
                .filter(sp -> sp.parentSpanId() == null || sp.parentSpanId().isBlank())
                .findFirst()
                .orElse(spans.get(0));

        double totalDurationMs = Math.round(((traceEndNs - traceStartNs) / 1_000_000.0) * 100.0) / 100.0;
        return new TraceDetailDto(
                traceId.trim().toLowerCase(Locale.ROOT),
                root.serviceName(),
                root.spanName(),
                root.startTime(),
                Math.max(0.0, totalDurationMs),
                spans.size(),
                errorCount,
                spans
        );
    }

    public ErrorGroupSearchResponse searchErrorGroups(
            UUID tenantId,
            String serviceName,
            String environment,
            String exceptionType,
            String search,
            Instant from,
            Instant to,
            int limit,
            int offset) {
        TimeWindow window = clampWindow(from, to);
        int boundedLimit = Math.max(1, Math.min(100, limit));
        int boundedOffset = Math.max(0, offset);

        ErrorLoadResult loaded = loadErrorGroupsWithMeta(tenantId, serviceName, environment, window);
        Map<String, Long> rollupCounts = fetchRollupErrorCounts(tenantId, serviceName, environment, window);
        String typeFilter = emptyToNull(exceptionType);
        String searchFilter = emptyToNull(search) != null ? search.trim().toLowerCase(Locale.ROOT) : null;

        List<ErrorGroupSummaryDto> filtered = new ArrayList<>();
        long totalRollup = 0;
        for (ErrorGroupAccumulator g : loaded.groups()) {
            if (typeFilter != null && !g.exceptionType.equalsIgnoreCase(typeFilter.trim())) {
                continue;
            }
            if (searchFilter != null && !g.matchesSearch(searchFilter)) {
                continue;
            }
            String rk = g.serviceName + "|" + g.environment + "|" + g.exceptionType;
            long rollupCnt = Math.max(g.occurrenceCount, rollupCounts.getOrDefault(rk, g.occurrenceCount));
            totalRollup += rollupCnt;
            filtered.add(g.toSummary(rollupCnt));
        }

        int fromIdx = Math.min(boundedOffset, filtered.size());
        int toIdx = Math.min(fromIdx + boundedLimit, filtered.size());
        return new ErrorGroupSearchResponse(
                filtered.subList(fromIdx, toIdx),
                boundedLimit,
                boundedOffset,
                loaded.rawSpanCount() >= 500,
                totalRollup);
    }

    public ErrorGroupDetailDto getErrorGroupDetail(
            UUID tenantId,
            String fingerprint,
            String serviceName,
            String environment,
            Instant from,
            Instant to) {
        if (fingerprint == null || fingerprint.isBlank()) {
            throw new IllegalArgumentException("Fingerprint is required");
        }
        TimeWindow window = clampWindow(from, to);
        List<ErrorGroupAccumulator> groups = loadErrorGroupsWithMeta(tenantId, serviceName, environment, window).groups();
        String target = fingerprint.trim().toLowerCase(Locale.ROOT);
        for (ErrorGroupAccumulator g : groups) {
            if (g.fingerprint.equals(target)) {
                return g.toDetail();
            }
        }
        throw new ResourceNotFoundException("ERROR_GROUP_NOT_FOUND", "Error group not found: " + fingerprint);
    }

    private ErrorLoadResult loadErrorGroupsWithMeta(
            UUID tenantId, String serviceName, String environment, TimeWindow window) {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("tenantId", tenantId.toString());
        params.put("from", window.from().toString());
        params.put("to", window.to().toString());

        StringBuilder where = new StringBuilder(
                "ResourceAttributes['pulsetrace.tenant.id'] = {tenantId:String} "
                        + "AND Timestamp >= parseDateTime64BestEffort({from:String}, 9) "
                        + "AND Timestamp <= parseDateTime64BestEffort({to:String}, 9) "
                        + "AND (StatusCode = 'Error' OR has(Events.Name, 'exception'))");
        if (serviceName != null && !serviceName.isBlank()) {
            params.put("serviceName", serviceName.trim());
            where.append(" AND ServiceName = {serviceName:String}");
        }
        if (environment != null && !environment.isBlank()) {
            params.put("environment", environment.trim());
            where.append(" AND (ResourceAttributes['deployment.environment.name'] = {environment:String} "
                    + "OR ResourceAttributes['pulsetrace.environment.id'] = {environment:String})");
        }

        String db = props.databaseName();
        String sql = "SELECT TraceId AS traceId, SpanId AS spanId, ServiceName AS serviceName, "
                + "if(empty(ResourceAttributes['deployment.environment.name']), 'default', ResourceAttributes['deployment.environment.name']) AS environment, "
                + "SpanName AS spanName, toString(Timestamp) AS tsStr, "
                + "toUnixTimestamp(Timestamp) AS tsSec, "
                + "StatusMessage AS statusMessage, "
                + "SpanAttributes['http.request.method'] AS httpMethod, "
                + "SpanAttributes['http.route'] AS httpRoute, "
                + "SpanAttributes['http.response.status_code'] AS httpStatusCode, "
                + "Events.Timestamp AS eventTimestamps, Events.Name AS eventNames, Events.Attributes AS eventAttributes "
                + "FROM " + db + ".otel_traces "
                + "WHERE " + where + " "
                + "ORDER BY Timestamp DESC "
                + "LIMIT 500 "
                + "FORMAT JSON";

        JsonNode rows = executeQuery(sql, params);
        long startSec = window.from().getEpochSecond();
        long totalSec = Math.max(60, Duration.between(window.from(), window.to()).getSeconds());
        long bucketSec = Math.max(5, totalSec / 12);

        Map<String, ErrorGroupAccumulator> byFp = new LinkedHashMap<>();
        int rawSpanCount = 0;
        for (JsonNode row : rows) {
            rawSpanCount++;
            String svc = row.path("serviceName").asString("unknown");
            String env = row.path("environment").asString("default");
            String spanName = row.path("spanName").asString("");
            String statusMsg = row.path("statusMessage").asString("");
            String httpMethod = emptyToNull(row.path("httpMethod").asString(""));
            String httpRoute = emptyToNull(row.path("httpRoute").asString(""));
            String httpStatus = emptyToNull(row.path("httpStatusCode").asString(""));

            List<SpanEventDto> events = readEvents(
                    row.path("eventTimestamps"), row.path("eventNames"), row.path("eventAttributes"));
            SpanEventDto exEvent = events.stream()
                    .filter(e -> "exception".equalsIgnoreCase(e.name()))
                    .findFirst()
                    .orElse(null);

            String rawExType = exEvent != null ? emptyToNull(exEvent.attributes().get("exception.type")) : null;
            String rawExMsg = exEvent != null ? emptyToNull(exEvent.attributes().get("exception.message")) : null;
            String exStack = exEvent != null ? emptyToNull(exEvent.attributes().get("exception.stacktrace")) : null;

            String exType = rawExType != null ? rawExType : (httpStatus != null ? "HTTP " + httpStatus : "SpanError");
            String exMsg = rawExMsg != null ? rawExMsg : (!statusMsg.isBlank() ? statusMsg : spanName);

            String normMsg = ErrorGroupingHelper.normalizeMessage(exMsg);
            ErrorGroupingHelper.ParsedStackTrace parsed = ErrorGroupingHelper.parseStackTrace(exStack);
            String fp = ErrorGroupingHelper.computeFingerprint(svc, env, exType, normMsg, parsed.culprit());

            ErrorGroupAccumulator acc = byFp.computeIfAbsent(fp,
                    k -> new ErrorGroupAccumulator(k, svc, env, exType, normMsg, exMsg, exStack, parsed));

            long tsSec = row.path("tsSec").asLong(startSec);
            int bucket = (int) Math.max(0, Math.min(11, (tsSec - startSec) / bucketSec));
            acc.record(
                    row.path("traceId").asString(),
                    row.path("spanId").asString(),
                    row.path("tsStr").asString(),
                    spanName,
                    exMsg,
                    httpMethod,
                    httpRoute,
                    httpStatus,
                    bucket);
        }

        List<ErrorGroupAccumulator> list = new ArrayList<>(byFp.values());
        list.sort((a, b) -> Long.compare(b.occurrenceCount, a.occurrenceCount));
        return new ErrorLoadResult(list, rawSpanCount);
    }

    private Map<String, Long> fetchRollupErrorCounts(
            UUID tenantId, String serviceName, String environment, TimeWindow window) {
        boolean useHour = Duration.between(window.from(), window.to()).toHours() > 48;
        String table = useHour ? "otel_error_counts_1h" : "otel_error_counts_1m";
        String bucketCol = useHour ? "bucket_1h" : "bucket_1m";
        String floorFn = useHour ? "toStartOfHour" : "toStartOfMinute";

        Map<String, String> params = new LinkedHashMap<>();
        params.put("tenantId", tenantId.toString());
        params.put("from", window.from().toString());
        params.put("to", window.to().toString());

        StringBuilder where = new StringBuilder(
                "tenant_id = {tenantId:String} "
                        + "AND " + bucketCol + " >= " + floorFn + "(parseDateTime64BestEffort({from:String}, 9)) "
                        + "AND " + bucketCol + " <= parseDateTime64BestEffort({to:String}, 9)");
        if (serviceName != null && !serviceName.isBlank()) {
            params.put("serviceName", serviceName.trim());
            where.append(" AND service_name = {serviceName:String}");
        }
        if (environment != null && !environment.isBlank()) {
            params.put("environment", environment.trim());
            where.append(" AND environment = {environment:String}");
        }

        String db = props.databaseName();
        String sql = "SELECT service_name AS serviceName, environment, exception_type AS exceptionType, "
                + "sum(error_count) AS cnt "
                + "FROM " + db + "." + table + " "
                + "WHERE " + where + " "
                + "GROUP BY serviceName, environment, exceptionType "
                + "FORMAT JSON";

        Map<String, Long> counts = new HashMap<>();
        JsonNode rows = executeQuery(sql, params);
        for (JsonNode row : rows) {
            String key = row.path("serviceName").asString() + "|"
                    + row.path("environment").asString("default") + "|"
                    + row.path("exceptionType").asString("");
            counts.put(key, row.path("cnt").asLong(0));
        }
        return counts;
    }

    private static double round2(double value) {
        return Math.round(value * 100.0) / 100.0;
    }

    private static final class ErrorGroupAccumulator {
        final String fingerprint;
        final String serviceName;
        final String environment;
        final String exceptionType;
        final String normalizedMessage;
        final String sampleMessage;
        final String rawStacktrace;
        final ErrorGroupingHelper.ParsedStackTrace parsedStack;
        final long[] trendBuckets = new long[12];
        final Set<String> traceIds = new LinkedHashSet<>();
        final List<ErrorOccurrenceDto> occurrences = new ArrayList<>();
        long occurrenceCount = 0;
        String firstSeen;
        String lastSeen;
        String latestTraceId;

        ErrorGroupAccumulator(
                String fingerprint,
                String serviceName,
                String environment,
                String exceptionType,
                String normalizedMessage,
                String sampleMessage,
                String rawStacktrace,
                ErrorGroupingHelper.ParsedStackTrace parsedStack) {
            this.fingerprint = fingerprint;
            this.serviceName = serviceName;
            this.environment = environment;
            this.exceptionType = exceptionType;
            this.normalizedMessage = normalizedMessage;
            this.sampleMessage = sampleMessage;
            this.rawStacktrace = rawStacktrace;
            this.parsedStack = parsedStack;
        }

        void record(
                String traceId,
                String spanId,
                String ts,
                String spanName,
                String message,
                String httpMethod,
                String httpRoute,
                String httpStatus,
                int bucket) {
            occurrenceCount++;
            trendBuckets[bucket]++;
            if (traceId != null && !traceId.isBlank()) {
                traceIds.add(traceId);
                if (latestTraceId == null) {
                    latestTraceId = traceId;
                }
            }
            if (lastSeen == null) {
                lastSeen = ts;
            }
            firstSeen = ts; // rows are ordered DESC so the last visited is earliest
            if (occurrences.size() < 25) {
                occurrences.add(new ErrorOccurrenceDto(
                        traceId, spanId, ts, serviceName, environment, spanName, message,
                        httpMethod, httpRoute, httpStatus));
            }
        }

        boolean matchesSearch(String q) {
            return fingerprint.toLowerCase(Locale.ROOT).contains(q)
                    || exceptionType.toLowerCase(Locale.ROOT).contains(q)
                    || normalizedMessage.toLowerCase(Locale.ROOT).contains(q)
                    || (sampleMessage != null && sampleMessage.toLowerCase(Locale.ROOT).contains(q))
                    || (parsedStack.culprit() != null && parsedStack.culprit().toLowerCase(Locale.ROOT).contains(q));
        }

        List<Long> trendList() {
            List<Long> out = new ArrayList<>(12);
            for (long v : trendBuckets) out.add(v);
            return out;
        }

        ErrorGroupSummaryDto toSummary(long rollupErrorCount) {
            return new ErrorGroupSummaryDto(
                    fingerprint,
                    serviceName,
                    environment,
                    exceptionType,
                    normalizedMessage,
                    sampleMessage,
                    parsedStack.culprit(),
                    parsedStack.culpritStatus(),
                    occurrenceCount,
                    rollupErrorCount,
                    traceIds.size(),
                    firstSeen,
                    lastSeen,
                    latestTraceId,
                    trendList());
        }

        ErrorGroupDetailDto toDetail() {
            return new ErrorGroupDetailDto(
                    fingerprint,
                    serviceName,
                    environment,
                    exceptionType,
                    normalizedMessage,
                    sampleMessage,
                    parsedStack.culprit(),
                    parsedStack.culpritStatus(),
                    occurrenceCount,
                    traceIds.size(),
                    firstSeen,
                    lastSeen,
                    rawStacktrace,
                    parsedStack.frames(),
                    trendList(),
                    occurrences);
        }
    }

    private JsonNode executeQuery(String sql, Map<String, String> params) {
        return queryExecutor.executeJson(params != null ? params.get("tenantId") : null, sql, params);
    }

    private TimeWindow clampWindow(Instant from, Instant to) {
        Instant end = to != null ? to : Instant.now();
        Instant start = from != null ? from : end.minus(DEFAULT_RANGE);
        if (start.isAfter(end)) {
            Instant tmp = start;
            start = end;
            end = tmp;
        }
        if (Duration.between(start, end).compareTo(MAX_RANGE) > 0) {
            start = end.minus(MAX_RANGE);
        }
        return new TimeWindow(start, end);
    }

    private Map<String, String> readStringMap(JsonNode node) {
        if (node == null || !node.isObject()) {
            return Map.of();
        }
        Map<String, String> map = new LinkedHashMap<>();
        node.properties().forEach(e -> map.put(e.getKey(), e.getValue().asString("")));
        return map;
    }

    private List<SpanEventDto> readEvents(JsonNode tsArr, JsonNode namesArr, JsonNode attrsArr) {
        if (namesArr == null || !namesArr.isArray() || namesArr.isEmpty()) {
            return List.of();
        }
        List<SpanEventDto> events = new ArrayList<>(namesArr.size());
        for (int i = 0; i < namesArr.size(); i++) {
            String ts = tsArr != null && tsArr.isArray() && i < tsArr.size() ? tsArr.get(i).asString("") : "";
            String name = namesArr.get(i).asString("");
            Map<String, String> attrs = attrsArr != null && attrsArr.isArray() && i < attrsArr.size()
                    ? readStringMap(attrsArr.get(i))
                    : Map.of();
            events.add(new SpanEventDto(ts, name, attrs));
        }
        return events;
    }

    private static String emptyToNull(String s) {
        return (s == null || s.isBlank()) ? null : s;
    }

    private static RollupLevel selectRollupLevel(TimeWindow window) {
        long hours = Duration.between(window.from(), window.to()).toHours();
        if (hours <= 6) {
            return new RollupLevel("otel_service_red_1m", "bucket_1m", "toStartOfMinute", "1m");
        }
        if (hours <= 48) {
            return new RollupLevel("otel_service_red_10m", "bucket_10m", "toStartOfTenMinutes", "10m");
        }
        return new RollupLevel("otel_service_red_1h", "bucket_1h", "toStartOfHour", "1h");
    }

    private record RollupLevel(String table, String bucketCol, String floorFn, String label) {}
    private record ErrorLoadResult(List<ErrorGroupAccumulator> groups, int rawSpanCount) {}
    private record TimeWindow(Instant from, Instant to) {}
}
