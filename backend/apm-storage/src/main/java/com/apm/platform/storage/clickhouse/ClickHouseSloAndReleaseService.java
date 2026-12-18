package com.apm.platform.storage.clickhouse;

import com.apm.platform.storage.clickhouse.SloAndReleaseStorageDtos.*;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;

import java.time.Duration;
import java.time.Instant;
import java.util.*;

@Service
public class ClickHouseSloAndReleaseService {

    private final ClickHouseProperties props;
    private final ClickHouseQueryExecutor queryExecutor;

    public ClickHouseSloAndReleaseService(ClickHouseProperties props, ClickHouseQueryExecutor queryExecutor) {
        this.props = props;
        this.queryExecutor = queryExecutor;
    }

    public SliWindowStats querySliWindow(
            UUID tenantId,
            String serviceName,
            String environment,
            String sliType,
            Double latencyThresholdMs,
            Double throughputMinRpm,
            String customMetricName,
            String customMetricOperator,
            Double customMetricThreshold,
            String filterHttpRoute,
            Instant from,
            Instant to
    ) {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("tenantId", tenantId.toString());
        params.put("service", serviceName);
        params.put("env", (environment == null || environment.isBlank()) ? "default" : environment.trim());
        params.put("from", from.toString());
        params.put("to", to.toString());

        String db = props.databaseName();

        if ("CUSTOM_METRIC".equals(sliType) && customMetricName != null && !customMetricName.isBlank()) {
            params.put("metricName", customMetricName.trim());
            double thr = customMetricThreshold != null ? customMetricThreshold : 0.0;
            String op = switch (customMetricOperator == null ? "LT" : customMetricOperator.trim().toUpperCase(Locale.ROOT)) {
                case "LTE" -> "<=";
                case "GT" -> ">";
                case "GTE" -> ">=";
                default -> "<";
            };
            String sql = "SELECT count() AS totalSamples, "
                    + "countIf(NOT (Value " + op + " " + thr + ")) AS badSamples, "
                    + "uniqExact(toStartOfMinute(TimeUnix)) AS bucketCount "
                    + "FROM " + db + ".otel_metrics_gauge "
                    + "WHERE ResourceAttributes['pulsetrace.tenant.id'] = {tenantId:String} "
                    + "AND ServiceName = {service:String} "
                    + "AND MetricName = {metricName:String} "
                    + "AND TimeUnix >= parseDateTime64BestEffort({from:String}, 9) "
                    + "AND TimeUnix <= parseDateTime64BestEffort({to:String}, 9)";
            JsonNode rows = queryExecutor.executeJson(tenantId, sql, params);
            return toSliStats(rows);
        }

        if ("LATENCY_COMPLIANCE".equals(sliType) || (filterHttpRoute != null && !filterHttpRoute.isBlank())) {
            double latNs = (latencyThresholdMs != null ? latencyThresholdMs : 500.0) * 1_000_000.0;
            StringBuilder where = new StringBuilder(
                    "ResourceAttributes['pulsetrace.tenant.id'] = {tenantId:String} "
                            + "AND ServiceName = {service:String} "
                            + "AND if(empty(ResourceAttributes['deployment.environment.name']), 'default', ResourceAttributes['deployment.environment.name']) = {env:String} "
                            + "AND SpanKind = 'Server' "
                            + "AND Timestamp >= parseDateTime64BestEffort({from:String}, 9) "
                            + "AND Timestamp <= parseDateTime64BestEffort({to:String}, 9)");
            if (filterHttpRoute != null && !filterHttpRoute.isBlank()) {
                params.put("route", filterHttpRoute.trim());
                where.append(" AND SpanAttributes['http.route'] = {route:String}");
            }
            String badExpr = "LATENCY_COMPLIANCE".equals(sliType)
                    ? "countIf(Duration > " + Math.round(latNs) + ")"
                    : "countIf(StatusCode = 'Error')";
            String sql = "SELECT count() AS totalSamples, "
                    + badExpr + " AS badSamples, "
                    + "uniqExact(toStartOfMinute(Timestamp)) AS bucketCount "
                    + "FROM " + db + ".otel_traces WHERE " + where;
            JsonNode rows = queryExecutor.executeJson(tenantId, sql, params);
            return toSliStats(rows);
        }

        long hours = Math.max(1, Duration.between(from, to).toHours());
        String table = hours <= 6 ? "otel_service_red_1m" : (hours <= 48 ? "otel_service_red_10m" : "otel_service_red_1h");
        String bucketCol = hours <= 6 ? "bucket_1m" : (hours <= 48 ? "bucket_10m" : "bucket_1h");
        String floorFn = hours <= 6 ? "toStartOfMinute" : (hours <= 48 ? "toStartOfTenMinutes" : "toStartOfHour");

        if ("THROUGHPUT_COMPLIANCE".equals(sliType)) {
            double minRpm = throughputMinRpm != null ? throughputMinRpm : 1.0;
            long minsPerBucket = hours <= 6 ? 1L : (hours <= 48 ? 10L : 60L);
            double minReqPerBucket = minRpm * minsPerBucket;
            String sql = "SELECT count() AS bucketCount, "
                    + "count() AS totalSamples, "
                    + "countIf(req < " + minReqPerBucket + ") AS badSamples "
                    + "FROM (SELECT " + bucketCol + ", sum(request_count) AS req FROM " + db + "." + table + " "
                    + "WHERE tenant_id = {tenantId:String} AND service_name = {service:String} AND environment = {env:String} "
                    + "AND " + bucketCol + " >= " + floorFn + "(parseDateTime64BestEffort({from:String}, 9)) "
                    + "AND " + bucketCol + " <= parseDateTime64BestEffort({to:String}, 9) "
                    + "GROUP BY " + bucketCol + ")";
            JsonNode rows = queryExecutor.executeJson(tenantId, sql, params);
            return toSliStats(rows);
        }

        // AVAILABILITY, REQUEST_SUCCESS_RATIO, ERROR_RATIO
        String sql = "SELECT toUInt64(sum(request_count)) AS totalSamples, "
                + "toUInt64(sum(error_count)) AS badSamples, "
                + "uniqExact(" + bucketCol + ") AS bucketCount "
                + "FROM " + db + "." + table + " "
                + "WHERE tenant_id = {tenantId:String} "
                + "AND service_name = {service:String} "
                + "AND environment = {env:String} "
                + "AND " + bucketCol + " >= " + floorFn + "(parseDateTime64BestEffort({from:String}, 9)) "
                + "AND " + bucketCol + " <= parseDateTime64BestEffort({to:String}, 9)";
        JsonNode rows = queryExecutor.executeJson(tenantId, sql, params);
        return toSliStats(rows);
    }

