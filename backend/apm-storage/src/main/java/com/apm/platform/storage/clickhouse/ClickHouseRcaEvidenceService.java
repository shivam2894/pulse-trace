package com.apm.platform.storage.clickhouse;

import com.apm.platform.storage.clickhouse.AlertStorageDtos.RcaNodeSignalSummary;
import com.apm.platform.storage.clickhouse.TopologyDtos.TopologyNodeDto;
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

/**
 * ClickHouse evidence collector for Phase 7 Causal Root-Cause Analysis (RCA).
 * Computes per-node onset timestamps, baseline-vs-peak deltas, pool saturation,
 * and links real trace IDs and error-group fingerprints.
 */
@Service
public class ClickHouseRcaEvidenceService {

    private static final DateTimeFormatter CH_TIME_FORMAT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneOffset.UTC);

    private final ClickHouseProperties props;
    private final ClickHouseQueryExecutor queryExecutor;

    @org.springframework.beans.factory.annotation.Autowired
    public ClickHouseRcaEvidenceService(ClickHouseProperties props, ClickHouseQueryExecutor queryExecutor) {
        this.props = props;
        this.queryExecutor = queryExecutor;
    }

    public ClickHouseRcaEvidenceService(ClickHouseProperties props, ObjectMapper objectMapper) {
        this(props, new ClickHouseQueryExecutor(props, objectMapper, (io.micrometer.core.instrument.MeterRegistry) null));
    }

    public Map<String, RcaNodeSignalSummary> collectNodeEvidence(
            UUID tenantId,
            String environment,
            Instant start,
            Instant end,
            List<TopologyNodeDto> nodes
    ) {
        if (nodes == null || nodes.isEmpty()) {
            return Map.of();
        }
        String db = props.databaseName();
        boolean hasEnv = environment != null && !environment.isBlank();
        Map<String, String> params = new LinkedHashMap<>();
        params.put("tenant_id", tenantId.toString());
        params.put("from_ts", CH_TIME_FORMAT.format(start));
        params.put("to_ts", CH_TIME_FORMAT.format(end));
        if (hasEnv) {
            params.put("environment", environment.trim());
        }

        // 1. Per-service 1m RED buckets for onset & baseline/peak
        String redSql = "SELECT service_name AS node_id, bucket_1m AS bucket, "
                + "sum(request_count) AS reqs, sum(error_count) AS errs, "
                + "quantileMerge(0.95)(p95_state) / 1000000.0 AS p95 "
                + "FROM " + db + ".otel_service_red_1m "
                + "WHERE tenant_id = {tenant_id:String} "
                + "AND bucket_1m >= parseDateTimeBestEffort({from_ts:String}) "
                + "AND bucket_1m <= parseDateTimeBestEffort({to_ts:String}) "
                + (hasEnv ? "AND environment = {environment:String} " : "")
                + "GROUP BY node_id, bucket ORDER BY node_id, bucket ASC FORMAT JSONEachRow";

        Map<String, List<BucketMetric>> bucketsByNode = new LinkedHashMap<>();
        for (JsonNode row : executeParameterized(redSql, params)) {
            String nodeId = row.path("node_id").asString("");
            Instant bucket = parseChInstant(row.path("bucket").asString());
            if (nodeId.isBlank() || bucket == null) continue;
            long reqs = row.path("reqs").asLong(0);
            long errs = row.path("errs").asLong(0);
            double p95 = row.path("p95").asDouble(0);
            if (!Double.isFinite(p95)) p95 = 0;
            bucketsByNode.computeIfAbsent(nodeId, k -> new ArrayList<>())
                    .add(new BucketMetric(bucket, reqs, errs, p95));
        }

        // 2. Per-dependency-node 1m edge buckets for DB / Cache / Messaging / External
        String edgeSql = "SELECT target_node AS node_id, bucket_1m AS bucket, "
                + "sum(request_count) AS reqs, sum(error_count) AS errs, "
                + "quantileMerge(0.95)(p95_state) / 1000000.0 AS p95 "
                + "FROM " + db + ".otel_service_edges_1m "
                + "WHERE tenant_id = {tenant_id:String} AND dependency_type != 'SERVICE' "
                + "AND bucket_1m >= parseDateTimeBestEffort({from_ts:String}) "
                + "AND bucket_1m <= parseDateTimeBestEffort({to_ts:String}) "
                + (hasEnv ? "AND environment = {environment:String} " : "")
                + "GROUP BY node_id, bucket ORDER BY node_id, bucket ASC FORMAT JSONEachRow";

        for (JsonNode row : executeParameterized(edgeSql, params)) {
            String nodeId = row.path("node_id").asString("");
            Instant bucket = parseChInstant(row.path("bucket").asString());
            if (nodeId.isBlank() || bucket == null) continue;
            long reqs = row.path("reqs").asLong(0);
            long errs = row.path("errs").asLong(0);
            double p95 = row.path("p95").asDouble(0);
            if (!Double.isFinite(p95)) p95 = 0;
            bucketsByNode.computeIfAbsent(nodeId, k -> new ArrayList<>())
                    .add(new BucketMetric(bucket, reqs, errs, p95));
        }

        // 3. HikariCP pending connections per service
        String poolSql = "SELECT ServiceName AS node_id, max(Value) AS peak_pending "
                + "FROM " + db + ".otel_metrics_sum "
                + "WHERE ResourceAttributes['pulsetrace.tenant.id'] = {tenant_id:String} "
                + "AND MetricName = 'db.client.connections.pending_requests' "
                + "AND TimeUnix >= parseDateTimeBestEffort({from_ts:String}) "
                + "AND TimeUnix <= parseDateTimeBestEffort({to_ts:String}) "
                + (hasEnv ? "AND ResourceAttributes['deployment.environment'] = {environment:String} " : "")
                + "GROUP BY node_id FORMAT JSONEachRow";
        Map<String, Double> pendingByNode = new HashMap<>();
        for (JsonNode row : executeParameterized(poolSql, params)) {
            pendingByNode.put(row.path("node_id").asString(""), row.path("peak_pending").asDouble(0));
        }

        // 4. Sample slow/error traces per service
        String traceSql = "SELECT ServiceName AS node_id, TraceId AS trace_id "
                + "FROM " + db + ".otel_traces "
                + "WHERE ResourceAttributes['pulsetrace.tenant.id'] = {tenant_id:String} "
                + "AND Timestamp >= parseDateTimeBestEffort({from_ts:String}) "
                + "AND Timestamp <= parseDateTimeBestEffort({to_ts:String}) "
                + "AND (StatusCode = 'STATUS_CODE_ERROR' OR Duration >= 250000000) "
                + (hasEnv ? "AND ResourceAttributes['deployment.environment'] = {environment:String} " : "")
                + "ORDER BY Duration DESC LIMIT 200 FORMAT JSONEachRow";
        Map<String, List<String>> tracesByNode = new HashMap<>();
        for (JsonNode row : executeParameterized(traceSql, params)) {
            String nodeId = row.path("node_id").asString("");
            String tid = row.path("trace_id").asString("");
            if (!nodeId.isBlank() && !tid.isBlank()) {
                List<String> list = tracesByNode.computeIfAbsent(nodeId, k -> new ArrayList<>());
                if (!list.contains(tid) && list.size() < 5) {
                    list.add(tid);
                }
            }
        }

        // 5. Error exception types per service
        String errSql = "SELECT service_name AS node_id, exception_type AS fp "
                + "FROM " + db + ".otel_error_counts_1m "
                + "WHERE tenant_id = {tenant_id:String} "
                + "AND bucket_1m >= parseDateTimeBestEffort({from_ts:String}) "
                + "AND bucket_1m <= parseDateTimeBestEffort({to_ts:String}) "
                + (hasEnv ? "AND environment = {environment:String} " : "")
                + "GROUP BY node_id, fp ORDER BY sum(error_count) DESC LIMIT 200 FORMAT JSONEachRow";
        Map<String, List<String>> errorsByNode = new HashMap<>();
        for (JsonNode row : executeParameterized(errSql, params)) {
            String nodeId = row.path("node_id").asString("");
            String fp = row.path("fp").asString("");
            if (!nodeId.isBlank() && !fp.isBlank()) {
                List<String> list = errorsByNode.computeIfAbsent(nodeId, k -> new ArrayList<>());
                if (!list.contains(fp) && list.size() < 5) {
                    list.add(fp);
                }
            }
        }

        Map<String, RcaNodeSignalSummary> out = new LinkedHashMap<>();
        for (TopologyNodeDto node : nodes) {
            List<BucketMetric> buckets = bucketsByNode.getOrDefault(node.id(), List.of());
            buckets.sort(Comparator.comparing(BucketMetric::bucket));

            long totalReqs = node.requestCount();
            long totalErrs = node.errorCount();
            double baseP95 = node.p95LatencyMs();
            double peakP95 = node.p95LatencyMs();
            double baseErr = node.errorRate();
            double peakErr = node.errorRate();
            Instant onset = null;

            if (!buckets.isEmpty()) {
                List<Double> p95s = buckets.stream().map(BucketMetric::p95).sorted().toList();
                List<Double> errs = buckets.stream().map(BucketMetric::errorRatePct).sorted().toList();
                baseP95 = p95s.get(Math.max(0, (p95s.size() - 1) / 4));
                baseErr = errs.get(Math.max(0, (errs.size() - 1) / 4));
                peakP95 = p95s.get(p95s.size() - 1);
                peakErr = errs.get(errs.size() - 1);

                double latTrigger = Math.max(baseP95 * 1.8, baseP95 + 50.0);
                double errTrigger = Math.max(baseErr + 2.0, 1.0);
                for (BucketMetric b : buckets) {
                    if (b.p95() >= latTrigger || b.errorRatePct() >= errTrigger) {
                        onset = b.bucket();
                        break;
                    }
                }
            }

            out.put(node.id(), new RcaNodeSignalSummary(
                    node.id(),
                    node.nodeType(),
                    node.environment(),
                    onset,
                    baseP95,
                    peakP95,
                    baseErr,
                    peakErr,
                    pendingByNode.getOrDefault(node.id(), 0.0),
                    totalReqs,
                    totalErrs,
                    tracesByNode.getOrDefault(node.id(), List.of()),
                    errorsByNode.getOrDefault(node.id(), List.of())
            ));
        }
        return out;
    }

    private record BucketMetric(Instant bucket, long reqs, long errs, double p95) {
        double errorRatePct() {
            return reqs > 0 ? (errs * 100.0) / reqs : 0.0;
        }
    }

    private List<JsonNode> executeParameterized(String sql, Map<String, String> params) {
        return queryExecutor.executeJsonEachRow(params != null ? params.get("tenantId") : null, sql, params);
    }

    private static Instant parseChInstant(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            if (raw.contains("T")) {
                return Instant.parse(raw.endsWith("Z") ? raw : raw + "Z");
            }
            return Instant.parse(raw.replace(" ", "T") + "Z");
        } catch (Exception e) {
            return null;
        }
    }

    private static String encode(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }
}
