package com.apm.platform.storage.clickhouse;

import com.apm.platform.storage.clickhouse.AlertStorageDtos.*;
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
 * Parameterized ClickHouse query service for Phase 7 threshold and dynamic baseline alerting.
 * Uses strictly allowlisted signal definitions and parameterized tenant/service/environment filters.
 */
@Service
public class ClickHouseAlertQueryService {

    private static final DateTimeFormatter CH_TIME_FORMAT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneOffset.UTC);

    public static final List<AlertSignalDefinition> SUPPORTED_SIGNALS = List.of(
            new AlertSignalDefinition("REQUEST_RATE", "Request Rate", "req/min", "RED", "otel_service_red_1m", "Incoming request throughput per minute"),
            new AlertSignalDefinition("ERROR_RATE", "Error Rate", "%", "RED", "otel_service_red_1m", "Percentage of requests failing with error status"),
            new AlertSignalDefinition("P95_LATENCY_MS", "P95 Latency", "ms", "RED", "otel_service_red_1m", "95th percentile server request duration"),
            new AlertSignalDefinition("P99_LATENCY_MS", "P99 Latency", "ms", "RED", "otel_traces", "99th percentile server span duration"),
            new AlertSignalDefinition("JVM_HEAP_UTILIZATION_PCT", "JVM Heap Utilization", "%", "JVM", "otel_metrics_sum", "Heap used / heap limit percentage"),
            new AlertSignalDefinition("JVM_GC_PAUSE_AVG_MS", "JVM GC Pause Avg", "ms", "JVM", "otel_metrics_histogram", "Average GC pause duration from jvm.gc.duration"),
            new AlertSignalDefinition("JVM_THREAD_COUNT", "JVM Thread Count", "threads", "JVM", "otel_metrics_sum", "Live JVM thread count"),
            new AlertSignalDefinition("HIKARI_POOL_USAGE_PCT", "HikariCP Pool Usage", "%", "POOL", "otel_metrics_sum", "Active / max DB connection pool utilization"),
            new AlertSignalDefinition("HIKARI_PENDING_THREADS", "HikariCP Pending Threads", "threads", "POOL", "otel_metrics_sum", "Threads waiting for a DB connection"),
            new AlertSignalDefinition("DB_P95_LATENCY_MS", "Database P95 Latency", "ms", "DATABASE", "otel_service_edges_1m", "95th percentile latency to downstream databases"),
            new AlertSignalDefinition("DB_ERROR_RATE_PCT", "Database Error Rate", "%", "DATABASE", "otel_service_edges_1m", "Error percentage on downstream database calls"),
            new AlertSignalDefinition("HOST_CPU_UTILIZATION_PCT", "Host CPU Utilization", "%", "INFRA", "otel_infra_host_1m", "Host CPU utilization percentage"),
            new AlertSignalDefinition("HOST_MEMORY_USAGE_PCT", "Host Memory Utilization", "%", "INFRA", "otel_infra_host_1m", "Host physical memory utilization percentage"),
            new AlertSignalDefinition("CONTAINER_CPU_UTILIZATION_PCT", "Container CPU Utilization", "%", "INFRA", "otel_infra_container_1m", "Docker container CPU utilization percentage"),
            new AlertSignalDefinition("CONTAINER_MEMORY_USAGE_PCT", "Container Memory Utilization", "%", "INFRA", "otel_infra_container_1m", "Docker container memory usage percentage"),
            new AlertSignalDefinition("LOG_ERROR_RATE_PER_MIN", "Log Error Rate", "logs/min", "LOGS", "otel_logs_volume_1m", "ERROR and FATAL log entries per minute"),
            new AlertSignalDefinition("RUM_LCP_P75_MS", "RUM LCP P75", "ms", "RUM", "rum_vitals_1m", "75th percentile Largest Contentful Paint"),
            new AlertSignalDefinition("RUM_INP_P75_MS", "RUM INP P75", "ms", "RUM", "rum_vitals_1m", "75th percentile Interaction to Next Paint"),
            new AlertSignalDefinition("RUM_CLS_P75", "RUM CLS P75", "score", "RUM", "rum_vitals_1m", "75th percentile Cumulative Layout Shift"),
            new AlertSignalDefinition("RUM_JS_ERROR_RATE_PCT", "RUM JS Error Rate", "%", "RUM", "rum_events", "Browser JavaScript errors per 100 page loads"),
            new AlertSignalDefinition("SYNTHETIC_FAILURE_RATE", "Synthetic Failure Rate", "%", "SYNTHETICS", "synthetic_runs", "Percentage of failed synthetic monitor runs"),
            new AlertSignalDefinition("SYNTHETIC_P95_LATENCY_MS", "Synthetic P95 Latency", "ms", "SYNTHETICS", "synthetic_runs", "95th percentile synthetic monitor response latency"),
            new AlertSignalDefinition("DBM_ORACLE_SESSION_UTILIZATION_PCT", "Oracle Session Utilization", "%", "DBM", "otel_dbm_metrics_1m", "Active Oracle sessions vs configured session limit"),
            new AlertSignalDefinition("DBM_ORACLE_TABLESPACE_USED_PCT", "Oracle Tablespace Used", "%", "DBM", "otel_dbm_metrics_1m", "Allocated Oracle tablespace storage utilization"),
            new AlertSignalDefinition("DBM_ORACLE_BLOCKING_SESSIONS", "Oracle Blocking Sessions", "sessions", "DBM", "otel_dbm_metrics_1m", "Count of Oracle sessions blocking other sessions"),
            new AlertSignalDefinition("DBM_SQLSERVER_BLOCKED_REQUESTS", "SQL Server Blocked Requests", "requests", "DBM", "otel_dbm_metrics_1m", "Active SQL Server requests waiting on locks"),
            new AlertSignalDefinition("DBM_SQLSERVER_IO_LATENCY_MS", "SQL Server I/O Latency", "ms", "DBM", "otel_dbm_metrics_1m", "Average SQL Server file I/O stall latency"),
            new AlertSignalDefinition("DBM_MONGODB_CONNECTION_UTILIZATION_PCT", "MongoDB Connection Utilization", "%", "DBM", "otel_dbm_metrics_1m", "Current MongoDB connections vs available limit"),
            new AlertSignalDefinition("DBM_MONGODB_REPLICATION_LAG_SEC", "MongoDB Replication Lag", "s", "DBM", "otel_dbm_metrics_1m", "Maximum secondary replication lag in seconds"),
            new AlertSignalDefinition("DBM_MONGODB_WT_CACHE_USED_PCT", "MongoDB WiredTiger Cache Used", "%", "DBM", "otel_dbm_metrics_1m", "WiredTiger cache utilization percentage")
    );

    private static final Map<String, String[]> DBM_SIGNAL_METRICS = Map.of(
            "DBM_ORACLE_SESSION_UTILIZATION_PCT", new String[]{"ORACLE", "session_utilization_pct"},
            "DBM_ORACLE_TABLESPACE_USED_PCT", new String[]{"ORACLE", "tablespace_used_pct"},
            "DBM_ORACLE_BLOCKING_SESSIONS", new String[]{"ORACLE", "blocking_sessions"},
            "DBM_SQLSERVER_BLOCKED_REQUESTS", new String[]{"SQLSERVER", "blocked_requests"},
            "DBM_SQLSERVER_IO_LATENCY_MS", new String[]{"SQLSERVER", "io_latency_ms"},
            "DBM_MONGODB_CONNECTION_UTILIZATION_PCT", new String[]{"MONGODB", "connection_utilization_pct"},
            "DBM_MONGODB_REPLICATION_LAG_SEC", new String[]{"MONGODB", "replication_lag_sec"},
            "DBM_MONGODB_WT_CACHE_USED_PCT", new String[]{"MONGODB", "wt_cache_used_pct"}
    );

    private static final Set<String> ALLOWED_SIGNAL_IDS;

    static {
        Set<String> ids = new HashSet<>();
        for (AlertSignalDefinition def : SUPPORTED_SIGNALS) {
            ids.add(def.id());
        }
        ALLOWED_SIGNAL_IDS = Set.copyOf(ids);
    }

    private final ClickHouseProperties props;
    private final ClickHouseQueryExecutor queryExecutor;

    @org.springframework.beans.factory.annotation.Autowired
    public ClickHouseAlertQueryService(ClickHouseProperties props, ClickHouseQueryExecutor queryExecutor) {
        this.props = props;
        this.queryExecutor = queryExecutor;
    }

    public ClickHouseAlertQueryService(ClickHouseProperties props, ObjectMapper objectMapper) {
        this(props, new ClickHouseQueryExecutor(props, objectMapper, (io.micrometer.core.instrument.MeterRegistry) null));
    }

    public List<AlertSignalDefinition> listSupportedSignals() {
        return SUPPORTED_SIGNALS;
    }

    public boolean isSupportedSignal(String signal) {
        return signal != null && ALLOWED_SIGNAL_IDS.contains(signal);
    }

    public AlertMetricEvaluationData fetchMetricData(
            UUID tenantId,
            String signal,
            String serviceName,
            String environment,
            int evaluationWindowSeconds,
            int historyHours,
            Instant now
    ) {
        if (!isSupportedSignal(signal)) {
            throw new IllegalArgumentException("Unsupported alert signal: " + signal);
        }
        Instant evalEnd = now != null ? now : Instant.now();
        Instant evalStart = evalEnd.minusSeconds(Math.max(60, evaluationWindowSeconds));
        Instant historyStart = evalEnd.minus(Duration.ofHours(Math.max(1, historyHours)));

        Map<String, String> params = new LinkedHashMap<>();
        params.put("tenant_id", tenantId.toString());
        params.put("eval_start", CH_TIME_FORMAT.format(evalStart));
        params.put("eval_end", CH_TIME_FORMAT.format(evalEnd));
        params.put("hist_start", CH_TIME_FORMAT.format(historyStart));
        if (serviceName != null && !serviceName.isBlank()) {
            params.put("service_name", serviceName.trim());
        }
        if (environment != null && !environment.isBlank()) {
            params.put("environment", environment.trim());
        }

        String currentSql = buildAggregateSql(signal, serviceName, environment, "eval_start", "eval_end");
        List<JsonNode> currentRows = executeParameterized(currentSql, params);
        Double currentVal = null;
        long currentSamples = 0;
        if (!currentRows.isEmpty()) {
            JsonNode row = currentRows.get(0);
            long samples = row.path("samples").asLong(0);
            if (samples > 0 && !row.path("val").isNull()) {
                double v = row.path("val").asDouble();
                if (Double.isFinite(v)) {
                    currentVal = v;
                    currentSamples = samples;
                }
            }
        }

        List<TimeBucketPoint> history = List.of();
        if (historyHours > 0) {
            String historySql = buildBucketedSql(signal, serviceName, environment);
            List<JsonNode> histRows = executeParameterized(historySql, params);
            List<TimeBucketPoint> pts = new ArrayList<>(histRows.size());
            for (JsonNode r : histRows) {
                long samples = r.path("samples").asLong(0);
                if (samples <= 0 || r.path("val").isNull()) {
                    continue;
                }
                double val = r.path("val").asDouble();
                if (!Double.isFinite(val)) {
                    continue;
                }
                Instant bucket = parseChInstant(r.path("bucket").asString());
                if (bucket != null) {
                    pts.add(new TimeBucketPoint(bucket, val, samples));
                }
            }
            history = pts;
        }

        return new AlertMetricEvaluationData(signal, currentVal, currentSamples, history);
    }

    private String buildAggregateSql(String signal, String serviceName, String environment, String startParam, String endParam) {
        String db = props.databaseName();
        boolean hasSvc = serviceName != null && !serviceName.isBlank();
        boolean hasEnv = environment != null && !environment.isBlank();

        return switch (signal) {
            case "REQUEST_RATE" -> {
                String where = "tenant_id = {tenant_id:String} AND bucket_1m >= parseDateTimeBestEffort({" + startParam + ":String}) AND bucket_1m <= parseDateTimeBestEffort({" + endParam + ":String})"
                        + (hasSvc ? " AND service_name = {service_name:String}" : "")
                        + (hasEnv ? " AND environment = {environment:String}" : "");
                yield "SELECT sum(request_count) AS samples, "
                        + "sum(request_count) / greatest(1.0, dateDiff('minute', parseDateTimeBestEffort({" + startParam + ":String}), parseDateTimeBestEffort({" + endParam + ":String}))) AS val "
                        + "FROM " + db + ".otel_service_red_1m WHERE " + where + " FORMAT JSONEachRow";
            }
            case "ERROR_RATE" -> {
                String where = "tenant_id = {tenant_id:String} AND bucket_1m >= parseDateTimeBestEffort({" + startParam + ":String}) AND bucket_1m <= parseDateTimeBestEffort({" + endParam + ":String})"
                        + (hasSvc ? " AND service_name = {service_name:String}" : "")
                        + (hasEnv ? " AND environment = {environment:String}" : "");
                yield "SELECT sum(request_count) AS samples, "
                        + "if(sum(request_count) > 0, (sum(error_count) * 100.0) / sum(request_count), 0.0) AS val "
                        + "FROM " + db + ".otel_service_red_1m WHERE " + where + " FORMAT JSONEachRow";
            }
            case "P95_LATENCY_MS" -> {
                String where = "tenant_id = {tenant_id:String} AND bucket_1m >= parseDateTimeBestEffort({" + startParam + ":String}) AND bucket_1m <= parseDateTimeBestEffort({" + endParam + ":String})"
                        + (hasSvc ? " AND service_name = {service_name:String}" : "")
                        + (hasEnv ? " AND environment = {environment:String}" : "");
                yield "SELECT sum(request_count) AS samples, "
                        + "quantileMerge(0.95)(p95_state) / 1000000.0 AS val "
                        + "FROM " + db + ".otel_service_red_1m WHERE " + where + " FORMAT JSONEachRow";
            }
            case "P99_LATENCY_MS" -> {
                String where = "ResourceAttributes['pulsetrace.tenant.id'] = {tenant_id:String} AND SpanKind = 'SPAN_KIND_SERVER' "
                        + "AND Timestamp >= parseDateTimeBestEffort({" + startParam + ":String}) AND Timestamp <= parseDateTimeBestEffort({" + endParam + ":String})"
                        + (hasSvc ? " AND ServiceName = {service_name:String}" : "")
                        + (hasEnv ? " AND ResourceAttributes['deployment.environment'] = {environment:String}" : "");
                yield "SELECT count() AS samples, quantile(0.99)(Duration / 1000000.0) AS val "
                        + "FROM " + db + ".otel_traces WHERE " + where + " FORMAT JSONEachRow";
            }
            case "JVM_HEAP_UTILIZATION_PCT" -> {
                String where = "ResourceAttributes['pulsetrace.tenant.id'] = {tenant_id:String} "
                        + "AND TimeUnix >= parseDateTimeBestEffort({" + startParam + ":String}) AND TimeUnix <= parseDateTimeBestEffort({" + endParam + ":String}) "
                        + "AND MetricName IN ('jvm.memory.used', 'jvm.memory.limit') "
                        + "AND Attributes['jvm.memory.type'] = 'heap'"
                        + (hasSvc ? " AND ServiceName = {service_name:String}" : "")
                        + (hasEnv ? " AND ResourceAttributes['deployment.environment'] = {environment:String}" : "");
                yield "SELECT count() AS samples, "
                        + "if(avgIf(Value, MetricName = 'jvm.memory.limit') > 0, "
                        + "(avgIf(Value, MetricName = 'jvm.memory.used') * 100.0) / avgIf(Value, MetricName = 'jvm.memory.limit'), 0.0) AS val "
                        + "FROM " + db + ".otel_metrics_sum WHERE " + where + " FORMAT JSONEachRow";
            }
            case "JVM_GC_PAUSE_AVG_MS" -> {
                String where = "ResourceAttributes['pulsetrace.tenant.id'] = {tenant_id:String} "
                        + "AND TimeUnix >= parseDateTimeBestEffort({" + startParam + ":String}) AND TimeUnix <= parseDateTimeBestEffort({" + endParam + ":String}) "
                        + "AND MetricName = 'jvm.gc.duration'"
                        + (hasSvc ? " AND ServiceName = {service_name:String}" : "")
                        + (hasEnv ? " AND ResourceAttributes['deployment.environment'] = {environment:String}" : "");
                yield "SELECT sum(Count) AS samples, "
                        + "if(sum(Count) > 0, (sum(Sum) / sum(Count)) * 1000.0, 0.0) AS val "
                        + "FROM " + db + ".otel_metrics_histogram WHERE " + where + " FORMAT JSONEachRow";
            }
            case "JVM_THREAD_COUNT" -> {
                String where = "ResourceAttributes['pulsetrace.tenant.id'] = {tenant_id:String} "
                        + "AND TimeUnix >= parseDateTimeBestEffort({" + startParam + ":String}) AND TimeUnix <= parseDateTimeBestEffort({" + endParam + ":String}) "
                        + "AND MetricName = 'jvm.thread.count'"
                        + (hasSvc ? " AND ServiceName = {service_name:String}" : "")
                        + (hasEnv ? " AND ResourceAttributes['deployment.environment'] = {environment:String}" : "");
                yield "SELECT count() AS samples, avg(Value) AS val FROM " + db + ".otel_metrics_sum WHERE " + where + " FORMAT JSONEachRow";
            }
            case "HIKARI_POOL_USAGE_PCT" -> {
                String where = "ResourceAttributes['pulsetrace.tenant.id'] = {tenant_id:String} "
                        + "AND TimeUnix >= parseDateTimeBestEffort({" + startParam + ":String}) AND TimeUnix <= parseDateTimeBestEffort({" + endParam + ":String}) "
                        + "AND MetricName IN ('db.client.connections.usage', 'db.client.connections.max')"
                        + (hasSvc ? " AND ServiceName = {service_name:String}" : "")
                        + (hasEnv ? " AND ResourceAttributes['deployment.environment'] = {environment:String}" : "");
                yield "SELECT count() AS samples, "
                        + "if(avgIf(Value, MetricName = 'db.client.connections.max') > 0, "
                        + "(avgIf(Value, MetricName = 'db.client.connections.usage' AND Attributes['state'] = 'used') * 100.0) / avgIf(Value, MetricName = 'db.client.connections.max'), 0.0) AS val "
                        + "FROM " + db + ".otel_metrics_sum WHERE " + where + " FORMAT JSONEachRow";
            }
            case "HIKARI_PENDING_THREADS" -> {
                String where = "ResourceAttributes['pulsetrace.tenant.id'] = {tenant_id:String} "
                        + "AND TimeUnix >= parseDateTimeBestEffort({" + startParam + ":String}) AND TimeUnix <= parseDateTimeBestEffort({" + endParam + ":String}) "
                        + "AND MetricName = 'db.client.connections.pending_requests'"
                        + (hasSvc ? " AND ServiceName = {service_name:String}" : "")
                        + (hasEnv ? " AND ResourceAttributes['deployment.environment'] = {environment:String}" : "");
                yield "SELECT count() AS samples, avg(Value) AS val FROM " + db + ".otel_metrics_sum WHERE " + where + " FORMAT JSONEachRow";
            }
            case "DB_P95_LATENCY_MS" -> {
                String where = "tenant_id = {tenant_id:String} AND dependency_type = 'DATABASE' "
                        + "AND bucket_1m >= parseDateTimeBestEffort({" + startParam + ":String}) AND bucket_1m <= parseDateTimeBestEffort({" + endParam + ":String})"
                        + (hasSvc ? " AND source_service = {service_name:String}" : "")
                        + (hasEnv ? " AND environment = {environment:String}" : "");
                yield "SELECT sum(request_count) AS samples, quantileMerge(0.95)(p95_state) / 1000000.0 AS val "
                        + "FROM " + db + ".otel_service_edges_1m WHERE " + where + " FORMAT JSONEachRow";
            }
            case "DB_ERROR_RATE_PCT" -> {
                String where = "tenant_id = {tenant_id:String} AND dependency_type = 'DATABASE' "
                        + "AND bucket_1m >= parseDateTimeBestEffort({" + startParam + ":String}) AND bucket_1m <= parseDateTimeBestEffort({" + endParam + ":String})"
                        + (hasSvc ? " AND source_service = {service_name:String}" : "")
                        + (hasEnv ? " AND environment = {environment:String}" : "");
                yield "SELECT sum(request_count) AS samples, "
                        + "if(sum(request_count) > 0, (sum(error_count) * 100.0) / sum(request_count), 0.0) AS val "
                        + "FROM " + db + ".otel_service_edges_1m WHERE " + where + " FORMAT JSONEachRow";
            }
            case "HOST_CPU_UTILIZATION_PCT" -> {
                String where = "tenant_id = {tenant_id:String} AND metric_name = 'system.cpu.utilization' "
                        + "AND bucket_1m >= parseDateTimeBestEffort({" + startParam + ":String}) AND bucket_1m <= parseDateTimeBestEffort({" + endParam + ":String})"
                        + (hasSvc ? " AND host_name = {service_name:String}" : "");
                yield "SELECT sum(sample_count) AS samples, avgMerge(avg_val) * 100.0 AS val "
                        + "FROM " + db + ".otel_infra_host_1m WHERE " + where + " FORMAT JSONEachRow";
            }
            case "HOST_MEMORY_USAGE_PCT" -> {
                String where = "tenant_id = {tenant_id:String} AND metric_name = 'system.memory.utilization' "
                        + "AND bucket_1m >= parseDateTimeBestEffort({" + startParam + ":String}) AND bucket_1m <= parseDateTimeBestEffort({" + endParam + ":String})"
                        + (hasSvc ? " AND host_name = {service_name:String}" : "");
                yield "SELECT sum(sample_count) AS samples, avgMerge(avg_val) * 100.0 AS val "
                        + "FROM " + db + ".otel_infra_host_1m WHERE " + where + " FORMAT JSONEachRow";
            }
            case "CONTAINER_CPU_UTILIZATION_PCT" -> {
                String where = "tenant_id = {tenant_id:String} AND metric_name = 'container.cpu.utilization' "
                        + "AND bucket_1m >= parseDateTimeBestEffort({" + startParam + ":String}) AND bucket_1m <= parseDateTimeBestEffort({" + endParam + ":String})"
                        + (hasSvc ? " AND container_name = {service_name:String}" : "");
                yield "SELECT sum(sample_count) AS samples, avgMerge(avg_val) * 100.0 AS val "
                        + "FROM " + db + ".otel_infra_container_1m WHERE " + where + " FORMAT JSONEachRow";
            }
            case "CONTAINER_MEMORY_USAGE_PCT" -> {
                String where = "tenant_id = {tenant_id:String} AND metric_name = 'container.memory.percent' "
                        + "AND bucket_1m >= parseDateTimeBestEffort({" + startParam + ":String}) AND bucket_1m <= parseDateTimeBestEffort({" + endParam + ":String})"
                        + (hasSvc ? " AND container_name = {service_name:String}" : "");
                yield "SELECT sum(sample_count) AS samples, avgMerge(avg_val) AS val "
                        + "FROM " + db + ".otel_infra_container_1m WHERE " + where + " FORMAT JSONEachRow";
            }
            case "LOG_ERROR_RATE_PER_MIN" -> {
                String where = "tenant_id = {tenant_id:String} AND severity_text IN ('ERROR', 'FATAL') "
                        + "AND bucket_1m >= parseDateTimeBestEffort({" + startParam + ":String}) AND bucket_1m <= parseDateTimeBestEffort({" + endParam + ":String})"
                        + (hasSvc ? " AND service_name = {service_name:String}" : "")
                        + (hasEnv ? " AND environment = {environment:String}" : "");
                yield "SELECT sum(log_count) AS samples, "
                        + "sum(log_count) / greatest(1.0, dateDiff('minute', parseDateTimeBestEffort({" + startParam + ":String}), parseDateTimeBestEffort({" + endParam + ":String}))) AS val "
                        + "FROM " + db + ".otel_logs_volume_1m WHERE " + where + " FORMAT JSONEachRow";
            }
            case "RUM_LCP_P75_MS", "RUM_INP_P75_MS", "RUM_CLS_P75" -> {
                String vital = signal.equals("RUM_LCP_P75_MS") ? "LCP" : (signal.equals("RUM_INP_P75_MS") ? "INP" : "CLS");
                String where = "tenant_id = {tenant_id:String} AND vital_name = '" + vital + "' "
                        + "AND bucket_1m >= parseDateTimeBestEffort({" + startParam + ":String}) AND bucket_1m <= parseDateTimeBestEffort({" + endParam + ":String})"
                        + (hasSvc ? " AND app_name = {service_name:String}" : "")
                        + (hasEnv ? " AND environment = {environment:String}" : "");
                yield "SELECT sum(sample_count) AS samples, quantileMerge(0.75)(p75_state) AS val "
                        + "FROM " + db + ".rum_vitals_1m WHERE " + where + " FORMAT JSONEachRow";
            }
            case "RUM_JS_ERROR_RATE_PCT" -> {
                String where = "tenant_id = toUUID({tenant_id:String}) "
                        + "AND timestamp >= parseDateTimeBestEffort({" + startParam + ":String}) AND timestamp <= parseDateTimeBestEffort({" + endParam + ":String})"
                        + (hasSvc ? " AND app_name = {service_name:String}" : "")
                        + (hasEnv ? " AND environment = {environment:String}" : "");
                yield "SELECT countIf(event_type = 'page_load') AS samples, "
                        + "if(countIf(event_type = 'page_load') > 0, (countIf(event_type = 'js_error') * 100.0) / countIf(event_type = 'page_load'), 0.0) AS val "
                        + "FROM " + db + ".rum_events WHERE " + where + " FORMAT JSONEachRow";
            }
            case "SYNTHETIC_FAILURE_RATE" -> {
                String where = "tenant_id = {tenant_id:String} "
                        + "AND timestamp >= parseDateTime64BestEffort({" + startParam + ":String}, 3) AND timestamp <= parseDateTime64BestEffort({" + endParam + ":String}, 3)"
                        + (hasSvc ? " AND monitor_name = {service_name:String}" : "");
                yield "SELECT count() AS samples, "
                        + "if(count() > 0, (countIf(status != 'PASS') * 100.0) / count(), 0.0) AS val "
                        + "FROM " + db + ".synthetic_runs WHERE " + where + " FORMAT JSONEachRow";
            }
            case "SYNTHETIC_P95_LATENCY_MS" -> {
                String where = "tenant_id = {tenant_id:String} "
                        + "AND timestamp >= parseDateTime64BestEffort({" + startParam + ":String}, 3) AND timestamp <= parseDateTime64BestEffort({" + endParam + ":String}, 3)"
                        + (hasSvc ? " AND monitor_name = {service_name:String}" : "");
                yield "SELECT count() AS samples, "
                        + "ifNull(quantileIf(0.95)(latency_ms, latency_ms > 0), 0.0) AS val "
                        + "FROM " + db + ".synthetic_runs WHERE " + where + " FORMAT JSONEachRow";
            }
            default -> {
                String[] dbmSpec = DBM_SIGNAL_METRICS.get(signal);
                if (dbmSpec != null) {
                    String where = "tenant_id = {tenant_id:String} AND engine = '" + dbmSpec[0] + "' AND metric_name = '" + dbmSpec[1] + "' "
                            + "AND bucket_1m >= toStartOfMinute(parseDateTimeBestEffort({" + startParam + ":String})) "
                            + "AND bucket_1m <= parseDateTimeBestEffort({" + endParam + ":String})"
                            + (hasSvc ? " AND target_name = {service_name:String}" : "");
                    yield "SELECT count() AS samples, avg(value) AS val FROM " + db + ".otel_dbm_metrics_1m WHERE " + where + " FORMAT JSONEachRow";
                }
                throw new IllegalArgumentException("Unsupported signal: " + signal);
            }
        };
    }

    private String buildBucketedSql(String signal, String serviceName, String environment) {
        String db = props.databaseName();
        boolean hasSvc = serviceName != null && !serviceName.isBlank();
        boolean hasEnv = environment != null && !environment.isBlank();

        return switch (signal) {
            case "REQUEST_RATE" -> {
                String where = "tenant_id = {tenant_id:String} AND bucket_1m >= parseDateTimeBestEffort({hist_start:String}) AND bucket_1m < parseDateTimeBestEffort({eval_start:String})"
                        + (hasSvc ? " AND service_name = {service_name:String}" : "")
                        + (hasEnv ? " AND environment = {environment:String}" : "");
                yield "SELECT bucket_1m AS bucket, sum(request_count) AS samples, toFloat64(sum(request_count)) AS val "
                        + "FROM " + db + ".otel_service_red_1m WHERE " + where + " GROUP BY bucket ORDER BY bucket ASC FORMAT JSONEachRow";
            }
            case "ERROR_RATE" -> {
                String where = "tenant_id = {tenant_id:String} AND bucket_1m >= parseDateTimeBestEffort({hist_start:String}) AND bucket_1m < parseDateTimeBestEffort({eval_start:String})"
                        + (hasSvc ? " AND service_name = {service_name:String}" : "")
                        + (hasEnv ? " AND environment = {environment:String}" : "");
                yield "SELECT bucket_1m AS bucket, sum(request_count) AS samples, "
                        + "if(sum(request_count) > 0, (sum(error_count) * 100.0) / sum(request_count), 0.0) AS val "
                        + "FROM " + db + ".otel_service_red_1m WHERE " + where + " GROUP BY bucket ORDER BY bucket ASC FORMAT JSONEachRow";
            }
            case "P95_LATENCY_MS" -> {
                String where = "tenant_id = {tenant_id:String} AND bucket_1m >= parseDateTimeBestEffort({hist_start:String}) AND bucket_1m < parseDateTimeBestEffort({eval_start:String})"
                        + (hasSvc ? " AND service_name = {service_name:String}" : "")
                        + (hasEnv ? " AND environment = {environment:String}" : "");
                yield "SELECT bucket_1m AS bucket, sum(request_count) AS samples, quantileMerge(0.95)(p95_state) / 1000000.0 AS val "
                        + "FROM " + db + ".otel_service_red_1m WHERE " + where + " GROUP BY bucket ORDER BY bucket ASC FORMAT JSONEachRow";
            }
            case "P99_LATENCY_MS" -> {
                String where = "ResourceAttributes['pulsetrace.tenant.id'] = {tenant_id:String} AND SpanKind = 'SPAN_KIND_SERVER' "
                        + "AND Timestamp >= parseDateTimeBestEffort({hist_start:String}) AND Timestamp < parseDateTimeBestEffort({eval_start:String})"
                        + (hasSvc ? " AND ServiceName = {service_name:String}" : "")
                        + (hasEnv ? " AND ResourceAttributes['deployment.environment'] = {environment:String}" : "");
                yield "SELECT toStartOfMinute(Timestamp) AS bucket, count() AS samples, quantile(0.99)(Duration / 1000000.0) AS val "
                        + "FROM " + db + ".otel_traces WHERE " + where + " GROUP BY bucket ORDER BY bucket ASC FORMAT JSONEachRow";
            }
            case "JVM_HEAP_UTILIZATION_PCT" -> {
                String where = "ResourceAttributes['pulsetrace.tenant.id'] = {tenant_id:String} "
                        + "AND TimeUnix >= parseDateTimeBestEffort({hist_start:String}) AND TimeUnix < parseDateTimeBestEffort({eval_start:String}) "
                        + "AND MetricName IN ('jvm.memory.used', 'jvm.memory.limit') AND Attributes['jvm.memory.type'] = 'heap'"
                        + (hasSvc ? " AND ServiceName = {service_name:String}" : "")
                        + (hasEnv ? " AND ResourceAttributes['deployment.environment'] = {environment:String}" : "");
                yield "SELECT toStartOfMinute(TimeUnix) AS bucket, count() AS samples, "
                        + "if(avgIf(Value, MetricName = 'jvm.memory.limit') > 0, (avgIf(Value, MetricName = 'jvm.memory.used') * 100.0) / avgIf(Value, MetricName = 'jvm.memory.limit'), 0.0) AS val "
                        + "FROM " + db + ".otel_metrics_sum WHERE " + where + " GROUP BY bucket ORDER BY bucket ASC FORMAT JSONEachRow";
            }
            case "JVM_GC_PAUSE_AVG_MS" -> {
                String where = "ResourceAttributes['pulsetrace.tenant.id'] = {tenant_id:String} "
                        + "AND TimeUnix >= parseDateTimeBestEffort({hist_start:String}) AND TimeUnix < parseDateTimeBestEffort({eval_start:String}) "
                        + "AND MetricName = 'jvm.gc.duration'"
                        + (hasSvc ? " AND ServiceName = {service_name:String}" : "")
                        + (hasEnv ? " AND ResourceAttributes['deployment.environment'] = {environment:String}" : "");
                yield "SELECT toStartOfMinute(TimeUnix) AS bucket, sum(Count) AS samples, "
                        + "if(sum(Count) > 0, (sum(Sum) / sum(Count)) * 1000.0, 0.0) AS val "
                        + "FROM " + db + ".otel_metrics_histogram WHERE " + where + " GROUP BY bucket ORDER BY bucket ASC FORMAT JSONEachRow";
            }
            case "JVM_THREAD_COUNT" -> {
                String where = "ResourceAttributes['pulsetrace.tenant.id'] = {tenant_id:String} "
                        + "AND TimeUnix >= parseDateTimeBestEffort({hist_start:String}) AND TimeUnix < parseDateTimeBestEffort({eval_start:String}) "
                        + "AND MetricName = 'jvm.thread.count'"
                        + (hasSvc ? " AND ServiceName = {service_name:String}" : "")
                        + (hasEnv ? " AND ResourceAttributes['deployment.environment'] = {environment:String}" : "");
                yield "SELECT toStartOfMinute(TimeUnix) AS bucket, count() AS samples, avg(Value) AS val "
                        + "FROM " + db + ".otel_metrics_sum WHERE " + where + " GROUP BY bucket ORDER BY bucket ASC FORMAT JSONEachRow";
            }
            case "HIKARI_POOL_USAGE_PCT" -> {
                String where = "ResourceAttributes['pulsetrace.tenant.id'] = {tenant_id:String} "
                        + "AND TimeUnix >= parseDateTimeBestEffort({hist_start:String}) AND TimeUnix < parseDateTimeBestEffort({eval_start:String}) "
                        + "AND MetricName IN ('db.client.connections.usage', 'db.client.connections.max')"
                        + (hasSvc ? " AND ServiceName = {service_name:String}" : "")
                        + (hasEnv ? " AND ResourceAttributes['deployment.environment'] = {environment:String}" : "");
                yield "SELECT toStartOfMinute(TimeUnix) AS bucket, count() AS samples, "
                        + "if(avgIf(Value, MetricName = 'db.client.connections.max') > 0, (avgIf(Value, MetricName = 'db.client.connections.usage' AND Attributes['state'] = 'used') * 100.0) / avgIf(Value, MetricName = 'db.client.connections.max'), 0.0) AS val "
                        + "FROM " + db + ".otel_metrics_sum WHERE " + where + " GROUP BY bucket ORDER BY bucket ASC FORMAT JSONEachRow";
            }
            case "HIKARI_PENDING_THREADS" -> {
                String where = "ResourceAttributes['pulsetrace.tenant.id'] = {tenant_id:String} "
                        + "AND TimeUnix >= parseDateTimeBestEffort({hist_start:String}) AND TimeUnix < parseDateTimeBestEffort({eval_start:String}) "
                        + "AND MetricName = 'db.client.connections.pending_requests'"
                        + (hasSvc ? " AND ServiceName = {service_name:String}" : "")
                        + (hasEnv ? " AND ResourceAttributes['deployment.environment'] = {environment:String}" : "");
                yield "SELECT toStartOfMinute(TimeUnix) AS bucket, count() AS samples, avg(Value) AS val "
                        + "FROM " + db + ".otel_metrics_sum WHERE " + where + " GROUP BY bucket ORDER BY bucket ASC FORMAT JSONEachRow";
            }
            case "DB_P95_LATENCY_MS" -> {
                String where = "tenant_id = {tenant_id:String} AND dependency_type = 'DATABASE' "
                        + "AND bucket_1m >= parseDateTimeBestEffort({hist_start:String}) AND bucket_1m < parseDateTimeBestEffort({eval_start:String})"
                        + (hasSvc ? " AND source_service = {service_name:String}" : "")
                        + (hasEnv ? " AND environment = {environment:String}" : "");
                yield "SELECT bucket_1m AS bucket, sum(request_count) AS samples, quantileMerge(0.95)(p95_state) / 1000000.0 AS val "
                        + "FROM " + db + ".otel_service_edges_1m WHERE " + where + " GROUP BY bucket ORDER BY bucket ASC FORMAT JSONEachRow";
            }
            case "DB_ERROR_RATE_PCT" -> {
                String where = "tenant_id = {tenant_id:String} AND dependency_type = 'DATABASE' "
                        + "AND bucket_1m >= parseDateTimeBestEffort({hist_start:String}) AND bucket_1m < parseDateTimeBestEffort({eval_start:String})"
                        + (hasSvc ? " AND source_service = {service_name:String}" : "")
                        + (hasEnv ? " AND environment = {environment:String}" : "");
                yield "SELECT bucket_1m AS bucket, sum(request_count) AS samples, "
                        + "if(sum(request_count) > 0, (sum(error_count) * 100.0) / sum(request_count), 0.0) AS val "
                        + "FROM " + db + ".otel_service_edges_1m WHERE " + where + " GROUP BY bucket ORDER BY bucket ASC FORMAT JSONEachRow";
            }
            case "HOST_CPU_UTILIZATION_PCT" -> {
                String where = "tenant_id = {tenant_id:String} AND metric_name = 'system.cpu.utilization' "
                        + "AND bucket_1m >= parseDateTimeBestEffort({hist_start:String}) AND bucket_1m < parseDateTimeBestEffort({eval_start:String})"
                        + (hasSvc ? " AND host_name = {service_name:String}" : "");
                yield "SELECT bucket_1m AS bucket, sum(sample_count) AS samples, avgMerge(avg_val) * 100.0 AS val "
                        + "FROM " + db + ".otel_infra_host_1m WHERE " + where + " GROUP BY bucket ORDER BY bucket ASC FORMAT JSONEachRow";
            }
            case "HOST_MEMORY_USAGE_PCT" -> {
                String where = "tenant_id = {tenant_id:String} AND metric_name = 'system.memory.utilization' "
                        + "AND bucket_1m >= parseDateTimeBestEffort({hist_start:String}) AND bucket_1m < parseDateTimeBestEffort({eval_start:String})"
                        + (hasSvc ? " AND host_name = {service_name:String}" : "");
                yield "SELECT bucket_1m AS bucket, sum(sample_count) AS samples, avgMerge(avg_val) * 100.0 AS val "
                        + "FROM " + db + ".otel_infra_host_1m WHERE " + where + " GROUP BY bucket ORDER BY bucket ASC FORMAT JSONEachRow";
            }
            case "CONTAINER_CPU_UTILIZATION_PCT" -> {
                String where = "tenant_id = {tenant_id:String} AND metric_name = 'container.cpu.utilization' "
                        + "AND bucket_1m >= parseDateTimeBestEffort({hist_start:String}) AND bucket_1m < parseDateTimeBestEffort({eval_start:String})"
                        + (hasSvc ? " AND container_name = {service_name:String}" : "");
                yield "SELECT bucket_1m AS bucket, sum(sample_count) AS samples, avgMerge(avg_val) * 100.0 AS val "
                        + "FROM " + db + ".otel_infra_container_1m WHERE " + where + " GROUP BY bucket ORDER BY bucket ASC FORMAT JSONEachRow";
            }
            case "CONTAINER_MEMORY_USAGE_PCT" -> {
                String where = "tenant_id = {tenant_id:String} AND metric_name = 'container.memory.percent' "
                        + "AND bucket_1m >= parseDateTimeBestEffort({hist_start:String}) AND bucket_1m < parseDateTimeBestEffort({eval_start:String})"
                        + (hasSvc ? " AND container_name = {service_name:String}" : "");
                yield "SELECT bucket_1m AS bucket, sum(sample_count) AS samples, avgMerge(avg_val) AS val "
                        + "FROM " + db + ".otel_infra_container_1m WHERE " + where + " GROUP BY bucket ORDER BY bucket ASC FORMAT JSONEachRow";
            }
            case "LOG_ERROR_RATE_PER_MIN" -> {
                String where = "tenant_id = {tenant_id:String} AND severity_text IN ('ERROR', 'FATAL') "
                        + "AND bucket_1m >= parseDateTimeBestEffort({hist_start:String}) AND bucket_1m < parseDateTimeBestEffort({eval_start:String})"
                        + (hasSvc ? " AND service_name = {service_name:String}" : "")
                        + (hasEnv ? " AND environment = {environment:String}" : "");
                yield "SELECT bucket_1m AS bucket, sum(log_count) AS samples, toFloat64(sum(log_count)) AS val "
                        + "FROM " + db + ".otel_logs_volume_1m WHERE " + where + " GROUP BY bucket ORDER BY bucket ASC FORMAT JSONEachRow";
            }
            case "RUM_LCP_P75_MS", "RUM_INP_P75_MS", "RUM_CLS_P75" -> {
                String vital = signal.equals("RUM_LCP_P75_MS") ? "LCP" : (signal.equals("RUM_INP_P75_MS") ? "INP" : "CLS");
                String where = "tenant_id = {tenant_id:String} AND vital_name = '" + vital + "' "
                        + "AND bucket_1m >= parseDateTimeBestEffort({hist_start:String}) AND bucket_1m < parseDateTimeBestEffort({eval_start:String})"
                        + (hasSvc ? " AND app_name = {service_name:String}" : "")
                        + (hasEnv ? " AND environment = {environment:String}" : "");
                yield "SELECT bucket_1m AS bucket, sum(sample_count) AS samples, quantileMerge(0.75)(p75_state) AS val "
                        + "FROM " + db + ".rum_vitals_1m WHERE " + where + " GROUP BY bucket ORDER BY bucket ASC FORMAT JSONEachRow";
            }
            case "RUM_JS_ERROR_RATE_PCT" -> {
                String where = "tenant_id = toUUID({tenant_id:String}) "
                        + "AND timestamp >= parseDateTimeBestEffort({hist_start:String}) AND timestamp < parseDateTimeBestEffort({eval_start:String})"
                        + (hasSvc ? " AND app_name = {service_name:String}" : "")
                        + (hasEnv ? " AND environment = {environment:String}" : "");
                yield "SELECT toStartOfMinute(timestamp) AS bucket, countIf(event_type = 'page_load') AS samples, "
                        + "if(countIf(event_type = 'page_load') > 0, (countIf(event_type = 'js_error') * 100.0) / countIf(event_type = 'page_load'), 0.0) AS val "
                        + "FROM " + db + ".rum_events WHERE " + where + " GROUP BY bucket ORDER BY bucket ASC FORMAT JSONEachRow";
            }
            case "SYNTHETIC_FAILURE_RATE" -> {
                String where = "tenant_id = {tenant_id:String} "
                        + "AND timestamp >= parseDateTime64BestEffort({hist_start:String}, 3) AND timestamp < parseDateTime64BestEffort({eval_start:String}, 3)"
                        + (hasSvc ? " AND monitor_name = {service_name:String}" : "");
                yield "SELECT toStartOfMinute(timestamp) AS bucket, count() AS samples, "
                        + "if(count() > 0, (countIf(status != 'PASS') * 100.0) / count(), 0.0) AS val "
                        + "FROM " + db + ".synthetic_runs WHERE " + where + " GROUP BY bucket ORDER BY bucket ASC FORMAT JSONEachRow";
            }
            case "SYNTHETIC_P95_LATENCY_MS" -> {
                String where = "tenant_id = {tenant_id:String} "
                        + "AND timestamp >= parseDateTime64BestEffort({hist_start:String}, 3) AND timestamp < parseDateTime64BestEffort({eval_start:String}, 3)"
                        + (hasSvc ? " AND monitor_name = {service_name:String}" : "");
                yield "SELECT toStartOfMinute(timestamp) AS bucket, count() AS samples, "
                        + "ifNull(quantileIf(0.95)(latency_ms, latency_ms > 0), 0.0) AS val "
                        + "FROM " + db + ".synthetic_runs WHERE " + where + " GROUP BY bucket ORDER BY bucket ASC FORMAT JSONEachRow";
            }
            default -> {
                String[] dbmSpec = DBM_SIGNAL_METRICS.get(signal);
                if (dbmSpec != null) {
                    String where = "tenant_id = {tenant_id:String} AND engine = '" + dbmSpec[0] + "' AND metric_name = '" + dbmSpec[1] + "' "
                            + "AND bucket_1m >= toStartOfMinute(parseDateTimeBestEffort({hist_start:String})) "
                            + "AND bucket_1m < toStartOfMinute(parseDateTimeBestEffort({eval_start:String}))"
                            + (hasSvc ? " AND target_name = {service_name:String}" : "");
                    yield "SELECT bucket_1m AS bucket, count() AS samples, avg(value) AS val FROM " + db + ".otel_dbm_metrics_1m WHERE " + where + " GROUP BY bucket ORDER BY bucket ASC FORMAT JSONEachRow";
                }
                throw new IllegalArgumentException("Unsupported signal: " + signal);
            }
        };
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