    public List<SloHistoryBucket> querySliHistory(
            UUID tenantId,
            String serviceName,
            String environment,
            double targetPercentage,
            Instant from,
            Instant to
    ) {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("tenantId", tenantId.toString());
        params.put("service", serviceName);
        params.put("env", (environment == null || environment.isBlank()) ? "default" : environment.trim());
        params.put("from", from.toString());
        params.put("to", to.toString());

        long hours = Math.max(1, Duration.between(from, to).toHours());
        String table = hours <= 6 ? "otel_service_red_1m" : (hours <= 48 ? "otel_service_red_10m" : "otel_service_red_1h");
        String bucketCol = hours <= 6 ? "bucket_1m" : (hours <= 48 ? "bucket_10m" : "bucket_1h");
        String floorFn = hours <= 6 ? "toStartOfMinute" : (hours <= 48 ? "toStartOfTenMinutes" : "toStartOfHour");

        String sql = "SELECT formatDateTime(" + bucketCol + ", '%Y-%m-%dT%H:%i:%SZ', 'UTC') AS ts, "
                + "toUInt64(sum(request_count)) AS totalSamples, "
                + "toUInt64(sum(error_count)) AS badSamples "
                + "FROM " + props.databaseName() + "." + table + " "
                + "WHERE tenant_id = {tenantId:String} "
                + "AND service_name = {service:String} "
                + "AND environment = {env:String} "
                + "AND " + bucketCol + " >= " + floorFn + "(parseDateTime64BestEffort({from:String}, 9)) "
                + "AND " + bucketCol + " <= parseDateTime64BestEffort({to:String}, 9) "
                + "GROUP BY " + bucketCol + " "
                + "ORDER BY " + bucketCol + " ASC "
                + "LIMIT 500";

        JsonNode rows = queryExecutor.executeJson(tenantId, sql, params);
        double errorBudgetRatio = Math.max(1e-9, (100.0 - targetPercentage) / 100.0);
        List<SloHistoryBucket> result = new ArrayList<>();
        if (rows != null && rows.isArray()) {
            for (JsonNode row : rows) {
                long total = row.path("totalSamples").asLong(0);
                long bad = row.path("badSamples").asLong(0);
                Double sliPct = total > 0 ? round4(((double) (total - bad) / total) * 100.0) : null;
                Double burnRate = total > 0 ? round2(((double) bad / total) / errorBudgetRatio) : null;
                result.add(new SloHistoryBucket(
                        Instant.parse(row.path("ts").asString()),
                        total, bad, sliPct, burnRate));
            }
        }
        return result;
    }

