package com.apm.platform.storage.clickhouse;

import com.apm.platform.storage.clickhouse.QueryBuilderDtos.*;
import com.apm.platform.storage.clickhouse.TelemetryDtos.SamplingMetadataDto;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.time.Instant;
import java.util.*;

/**
 * Safe structured query compiler and executor.
 * Never accepts arbitrary SQL; all tables, columns, aggregations, and operators are strictly allowlisted
 * and all filter values + tenant_id are parameterized in ClickHouse HTTP queries.
 */
@Service
public class ClickHouseQueryBuilderService {

    private static final Duration MAX_RANGE = Duration.ofDays(7);
    private static final Duration DEFAULT_RANGE = Duration.ofHours(24);
    private static final Set<String> ALLOWED_OPERATORS = Set.of("EQ", "NEQ", "CONTAINS");

    private final ClickHouseProperties props;
    private final ClickHouseQueryExecutor queryExecutor;

    @Autowired
    public ClickHouseQueryBuilderService(ClickHouseProperties props, ClickHouseQueryExecutor queryExecutor) {
        this.props = props;
        this.queryExecutor = queryExecutor;
    }

    public ClickHouseQueryBuilderService(ClickHouseProperties props, ObjectMapper objectMapper) {
        this(props, new ClickHouseQueryExecutor(props, objectMapper, (io.micrometer.core.instrument.MeterRegistry) null));
    }

    public QueryMetadataResponse getMetadata() {
        return new QueryMetadataResponse(
                List.of(
                        new DataSourceMetadataDto(
                                "SERVICE_RED",
                                "Service RED Rollups",
                                List.of(
                                        new MetricOptionDto("request_count", "Request Count", "req", List.of("SUM", "RATE")),
                                        new MetricOptionDto("error_count", "Error Count", "err", List.of("SUM", "RATE")),
                                        new MetricOptionDto("error_rate", "Error Rate (%)", "%", List.of("AVG")),
                                        new MetricOptionDto("avg_latency_ms", "Avg Latency (ms)", "ms", List.of("AVG")),
                                        new MetricOptionDto("p95_latency_ms", "P95 Latency (ms)", "ms", List.of("P95")),
                                        new MetricOptionDto("min_latency_ms", "Min Latency (ms)", "ms", List.of("MIN")),
                                        new MetricOptionDto("max_latency_ms", "Max Latency (ms)", "ms", List.of("MAX"))
                                ),
                                List.of("service_name", "environment", "time")),
                        new DataSourceMetadataDto(
                                "ERROR_COUNTS",
                                "Error Rollups",
                                List.of(
                                        new MetricOptionDto("error_count", "Error Count", "err", List.of("SUM", "RATE"))
                                ),
                                List.of("service_name", "environment", "exception_type", "time")),
                        new DataSourceMetadataDto(
                                "JVM_METRICS",
                                "JVM & Pool Metrics",
                                List.of(
                                        new MetricOptionDto("jvm_memory_used_bytes", "JVM Memory Used (MB)", "MB", List.of("AVG", "MAX", "MIN")),
                                        new MetricOptionDto("jvm_thread_count", "JVM Thread Count", "threads", List.of("AVG", "MAX")),
                                        new MetricOptionDto("jvm_cpu_utilization", "JVM CPU Utilization (%)", "%", List.of("AVG", "MAX"))
                                ),
                                List.of("service_name", "environment", "time"))
                ),
                List.of("EQ", "NEQ", "CONTAINS"));
    }

