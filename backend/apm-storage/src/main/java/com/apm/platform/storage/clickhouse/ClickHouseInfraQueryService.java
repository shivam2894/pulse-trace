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

@Service
public class ClickHouseInfraQueryService {

    private static final Duration MAX_RANGE = Duration.ofDays(7);
    private static final Duration DEFAULT_RANGE = Duration.ofHours(1);

    private final ClickHouseProperties props;
    private final ClickHouseQueryExecutor queryExecutor;

    @org.springframework.beans.factory.annotation.Autowired
    public ClickHouseInfraQueryService(ClickHouseProperties props, ClickHouseQueryExecutor queryExecutor) {
        this.props = props;
        this.queryExecutor = queryExecutor;
    }

    public ClickHouseInfraQueryService(ClickHouseProperties props, ObjectMapper objectMapper) {
        this(props, new ClickHouseQueryExecutor(props, objectMapper, (io.micrometer.core.instrument.MeterRegistry) null));
    }

    public List<HostSummaryDto> listHosts(UUID tenantId, String search, Instant from, Instant to) {
        TimeWindow w = clampWindow(from, to);
        Map<String, String> params = new LinkedHashMap<>();
        params.put("tenantId", tenantId.toString());
        params.put("from", w.from().toString());
        params.put("to", w.to().toString());

        StringBuilder where = new StringBuilder(
                "tenant_id = {tenantId:String} "
                        + "AND bucket_1m >= toStartOfMinute(parseDateTime64BestEffort({from:String}, 3)) "
                        + "AND bucket_1m <= parseDateTime64BestEffort({to:String}, 3)");
        if (search != null && !search.isBlank()) {
            params.put("search", search.trim());
            where.append(" AND positionCaseInsensitive(host_name, {search:String}) > 0");
        }

        String sql = "SELECT host_name, "
                + "ifNull(avgMergeIf(avg_val, metric_name = 'system.cpu.utilization'), 0) * 100 AS cpu_pct, "
                + "ifNull(avgMergeIf(avg_val, metric_name = 'system.memory.utilization'), 0) * 100 AS mem_pct, "
                + "ifNull(avgMergeIf(avg_val, metric_name = 'system.cpu.load_average.1m'), 0) AS load_1m, "
                + "ifNull(avgMergeIf(avg_val, metric_name = 'system.cpu.load_average.5m'), 0) AS load_5m, "
                + "ifNull(avgMergeIf(avg_val, metric_name = 'system.cpu.load_average.15m'), 0) AS load_15m, "
                + "countIf(metric_name = 'system.processes.count') AS proc_samples, "
                + "ifNull(avgMergeIf(avg_val, metric_name = 'system.processes.count'), 0) AS proc_cnt, "
                + "max(bucket_1m) AS last_seen "
                + "FROM apm_telemetry.otel_infra_host_1m "
                + "WHERE " + where + " "
                + "GROUP BY host_name "
                + "ORDER BY host_name ASC "
                + "LIMIT 100";

        Map<String, Map<String, Double>> hostCounterDeltas = queryHostCounterDeltas(where.toString(), params);

        Map<String, List<String>> servicesByHost = new LinkedHashMap<>();
        Map<String, Long> containersByHost = new LinkedHashMap<>();
        for (InfraServiceLinkDto link : listServiceLinks(tenantId, w.from(), w.to())) {
            servicesByHost.computeIfAbsent(link.hostName(), k -> new ArrayList<>());
            if (!link.serviceName().isBlank() && !servicesByHost.get(link.hostName()).contains(link.serviceName())) {
                servicesByHost.get(link.hostName()).add(link.serviceName());
            }
        }
        for (ContainerSummaryDto c : listContainers(tenantId, null, null, w.from(), w.to())) {
            containersByHost.merge(c.hostName(), 1L, Long::sum);
        }

        List<HostSummaryDto> hosts = new ArrayList<>();
        for (JsonNode row : executeQuery(sql, params)) {
            String hostName = row.path("host_name").asText("");
            Map<String, Double> deltas = hostCounterDeltas.getOrDefault(hostName, Map.of());
            long procSamples = row.path("proc_samples").asLong(0);
            Long procCount = procSamples > 0 ? row.path("proc_cnt").asLong(0) : null;
            hosts.add(new HostSummaryDto(
                    hostName,
                    round2(row.path("cpu_pct").asDouble(0)),
                    round2(row.path("mem_pct").asDouble(0)),
                    round2(row.path("load_1m").asDouble(0)),
                    round2(row.path("load_5m").asDouble(0)),
                    round2(row.path("load_15m").asDouble(0)),
                    round2(deltas.getOrDefault("system.disk.io", 0.0)),
                    round2(deltas.getOrDefault("system.network.io", 0.0)),
                    Math.round(deltas.getOrDefault("system.network.errors", 0.0)),
                    procCount,
                    containersByHost.getOrDefault(hostName, 0L),
                    servicesByHost.getOrDefault(hostName, List.of()),
                    parseInstant(row.path("last_seen").asText(null))
            ));
        }
        return hosts;
    }

