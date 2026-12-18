package com.apm.platform.storage.clickhouse;

import com.apm.platform.storage.clickhouse.TelemetryDtos.SamplingMetadataDto;
import com.apm.platform.storage.clickhouse.TelemetryDtos.TraceSummaryDto;
import com.apm.platform.storage.clickhouse.TopologyDtos.*;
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

@Service
public class ClickHouseTopologyService {

    private static final Duration MAX_RANGE = Duration.ofDays(7);
    private static final Duration DEFAULT_RANGE = Duration.ofHours(24);
    public static final String HEALTH_THRESHOLDS = "ERROR: errorRate >= 5%; DEGRADED: errorRate >= 1% or p95 >= 500ms; HEALTHY: otherwise";

    private final ClickHouseProperties props;
    private final ClickHouseQueryExecutor queryExecutor;

    @org.springframework.beans.factory.annotation.Autowired
    public ClickHouseTopologyService(ClickHouseProperties props, ClickHouseQueryExecutor queryExecutor) {
        this.props = props;
        this.queryExecutor = queryExecutor;
    }

    public ClickHouseTopologyService(ClickHouseProperties props, ObjectMapper objectMapper) {
        this(props, new ClickHouseQueryExecutor(props, objectMapper, (io.micrometer.core.instrument.MeterRegistry) null));
    }