    public QueryExecutionResponse execute(UUID tenantId, QuerySpecRequest req) {
        if (req == null || req.dataSource() == null || req.metric() == null) {
            throw new IllegalArgumentException("dataSource and metric are required");
        }
        long t0 = System.currentTimeMillis();

        Instant end = req.to() != null ? req.to() : Instant.now();
        Instant start = req.from() != null ? req.from() : end.minus(DEFAULT_RANGE);
        if (start.isAfter(end)) {
            Instant tmp = start;
            start = end;
            end = tmp;
        }
        if (Duration.between(start, end).compareTo(MAX_RANGE) > 0) {
            start = end.minus(MAX_RANGE);
        }
        int limit = req.limit() != null ? Math.max(1, Math.min(100, req.limit())) : 50;
        double windowSeconds = Math.max(60.0, Duration.between(start, end).getSeconds());

        String ds = req.dataSource().trim().toUpperCase(Locale.ROOT);
        String metric = req.metric().trim().toLowerCase(Locale.ROOT);
        String agg = req.aggregation() != null ? req.aggregation().trim().toUpperCase(Locale.ROOT) : "SUM";
        List<String> groupBy = req.groupBy() != null ? req.groupBy() : List.of();
        List<QueryFilterDto> filters = req.filters() != null ? req.filters() : List.of();

        return switch (ds) {
            case "SERVICE_RED" -> executeServiceRed(tenantId, metric, agg, groupBy, filters, start, end, req.resolution(), limit, windowSeconds, t0);
            case "ERROR_COUNTS" -> executeErrorCounts(tenantId, metric, agg, groupBy, filters, start, end, req.resolution(), limit, windowSeconds, t0);
            case "JVM_METRICS" -> executeJvmMetrics(tenantId, metric, agg, groupBy, filters, start, end, limit, t0);
            default -> throw new IllegalArgumentException("Unsupported dataSource: " + req.dataSource());
        };
    }

    private QueryExecutionResponse executeServiceRed(
            UUID tenantId, String metric, String agg, List<String> groupBy, List<QueryFilterDto> filters,
            Instant start, Instant end, String resPref, int limit, double windowSeconds, long t0) {
        RollupCfg cfg = selectServiceRollup(start, end, resPref);
        String metricExpr = switch (metric) {
            case "request_count" -> "RATE".equals(agg)
                    ? "round(sum(request_count) / " + (windowSeconds / 60.0) + ", 2)"
                    : "sum(request_count)";
            case "error_count" -> "RATE".equals(agg)
                    ? "round(sum(error_count) / " + (windowSeconds / 60.0) + ", 2)"
                    : "sum(error_count)";
            case "error_rate" -> "if(sum(request_count) > 0, round((sum(error_count) * 100.0) / sum(request_count), 2), 0)";
            case "avg_latency_ms" -> "if(sum(request_count) > 0, round((sum(duration_sum_ns) / sum(request_count)) / 1000000.0, 2), 0)";
            case "p95_latency_ms" -> "round(quantileMerge(0.95)(p95_state) / 1000000.0, 2)";
            case "min_latency_ms" -> "round(min(duration_min_ns) / 1000000.0, 2)";
            case "max_latency_ms" -> "round(max(duration_max_ns) / 1000000.0, 2)";
            default -> throw new IllegalArgumentException("Unsupported SERVICE_RED metric: " + metric);
        };

        Map<String, String> allowedDims = Map.of(
                "service_name", "service_name",
                "environment", "environment",
                "time", cfg.bucketCol());
        return runAllowlistedQuery(
                cfg.table(), cfg.bucketCol(), cfg.floorFn(), "tenant_id",
                tenantId, metric, agg, metricExpr, groupBy, filters, allowedDims,
                start, end, limit, cfg.label(), "TAIL_SAMPLED_ROLLUP", t0);
    }