    public WindowMetricsSummary queryReleaseWindowMetrics(
            UUID tenantId,
            String serviceName,
            String environment,
            Instant from,
            Instant to
    ) {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("tenantId", tenantId.toString());
        params.put("service", serviceName);
        params.put("env", (environment == null || environment.isBlank()) ? "default" : environment.trim());
        params.put("from", from.toString());
        params.put("to", to.toString());

        String db = props.databaseName();
        String redSql = "SELECT toUInt64(sum(request_count)) AS reqs, "
                + "toUInt64(sum(error_count)) AS errs, "
                + "round(quantileMerge(0.95)(p95_state) / 1000000.0, 2) AS p95Ms "
                + "FROM " + db + ".otel_service_red_1m "
                + "WHERE tenant_id = {tenantId:String} "
                + "AND service_name = {service:String} "
                + "AND environment = {env:String} "
                + "AND bucket_1m >= toStartOfMinute(parseDateTime64BestEffort({from:String}, 9)) "
                + "AND bucket_1m <= parseDateTime64BestEffort({to:String}, 9)";
        JsonNode redRows = queryExecutor.executeJson(tenantId, redSql, params);
        long reqs = 0;
        long errs = 0;
        Double p95Ms = null;
        if (redRows != null && redRows.isArray() && !redRows.isEmpty()) {
            JsonNode r = redRows.get(0);
            reqs = r.path("reqs").asLong(0);
            errs = r.path("errs").asLong(0);
            if (!r.path("p95Ms").isNull() && Double.isFinite(r.path("p95Ms").asDouble())) {
                p95Ms = round2(r.path("p95Ms").asDouble());
            }
        }

        String spanSql = "SELECT round(quantile(0.50)(Duration) / 1000000.0, 2) AS p50Ms, "
                + "round(quantile(0.95)(Duration) / 1000000.0, 2) AS spanP95Ms, "
                + "round(quantile(0.99)(Duration) / 1000000.0, 2) AS p99Ms, "
                + "groupUniqArray(10)(ResourceAttributes['service.version']) AS versions "
                + "FROM " + db + ".otel_traces "
                + "WHERE ResourceAttributes['pulsetrace.tenant.id'] = {tenantId:String} "
                + "AND ServiceName = {service:String} "
                + "AND if(empty(ResourceAttributes['deployment.environment.name']), 'default', ResourceAttributes['deployment.environment.name']) = {env:String} "
                + "AND SpanKind = 'Server' "
                + "AND Timestamp >= parseDateTime64BestEffort({from:String}, 9) "
                + "AND Timestamp <= parseDateTime64BestEffort({to:String}, 9)";
        JsonNode spanRows = queryExecutor.executeJson(tenantId, spanSql, params);
        Double p50Ms = null;
        Double p99Ms = null;
        List<String> versions = new ArrayList<>();
        if (spanRows != null && spanRows.isArray() && !spanRows.isEmpty()) {
            JsonNode s = spanRows.get(0);
            if (Double.isFinite(s.path("p50Ms").asDouble(Double.NaN))) p50Ms = round2(s.path("p50Ms").asDouble());
            if (p95Ms == null && Double.isFinite(s.path("spanP95Ms").asDouble(Double.NaN))) p95Ms = round2(s.path("spanP95Ms").asDouble());
            if (Double.isFinite(s.path("p99Ms").asDouble(Double.NaN))) p99Ms = round2(s.path("p99Ms").asDouble());
            JsonNode vArr = s.path("versions");
            if (vArr.isArray()) {
                for (JsonNode v : vArr) {
                    String vs = v.asString("");
                    if (!vs.isBlank()) versions.add(vs);
                }
            }
        }

        double windowMins = Math.max(1.0, Duration.between(from, to).toSeconds() / 60.0);
        double reqRateRpm = round2(reqs / windowMins);
        double errRatePct = reqs > 0 ? round2((errs * 100.0) / reqs) : 0.0;
        return new WindowMetricsSummary(from, to, reqs, errs, reqRateRpm, errRatePct, p50Ms, p95Ms, p99Ms, versions);
    }

    private SliWindowStats toSliStats(JsonNode rows) {
        if (rows == null || !rows.isArray() || rows.isEmpty()) {
            return new SliWindowStats(0, 0, 0, null, 0);
        }
        JsonNode r = rows.get(0);
        long total = Math.max(0, r.path("totalSamples").asLong(0));
        long bad = Math.max(0, Math.min(total, r.path("badSamples").asLong(0)));
        long good = total - bad;
        long buckets = Math.max(0, r.path("bucketCount").asLong(0));
        Double sliPct = total > 0 ? round4(((double) good / total) * 100.0) : null;
        return new SliWindowStats(total, bad, good, sliPct, buckets);
    }

    private static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }

    private static double round4(double v) {
        return Math.round(v * 10000.0) / 10000.0;
    }
}