    public TopologyGraphDto getTopology(
            UUID tenantId,
            String environment,
            String focusService,
            int depth,
            String dependencyType,
            String healthStatus,
            Instant from,
            Instant to) {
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
        double windowMinutes = Math.max(1.0, Duration.between(start, end).toSeconds() / 60.0);

        Map<String, String> params = new LinkedHashMap<>();
        params.put("tenantId", tenantId.toString());
        params.put("from", start.toString());
        params.put("to", end.toString());

        String envFilterRollup = "";
        String envFilterTraces = "";
        if (environment != null && !environment.isBlank()) {
            params.put("environment", environment.trim());
            envFilterRollup = " AND environment = {environment:String}";
            envFilterTraces = " AND (c.ResourceAttributes['deployment.environment.name'] = {environment:String} "
                    + "OR c.ResourceAttributes['pulsetrace.environment.id'] = {environment:String})";
        }

        String db = props.databaseName();

        // 1. Service nodes from tenant-leading otel_service_red_1m rollup
        String nodeSql = "SELECT service_name AS serviceName, environment, "
                + "sum(request_count) AS requestCount, sum(error_count) AS errorCount, "
                + "if(sum(request_count) > 0, round((sum(duration_sum_ns) / sum(request_count)) / 1000000.0, 2), 0) AS avgLatencyMs, "
                + "round(quantileMerge(0.95)(p95_state) / 1000000.0, 2) AS p95LatencyMs "
                + "FROM " + db + ".otel_service_red_1m "
                + "WHERE tenant_id = {tenantId:String} "
                + "AND bucket_1m >= toStartOfMinute(parseDateTime64BestEffort({from:String}, 9)) "
                + "AND bucket_1m <= parseDateTime64BestEffort({to:String}, 9)" + envFilterRollup + " "
                + "GROUP BY serviceName, environment LIMIT 200 FORMAT JSON";

        Map<String, TopologyNodeDto> nodeMap = new LinkedHashMap<>();
        for (JsonNode r : executeQuery(nodeSql, params)) {
            String svc = r.path("serviceName").asString();
            String env = r.path("environment").asString("default");
            long reqs = r.path("requestCount").asLong(0);
            long errs = r.path("errorCount").asLong(0);
            double errRate = reqs > 0 ? round2((errs * 100.0) / reqs) : 0.0;
            double avgMs = r.path("avgLatencyMs").asDouble(0.0);
            double p95Ms = r.path("p95LatencyMs").asDouble(0.0);
            double rpm = round2(reqs / windowMinutes);
            String health = computeHealth(reqs, errRate, p95Ms);
            nodeMap.put(svc, new TopologyNodeDto(svc, svc, "SERVICE", env, reqs, errs, errRate, rpm, avgMs, p95Ms, health));
        }

        // 2. Cross-service edges (deduplicated via SERVER/CONSUMER child -> parent join)
        String svcEdgeSql = "SELECT p.ServiceName AS source, c.ServiceName AS target, "
                + "if(empty(c.ResourceAttributes['deployment.environment.name']), 'default', c.ResourceAttributes['deployment.environment.name']) AS environment, "
                + "count() AS requestCount, countIf(c.StatusCode = 'Error') AS errorCount, "
                + "round(avg(c.Duration) / 1000000.0, 2) AS avgLatencyMs, "
                + "round(quantile(0.95)(c.Duration) / 1000000.0, 2) AS p95LatencyMs "
                + "FROM " + db + ".otel_traces AS c "
                + "INNER JOIN " + db + ".otel_traces AS p ON c.TraceId = p.TraceId AND c.ParentSpanId = p.SpanId "
                + "WHERE c.ResourceAttributes['pulsetrace.tenant.id'] = {tenantId:String} "
                + "AND p.ResourceAttributes['pulsetrace.tenant.id'] = {tenantId:String} "
                + "AND c.Timestamp >= parseDateTime64BestEffort({from:String}, 9) "
                + "AND c.Timestamp <= parseDateTime64BestEffort({to:String}, 9) "
                + "AND p.Timestamp >= parseDateTime64BestEffort({from:String}, 9) "
                + "AND p.Timestamp <= parseDateTime64BestEffort({to:String}, 9) "
                + "AND c.SpanKind IN ('Server', 'Consumer') "
                + "AND p.ServiceName != c.ServiceName" + envFilterTraces + " "
                + "GROUP BY source, target, environment LIMIT 300 FORMAT JSON";

        List<TopologyEdgeDto> allEdges = new ArrayList<>();
        Set<String> seenEdgeKeys = new HashSet<>();
        for (JsonNode r : executeQuery(svcEdgeSql, params)) {
            addEdge(r.path("source").asString(), r.path("target").asString(), r.path("environment").asString("default"),
                    "SERVICE", "http", r, windowMinutes, allEdges, seenEdgeKeys, nodeMap);
        }

        // 3. Infrastructure / External dependency edges from tenant-leading otel_service_edges_1m
        String infraEdgeSql = "SELECT source_service AS source, target_node AS target, environment, "
                + "dependency_type AS dependencyType, protocol, "
                + "sum(request_count) AS requestCount, sum(error_count) AS errorCount, "
                + "if(sum(request_count) > 0, round((sum(duration_sum_ns) / sum(request_count)) / 1000000.0, 2), 0) AS avgLatencyMs, "
                + "round(quantileMerge(0.95)(p95_state) / 1000000.0, 2) AS p95LatencyMs "
                + "FROM " + db + ".otel_service_edges_1m "
                + "WHERE tenant_id = {tenantId:String} "
                + "AND bucket_1m >= toStartOfMinute(parseDateTime64BestEffort({from:String}, 9)) "
                + "AND bucket_1m <= parseDateTime64BestEffort({to:String}, 9)" + envFilterRollup + " "
                + "GROUP BY source, target, environment, dependencyType, protocol LIMIT 300 FORMAT JSON";

        for (JsonNode r : executeQuery(infraEdgeSql, params)) {
            addEdge(r.path("source").asString(), r.path("target").asString(), r.path("environment").asString("default"),
                    r.path("dependencyType").asString("EXTERNAL"), r.path("protocol").asString("http"),
                    r, windowMinutes, allEdges, seenEdgeKeys, nodeMap);
        }

        // 4. Filter by dependencyType & healthStatus
        List<TopologyEdgeDto> filteredEdges = new ArrayList<>();
        for (TopologyEdgeDto e : allEdges) {
            if (dependencyType != null && !dependencyType.isBlank()
                    && !e.dependencyType().equalsIgnoreCase(dependencyType.trim())) {
                continue;
            }
            if (healthStatus != null && !healthStatus.isBlank()
                    && !e.health().equalsIgnoreCase(healthStatus.trim())) {
                continue;
            }
            filteredEdges.add(e);
        }

        // 5. Depth & focusService BFS filtering
        if (focusService != null && !focusService.isBlank() && nodeMap.containsKey(focusService.trim())) {
            int maxDepth = depth > 0 ? Math.min(5, depth) : Integer.MAX_VALUE;
            Set<String> keepNodes = bfsReachable(focusService.trim(), maxDepth, filteredEdges);
            filteredEdges = filteredEdges.stream()
                    .filter(e -> keepNodes.contains(e.source()) && keepNodes.contains(e.target()))
                    .toList();
            nodeMap.keySet().retainAll(keepNodes);
        } else if (dependencyType != null && !dependencyType.isBlank()) {
            Set<String> referenced = new HashSet<>();
            filteredEdges.forEach(e -> {
                referenced.add(e.source());
                referenced.add(e.target());
            });
            nodeMap.keySet().retainAll(referenced);
        }

        SamplingMetadataDto sampling = new SamplingMetadataDto(
                "TAIL_SAMPLED_TOPOLOGY",
                "otel_service_red_1m + otel_service_edges_1m + otel_traces",
                "100% errors, 100% >=500ms, 25% baseline",
                true,
                false,
                "1m");

        return new TopologyGraphDto(new ArrayList<>(nodeMap.values()), filteredEdges, HEALTH_THRESHOLDS, sampling);
    }