    private QueryExecutionResponse executeErrorCounts(
            UUID tenantId, String metric, String agg, List<String> groupBy, List<QueryFilterDto> filters,
            Instant start, Instant end, String resPref, int limit, double windowSeconds, long t0) {
        if (!"error_count".equals(metric)) {
            throw new IllegalArgumentException("Unsupported ERROR_COUNTS metric: " + metric);
        }
        boolean useHour = "1h".equalsIgnoreCase(resPref)
                || (!"1m".equalsIgnoreCase(resPref) && Duration.between(start, end).toHours() > 48);
        String table = useHour ? "otel_error_counts_1h" : "otel_error_counts_1m";
        String bucketCol = useHour ? "bucket_1h" : "bucket_1m";
        String floorFn = useHour ? "toStartOfHour" : "toStartOfMinute";
        String label = useHour ? "1h" : "1m";

        String metricExpr = "RATE".equals(agg)
                ? "round(sum(error_count) / " + (windowSeconds / 60.0) + ", 2)"
                : "sum(error_count)";

        Map<String, String> allowedDims = Map.of(
                "service_name", "service_name",
                "environment", "environment",
                "exception_type", "exception_type",
                "time", bucketCol);
        return runAllowlistedQuery(
                table, bucketCol, floorFn, "tenant_id",
                tenantId, metric, agg, metricExpr, groupBy, filters, allowedDims,
                start, end, limit, label, "TAIL_SAMPLED_ROLLUP", t0);
    }

    private QueryExecutionResponse executeJvmMetrics(
            UUID tenantId, String metric, String agg, List<String> groupBy, List<QueryFilterDto> filters,
            Instant start, Instant end, int limit, long t0) {
        String otelMetricName = switch (metric) {
            case "jvm_memory_used_bytes" -> "jvm.memory.used";
            case "jvm_thread_count" -> "jvm.thread.count";
            case "jvm_cpu_utilization" -> "jvm.cpu.recent_utilization";
            default -> throw new IllegalArgumentException("Unsupported JVM_METRICS metric: " + metric);
        };
        String aggFn = switch (agg) {
            case "AVG" -> "avg(Value)";
            case "MAX" -> "max(Value)";
            case "MIN" -> "min(Value)";
            default -> throw new IllegalArgumentException("Unsupported aggregation for JVM_METRICS: " + agg);
        };
        String valueExpr = switch (metric) {
            case "jvm_memory_used_bytes" -> "round(" + aggFn + " / 1048576.0, 2)";
            case "jvm_cpu_utilization" -> "round(" + aggFn + " * 100.0, 2)";
            default -> "round(" + aggFn + ", 2)";
        };

        Map<String, String> params = new LinkedHashMap<>();
        params.put("tenantId", tenantId.toString());
        params.put("from", start.toString());
        params.put("to", end.toString());
        params.put("metricName", otelMetricName);

        StringBuilder where = new StringBuilder(
                "ResourceAttributes['pulsetrace.tenant.id'] = {tenantId:String} "
                        + "AND MetricName = {metricName:String} "
                        + "AND TimeUnix >= parseDateTime64BestEffort({from:String}, 9) "
                        + "AND TimeUnix <= parseDateTime64BestEffort({to:String}, 9)");

        Map<String, String> allowedFilterCols = Map.of(
                "service_name", "ServiceName",
                "environment", "if(empty(ResourceAttributes['deployment.environment.name']), 'default', ResourceAttributes['deployment.environment.name'])");
        appendSafeFilters(where, params, filters, allowedFilterCols);

        Map<String, String> allowedDims = Map.of(
                "service_name", "ServiceName",
                "environment", "if(empty(ResourceAttributes['deployment.environment.name']), 'default', ResourceAttributes['deployment.environment.name'])",
                "time", "toStartOfMinute(TimeUnix)");

        return executeCompiledQuery(
                props.databaseName() + ".otel_metrics_gauge",
                where.toString(), params, metric, agg, valueExpr, groupBy, allowedDims,
                limit, "1m", "FULL_AGENT_JVM_METRICS", t0);
    }