    public List<InfraMetricPointDto> getHostMetrics(UUID tenantId, String hostName, Instant from, Instant to) {
        TimeWindow w = clampWindow(from, to);
        Map<String, String> params = new LinkedHashMap<>();
        params.put("tenantId", tenantId.toString());
        params.put("hostName", hostName);
        params.put("from", w.from().toString());
        params.put("to", w.to().toString());

        String sql = "SELECT bucket_1m, metric_name, "
                + "avgMerge(avg_val) AS avg_v, min(min_val) AS min_v, max(max_val) AS max_v "
                + "FROM apm_telemetry.otel_infra_host_1m "
                + "WHERE tenant_id = {tenantId:String} AND host_name = {hostName:String} "
                + "AND bucket_1m >= toStartOfMinute(parseDateTime64BestEffort({from:String}, 3)) "
                + "AND bucket_1m <= parseDateTime64BestEffort({to:String}, 3) "
                + "AND metric_name IN ('system.cpu.utilization', 'system.memory.utilization', 'system.cpu.load_average.1m', 'system.disk.io', 'system.network.io') "
                + "GROUP BY bucket_1m, metric_name "
                + "ORDER BY bucket_1m ASC "
                + "LIMIT 2000";

        List<InfraMetricPointDto> points = new ArrayList<>();
        Map<String, List<CounterBucket>> counterBucketsByMetric = new LinkedHashMap<>();
        for (JsonNode row : executeQuery(sql, params)) {
            String metric = row.path("metric_name").asText("");
            Instant ts = parseInstant(row.path("bucket_1m").asText(null));
            double minV = row.path("min_v").asDouble(0);
            double maxV = row.path("max_v").asDouble(0);
            if ("system.disk.io".equals(metric) || "system.network.io".equals(metric)) {
                counterBucketsByMetric.computeIfAbsent(metric, k -> new ArrayList<>())
                        .add(new CounterBucket(ts, minV, maxV));
            } else {
                double scale = metric.endsWith(".utilization") ? 100.0 : 1.0;
                points.add(new InfraMetricPointDto(
                        ts,
                        metric,
                        round2(row.path("avg_v").asDouble(0) * scale),
                        round2(minV * scale),
                        round2(maxV * scale)
                ));
            }
        }
        for (Map.Entry<String, List<CounterBucket>> entry : counterBucketsByMetric.entrySet()) {
            String metric = entry.getKey();
            List<CounterBucket> buckets = entry.getValue();
            List<Double> deltas = computeNonNegativeCounterDeltas(buckets);
            for (int i = 0; i < buckets.size(); i++) {
                double d = round2(deltas.get(i));
                points.add(new InfraMetricPointDto(buckets.get(i).timestamp(), metric, d, d, d));
            }
        }
        points.sort(Comparator.comparing(InfraMetricPointDto::timestamp));
        return points;
    }