    public List<TraceSummaryDto> getRelatedTraces(
            UUID tenantId, String source, String target, String environment, Instant from, Instant to, int limit) {
        Instant end = to != null ? to : Instant.now();
        Instant start = from != null ? from : end.minus(DEFAULT_RANGE);
        int boundedLimit = Math.max(1, Math.min(25, limit));

        Map<String, String> params = new LinkedHashMap<>();
        params.put("tenantId", tenantId.toString());
        params.put("from", start.toString());
        params.put("to", end.toString());
        params.put("limit", String.valueOf(boundedLimit));

        StringBuilder where = new StringBuilder(
                "ResourceAttributes['pulsetrace.tenant.id'] = {tenantId:String} "
                        + "AND Timestamp >= parseDateTime64BestEffort({from:String}, 9) "
                        + "AND Timestamp <= parseDateTime64BestEffort({to:String}, 9)");
        if (source != null && !source.isBlank()) {
            params.put("source", source.trim());
            where.append(" AND ServiceName = {source:String}");
        }
        if (environment != null && !environment.isBlank()) {
            params.put("environment", environment.trim());
            where.append(" AND (ResourceAttributes['deployment.environment.name'] = {environment:String} "
                    + "OR ResourceAttributes['pulsetrace.environment.id'] = {environment:String})");
        }
        if (target != null && !target.isBlank()) {
            params.put("target", "%" + target.trim().toLowerCase(Locale.ROOT) + "%");
            where.append(" AND (lower(ServiceName) LIKE {target:String} "
                    + "OR lower(SpanAttributes['db.name']) LIKE {target:String} "
                    + "OR lower(SpanAttributes['db.system']) LIKE {target:String} "
                    + "OR lower(SpanAttributes['peer.service']) LIKE {target:String} "
                    + "OR lower(SpanAttributes['server.address']) LIKE {target:String})");
        }

        String db = props.databaseName();
        String sql = "SELECT TraceId AS traceId, "
                + "argMin(ServiceName, Timestamp) AS rootServiceName, "
                + "argMin(SpanName, Timestamp) AS rootSpanName, "
                + "argMin(if(empty(ResourceAttributes['deployment.environment.name']), 'default', ResourceAttributes['deployment.environment.name']), Timestamp) AS environment, "
                + "toString(min(Timestamp)) AS startTime, "
                + "round(max(Duration) / 1000000.0, 2) AS durationMs, "
                + "count() AS spanCount, "
                + "countIf(StatusCode = 'Error') AS errorCount, "
                + "argMin(SpanAttributes['http.request.method'], Timestamp) AS httpMethod, "
                + "argMin(SpanAttributes['http.route'], Timestamp) AS httpRoute, "
                + "argMin(SpanAttributes['http.response.status_code'], Timestamp) AS httpStatusCode "
                + "FROM " + db + ".otel_traces "
                + "WHERE " + where + " "
                + "GROUP BY TraceId ORDER BY min(Timestamp) DESC LIMIT {limit:Int32} FORMAT JSON";

        List<TraceSummaryDto> out = new ArrayList<>();
        for (JsonNode row : executeQuery(sql, params)) {
            out.add(new TraceSummaryDto(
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
                    emptyToNull(row.path("httpStatusCode").asString(""))));
        }
        return out;
    }