    private QueryExecutionResponse runAllowlistedQuery(
            String table, String bucketCol, String floorFn, String tenantCol,
            UUID tenantId, String metric, String agg, String metricExpr,
            List<String> groupBy, List<QueryFilterDto> filters, Map<String, String> allowedDims,
            Instant start, Instant end, int limit, String resLabel, String population, long t0) {

        Map<String, String> params = new LinkedHashMap<>();
        params.put("tenantId", tenantId.toString());
        params.put("from", start.toString());
        params.put("to", end.toString());

        StringBuilder where = new StringBuilder(
                tenantCol + " = {tenantId:String} "
                        + "AND " + bucketCol + " >= " + floorFn + "(parseDateTime64BestEffort({from:String}, 9)) "
                        + "AND " + bucketCol + " <= parseDateTime64BestEffort({to:String}, 9)");

        Map<String, String> filterable = new LinkedHashMap<>(allowedDims);
        filterable.remove("time");
        appendSafeFilters(where, params, filters, filterable);

        return executeCompiledQuery(
                props.databaseName() + "." + table,
                where.toString(), params, metric, agg, metricExpr, groupBy, allowedDims,
                limit, resLabel, population, t0);
    }

    private QueryExecutionResponse executeCompiledQuery(
            String fqTable, String whereClause, Map<String, String> params,
            String metric, String agg, String metricExpr, List<String> groupBy, Map<String, String> allowedDims,
            int limit, String resLabel, String population, long t0) {

        List<String> selectCols = new ArrayList<>();
        List<String> groupCols = new ArrayList<>();
        boolean hasTime = false;
        List<String> labelDims = new ArrayList<>();

        for (String dim : groupBy) {
            if (dim == null || dim.isBlank()) continue;
            String key = dim.trim().toLowerCase(Locale.ROOT);
            String colExpr = allowedDims.get(key);
            if (colExpr == null) {
                throw new IllegalArgumentException("Unsupported groupBy dimension: " + dim);
            }
            if ("time".equals(key)) {
                hasTime = true;
                selectCols.add("toString(" + colExpr + ") AS time");
                groupCols.add(colExpr);
            } else {
                selectCols.add(colExpr + " AS " + key);
                groupCols.add(colExpr);
                labelDims.add(key);
            }
        }

        selectCols.add(metricExpr + " AS value");
        StringBuilder sql = new StringBuilder("SELECT ").append(String.join(", ", selectCols))
                .append(" FROM ").append(fqTable)
                .append(" WHERE ").append(whereClause);
        if (!groupCols.isEmpty()) {
            sql.append(" GROUP BY ").append(String.join(", ", groupCols));
        }
        if (hasTime) {
            sql.append(" ORDER BY time ASC");
        } else {
            sql.append(" ORDER BY value DESC");
        }
        sql.append(" LIMIT ").append(limit).append(" FORMAT JSON");

        JsonNode data = executeClickHouse(sql.toString(), params);
        List<Map<String, Object>> rows = new ArrayList<>();
        Double scalar = null;
        Map<String, List<String>> seriesTs = new LinkedHashMap<>();
        Map<String, List<Double>> seriesVals = new LinkedHashMap<>();

        for (JsonNode row : data) {
            Map<String, Object> map = new LinkedHashMap<>();
            row.properties().forEach(e -> {
                if (e.getValue().isNumber()) {
                    map.put(e.getKey(), e.getValue().asDouble());
                } else {
                    map.put(e.getKey(), e.getValue().asString(""));
                }
            });
            rows.add(map);
            double val = row.path("value").asDouble(0.0);
            if (scalar == null && groupCols.isEmpty()) {
                scalar = val;
            }
            if (hasTime) {
                String label = labelDims.isEmpty()
                        ? metric
                        : String.join(" / ", labelDims.stream().map(d -> row.path(d).asString("")).toList());
                seriesTs.computeIfAbsent(label, k -> new ArrayList<>()).add(row.path("time").asString(""));
                seriesVals.computeIfAbsent(label, k -> new ArrayList<>()).add(val);
            }
        }
        if (scalar == null && !rows.isEmpty()) {
            scalar = rows.stream().mapToDouble(r -> ((Number) r.getOrDefault("value", 0)).doubleValue()).sum();
            scalar = Math.round(scalar * 100.0) / 100.0;
        }

        List<QuerySeriesDto> series = new ArrayList<>();
        seriesTs.forEach((name, tsList) -> series.add(new QuerySeriesDto(name, tsList, seriesVals.get(name))));

        long elapsed = System.currentTimeMillis() - t0;
        String explanation = String.format("%s(%s) from %s grouped by [%s] at %s resolution (tenant-isolated)",
                agg, metric, fqTable, groupBy.isEmpty() ? "none" : String.join(", ", groupBy), resLabel);
        SamplingMetadataDto sampling = new SamplingMetadataDto(
                population, fqTable, "100% errors, 100% >=500ms, 25% baseline",
                !"FULL_AGENT_JVM_METRICS".equals(population), false, resLabel);

        return new QueryExecutionResponse(scalar, series, rows, explanation, elapsed, resLabel, sampling);
    }