    public List<ContainerSummaryDto> listContainers(UUID tenantId, String hostName, String search, Instant from, Instant to) {
        TimeWindow w = clampWindow(from, to);
        Map<String, String> params = new LinkedHashMap<>();
        params.put("tenantId", tenantId.toString());
        params.put("from", w.from().toString());
        params.put("to", w.to().toString());

        StringBuilder where = new StringBuilder(
                "tenant_id = {tenantId:String} "
                        + "AND bucket_1m >= toStartOfMinute(parseDateTime64BestEffort({from:String}, 3)) "
                        + "AND bucket_1m <= parseDateTime64BestEffort({to:String}, 3)");
        if (hostName != null && !hostName.isBlank()) {
            params.put("hostName", hostName.trim());
            where.append(" AND host_name = {hostName:String}");
        }
        if (search != null && !search.isBlank()) {
            params.put("search", search.trim());
            where.append(" AND (positionCaseInsensitive(container_name, {search:String}) > 0 OR positionCaseInsensitive(image_name, {search:String}) > 0)");
        }

        String sql = "SELECT container_id, container_name, host_name, any(image_name) AS image_name, "
                + "ifNull(avgMergeIf(avg_val, metric_name = 'container.cpu.utilization'), 0) * 100 AS cpu_pct, "
                + "ifNull(avgMergeIf(avg_val, metric_name = 'container.memory.percent'), 0) AS mem_pct, "
                + "ifNull(avgMergeIf(avg_val, metric_name = 'container.memory.usage.total'), 0) AS mem_bytes, "
                + "ifNull(maxIf(max_val, metric_name = 'container.memory.usage.limit'), 0) AS mem_limit, "
                + "max(bucket_1m) AS last_seen "
                + "FROM apm_telemetry.otel_infra_container_1m "
                + "WHERE " + where + " "
                + "GROUP BY container_id, container_name, host_name "
                + "ORDER BY container_name ASC "
                + "LIMIT 200";

        Map<String, Map<String, Double>> containerCounterDeltas = queryContainerCounterDeltas(where.toString(), params);

        Map<String, String> serviceByContainer = new LinkedHashMap<>();
        for (InfraServiceLinkDto link : listServiceLinks(tenantId, w.from(), w.to())) {
            if (!link.containerId().isBlank()) {
                serviceByContainer.putIfAbsent(link.containerId(), link.serviceName());
            }
            if (!link.containerName().isBlank()) {
                serviceByContainer.putIfAbsent(link.containerName(), link.serviceName());
            }
        }

        List<ContainerSummaryDto> containers = new ArrayList<>();
        for (JsonNode row : executeQuery(sql, params)) {
            String cid = row.path("container_id").asText("");
            String cname = row.path("container_name").asText("");
            String svc = serviceByContainer.getOrDefault(cid, serviceByContainer.getOrDefault(cname, ""));
            Map<String, Double> deltas = containerCounterDeltas.getOrDefault(cid, Map.of());
            long dropped = Math.round(
                    deltas.getOrDefault("container.network.io.usage.rx_dropped", 0.0)
                            + deltas.getOrDefault("container.network.io.usage.tx_dropped", 0.0));
            containers.add(new ContainerSummaryDto(
                    cid,
                    cname,
                    row.path("host_name").asText(""),
                    row.path("image_name").asText(""),
                    round2(row.path("cpu_pct").asDouble(0)),
                    round2(row.path("mem_pct").asDouble(0)),
                    row.path("mem_bytes").asDouble(0),
                    row.path("mem_limit").asDouble(0),
                    round2(deltas.getOrDefault("container.network.io.usage.rx_bytes", 0.0)),
                    round2(deltas.getOrDefault("container.network.io.usage.tx_bytes", 0.0)),
                    dropped,
                    svc,
                    parseInstant(row.path("last_seen").asText(null))
            ));
        }
        return containers;
    }