    private void addEdge(
            String source, String target, String env, String depType, String protocol,
            JsonNode row, double windowMinutes,
            List<TopologyEdgeDto> edges, Set<String> seenEdgeKeys, Map<String, TopologyNodeDto> nodeMap) {
        if (source == null || source.isBlank() || target == null || target.isBlank()) {
            return;
        }
        String edgeId = source + "->" + target + ":" + depType + ":" + env;
        if (!seenEdgeKeys.add(edgeId)) {
            return;
        }
        long reqs = row.path("requestCount").asLong(0);
        long errs = row.path("errorCount").asLong(0);
        double errRate = reqs > 0 ? round2((errs * 100.0) / reqs) : 0.0;
        double avgMs = row.path("avgLatencyMs").asDouble(0.0);
        double p95Ms = row.path("p95LatencyMs").asDouble(0.0);
        double rpm = round2(reqs / windowMinutes);
        String health = computeHealth(reqs, errRate, p95Ms);

        edges.add(new TopologyEdgeDto(edgeId, source, target, env, depType, protocol,
                reqs, errs, errRate, rpm, avgMs, p95Ms, health));

        nodeMap.putIfAbsent(source, new TopologyNodeDto(
                source, source, "SERVICE", env, reqs, errs, errRate, rpm, avgMs, p95Ms, health));
        nodeMap.putIfAbsent(target, new TopologyNodeDto(
                target, target, depType, env, reqs, errs, errRate, rpm, avgMs, p95Ms, health));
    }

    private static Set<String> bfsReachable(String root, int maxDepth, List<TopologyEdgeDto> edges) {
        Map<String, List<String>> adj = new HashMap<>();
        for (TopologyEdgeDto e : edges) {
            adj.computeIfAbsent(e.source(), k -> new ArrayList<>()).add(e.target());
            adj.computeIfAbsent(e.target(), k -> new ArrayList<>()).add(e.source());
        }
        Set<String> visited = new LinkedHashSet<>();
        Deque<Map.Entry<String, Integer>> queue = new ArrayDeque<>();
        visited.add(root);
        queue.add(Map.entry(root, 0));
        while (!queue.isEmpty()) {
            var cur = queue.poll();
            if (cur.getValue() >= maxDepth) continue;
            for (String next : adj.getOrDefault(cur.getKey(), List.of())) {
                if (visited.add(next)) {
                    queue.add(Map.entry(next, cur.getValue() + 1));
                }
            }
        }
        return visited;
    }

    public static String computeHealth(long reqs, double errorRate, double p95Ms) {
        if (reqs <= 0) return "UNKNOWN";
        if (errorRate >= 5.0) return "ERROR";
        if (errorRate >= 1.0 || p95Ms >= 500.0) return "DEGRADED";
        return "HEALTHY";
    }

    private JsonNode executeQuery(String sql, Map<String, String> params) {
        return queryExecutor.executeJson(params != null ? params.get("tenantId") : null, sql, params);
    }

    private static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }

    private static String emptyToNull(String s) {
        return (s == null || s.isBlank()) ? null : s;
    }
}