    private static void appendSafeFilters(
            StringBuilder where, Map<String, String> params,
            List<QueryFilterDto> filters, Map<String, String> allowedFilterCols) {
        int idx = 0;
        for (QueryFilterDto f : filters) {
            if (f == null || f.field() == null || f.value() == null || f.value().isBlank()) continue;
            String colExpr = allowedFilterCols.get(f.field().trim().toLowerCase(Locale.ROOT));
            if (colExpr == null) {
                throw new IllegalArgumentException("Unsupported filter field: " + f.field());
            }
            String op = f.operator() != null ? f.operator().trim().toUpperCase(Locale.ROOT) : "EQ";
            if (!ALLOWED_OPERATORS.contains(op)) {
                throw new IllegalArgumentException("Unsupported filter operator: " + f.operator());
            }
            String paramName = "f" + (idx++);
            switch (op) {
                case "EQ" -> {
                    params.put(paramName, f.value().trim());
                    where.append(" AND ").append(colExpr).append(" = {").append(paramName).append(":String}");
                }
                case "NEQ" -> {
                    params.put(paramName, f.value().trim());
                    where.append(" AND ").append(colExpr).append(" != {").append(paramName).append(":String}");
                }
                case "CONTAINS" -> {
                    params.put(paramName, "%" + f.value().trim().toLowerCase(Locale.ROOT) + "%");
                    where.append(" AND lower(").append(colExpr).append(") LIKE {").append(paramName).append(":String}");
                }
            }
        }
    }

    private JsonNode executeClickHouse(String sql, Map<String, String> params) {
        return queryExecutor.executeJson(params != null ? params.get("tenantId") : null, sql, params);
    }

    private static RollupCfg selectServiceRollup(Instant start, Instant end, String resPref) {
        if ("1m".equalsIgnoreCase(resPref)) {
            return new RollupCfg("otel_service_red_1m", "bucket_1m", "toStartOfMinute", "1m");
        }
        if ("10m".equalsIgnoreCase(resPref)) {
            return new RollupCfg("otel_service_red_10m", "bucket_10m", "toStartOfTenMinutes", "10m");
        }
        if ("1h".equalsIgnoreCase(resPref)) {
            return new RollupCfg("otel_service_red_1h", "bucket_1h", "toStartOfHour", "1h");
        }
        long hours = Duration.between(start, end).toHours();
        if (hours <= 6) {
            return new RollupCfg("otel_service_red_1m", "bucket_1m", "toStartOfMinute", "1m");
        }
        if (hours <= 48) {
            return new RollupCfg("otel_service_red_10m", "bucket_10m", "toStartOfTenMinutes", "10m");
        }
        return new RollupCfg("otel_service_red_1h", "bucket_1h", "toStartOfHour", "1h");
    }

    private record RollupCfg(String table, String bucketCol, String floorFn, String label) {}
}