    public List<InfraMetricPointDto> getContainerMetrics(UUID tenantId, String containerName, Instant from, Instant to) {
        TimeWindow w = clampWindow(from, to);
        Map<String, String> params = new LinkedHashMap<>();
        params.put("tenantId", tenantId.toString());
        params.put("containerName", containerName);
        params.put("from", w.from().toString());
        params.put("to", w.to().toString());

        String sql = "SELECT bucket_1m, metric_name, "
                + "avgMerge(avg_val) AS avg_v, min(min_val) AS min_v, max(max_val) AS max_v "
                + "FROM apm_telemetry.otel_infra_container_1m "
                + "WHERE tenant_id = {tenantId:String} AND (container_name = {containerName:String} OR container_id = {containerName:String}) "
                + "AND bucket_1m >= toStartOfMinute(parseDateTime64BestEffort({from:String}, 3)) "
                + "AND bucket_1m <= parseDateTime64BestEffort({to:String}, 3) "
                + "AND metric_name IN ('container.cpu.utilization', 'container.memory.percent', 'container.memory.usage.total', 'container.network.io.usage.rx_bytes', 'container.network.io.usage.tx_bytes') "
                + "GROUP BY bucket_1m, metric_name "
                + "ORDER BY bucket_1m ASC "
                + "LIMIT 2000";

        List<InfraMetricPointDto> points = new ArrayList<>();
        Map<String, List<CounterBucket>> counterBucketsByMetric = new LinkedHashMap<>();
        for (JsonNode row : executeQuery(sql, params)) {
            String metric = row.path("metric_name").asText("");
            Instant ts = parseInstant(row.path("bucket_1m").asText(null));
            double minV = row.path("min_v").asDouble(0);
            double maxV = row.path("max_v").asDouble(0);
            if ("system.disk.io".equals(metric) || "system.network.io".equals(metric)) {
                counterBucketsByMetric.computeIfAbsent(metric, k -> new ArrayList<>())
                        .add(new CounterBucket(ts, minV, maxV));
            } else {
                double scale = metric.endsWith(".utilization") ? 100.0 : 1.0;
                points.add(new InfraMetricPointDto(
                        ts,
                        metric,
                        round2(row.path("avg_v").asDouble(0) * scale),
                        round2(minV * scale),
                        round2(maxV * scale)
                ));
            }
        }
        for (Map.Entry<String, List<CounterBucket>> entry : counterBucketsByMetric.entrySet()) {
            String metric = entry.getKey();
            List<CounterBucket> buckets = entry.getValue();
            List<Double> deltas = computeNonNegativeCounterDeltas(buckets);
            for (int i = 0; i < buckets.size(); i++) {
                double d = round2(deltas.get(i));
                points.add(new InfraMetricPointDto(buckets.get(i).timestamp(), metric, d, d, d));
            }
        }
        points.sort(Comparator.comparing(InfraMetricPointDto::timestamp));
        return points;
    }

    public InfraTopologyDto getInfraTopology(UUID tenantId, Instant from, Instant to) {
        TimeWindow w = clampWindow(from, to);
        return new InfraTopologyDto(
                listHosts(tenantId, null, w.from(), w.to()),
                listContainers(tenantId, null, null, w.from(), w.to()),
                listServiceLinks(tenantId, w.from(), w.to())
        );
    }

    public List<InfraServiceLinkDto> listServiceLinks(UUID tenantId, Instant from, Instant to) {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("tenantId", tenantId.toString());
        params.put("from", from.toString());
        params.put("to", to.toString());

        String sql = "SELECT DISTINCT ServiceName AS service_name, "
                + "if(empty(ResourceAttributes['host.name']), 'local-host', ResourceAttributes['host.name']) AS host_name, "
                + "ResourceAttributes['container.id'] AS container_id, "
                + "ResourceAttributes['container.name'] AS container_name "
                + "FROM apm_telemetry.otel_traces "
                + "WHERE ResourceAttributes['pulsetrace.tenant.id'] = {tenantId:String} "
                + "AND Timestamp >= parseDateTime64BestEffort({from:String}, 9) "
                + "AND Timestamp <= parseDateTime64BestEffort({to:String}, 9) "
                + "LIMIT 200";

        List<InfraServiceLinkDto> links = new ArrayList<>();
        for (JsonNode row : executeQuery(sql, params)) {
            links.add(new InfraServiceLinkDto(
                    row.path("service_name").asText(""),
                    row.path("host_name").asText(""),
                    row.path("container_id").asText(""),
                    row.path("container_name").asText("")
            ));
        }
        return links;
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

    private static double round2(double val) {
        return Math.round(val * 100.0) / 100.0;
    }

    private Map<String, Map<String, Double>> queryHostCounterDeltas(String whereClause, Map<String, String> params) {
        String sql = "SELECT host_name, metric_name, bucket_1m, min(min_val) AS min_v, max(max_val) AS max_v "
                + "FROM apm_telemetry.otel_infra_host_1m "
                + "WHERE " + whereClause + " "
                + "AND metric_name IN ('system.disk.io', 'system.network.io', 'system.network.errors') "
                + "GROUP BY host_name, metric_name, bucket_1m "
                + "ORDER BY host_name ASC, metric_name ASC, bucket_1m ASC "
                + "LIMIT 10000";
        return aggregateCounterBuckets(sql, params, "host_name");
    }

    private Map<String, Map<String, Double>> queryContainerCounterDeltas(String whereClause, Map<String, String> params) {
        String sql = "SELECT container_id, metric_name, bucket_1m, min(min_val) AS min_v, max(max_val) AS max_v "
                + "FROM apm_telemetry.otel_infra_container_1m "
                + "WHERE " + whereClause + " "
                + "AND metric_name IN ("
                + "'container.network.io.usage.rx_bytes', "
                + "'container.network.io.usage.tx_bytes', "
                + "'container.network.io.usage.rx_dropped', "
                + "'container.network.io.usage.tx_dropped') "
                + "GROUP BY container_id, metric_name, bucket_1m "
                + "ORDER BY container_id ASC, metric_name ASC, bucket_1m ASC "
                + "LIMIT 20000";
        return aggregateCounterBuckets(sql, params, "container_id");
    }

    private Map<String, Map<String, Double>> aggregateCounterBuckets(
            String sql, Map<String, String> params, String entityCol) {
        Map<String, Map<String, List<CounterBucket>>> grouped = new LinkedHashMap<>();
        for (JsonNode row : executeQuery(sql, params)) {
            String entity = row.path(entityCol).asText("");
            String metric = row.path("metric_name").asText("");
            Instant ts = parseInstant(row.path("bucket_1m").asText(null));
            double minV = row.path("min_v").asDouble(0);
            double maxV = row.path("max_v").asDouble(0);
            grouped.computeIfAbsent(entity, k -> new LinkedHashMap<>())
                    .computeIfAbsent(metric, k -> new ArrayList<>())
                    .add(new CounterBucket(ts, minV, maxV));
        }
        Map<String, Map<String, Double>> result = new LinkedHashMap<>();
        for (Map.Entry<String, Map<String, List<CounterBucket>>> entityEntry : grouped.entrySet()) {
            Map<String, Double> metricTotals = new LinkedHashMap<>();
            for (Map.Entry<String, List<CounterBucket>> metricEntry : entityEntry.getValue().entrySet()) {
                double total = computeNonNegativeCounterDeltaTotal(metricEntry.getValue());
                metricTotals.put(metricEntry.getKey(), total);
            }
            result.put(entityEntry.getKey(), metricTotals);
        }
        return result;
    }

    public static List<Double> computeNonNegativeCounterDeltas(List<CounterBucket> buckets) {
        if (buckets == null || buckets.isEmpty()) {
            return List.of();
        }
        List<Double> deltas = new ArrayList<>(buckets.size());
        double prevMax = 0.0;
        for (int i = 0; i < buckets.size(); i++) {
            CounterBucket b = buckets.get(i);
            double delta;
            if (i == 0) {
                delta = Math.max(0.0, b.maxVal() - b.minVal());
            } else if (b.maxVal() >= prevMax) {
                delta = b.maxVal() - prevMax;
            } else {
                // Counter reset detected (new value < previous bucket max)
                delta = Math.max(0.0, b.maxVal() - b.minVal());
            }
            deltas.add(delta);
            prevMax = b.maxVal();
        }
        return deltas;
    }

    public static double computeNonNegativeCounterDeltaTotal(List<CounterBucket> buckets) {
        double sum = 0.0;
        for (double d : computeNonNegativeCounterDeltas(buckets)) {
            sum += d;
        }
        return sum;
    }

    public record CounterBucket(Instant timestamp, double minVal, double maxVal) {
    }

    private record TimeWindow(Instant from, Instant to) {
    }
}
