package com.apm.platform.storage.clickhouse;

import com.apm.platform.storage.clickhouse.JvmDtos.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.*;

@Service
public class ClickHouseJvmQueryService {

    private static final Duration MAX_RANGE = Duration.ofDays(7);
    private static final Duration DEFAULT_RANGE = Duration.ofHours(1);

    private final ClickHouseProperties props;
    private final ClickHouseQueryExecutor queryExecutor;

    @Autowired
    public ClickHouseJvmQueryService(ClickHouseProperties props, ClickHouseQueryExecutor queryExecutor) {
        this.props = props;
        this.queryExecutor = queryExecutor;
    }

    public ClickHouseJvmQueryService(ClickHouseProperties props, ObjectMapper objectMapper) {
        this(props, new ClickHouseQueryExecutor(props, objectMapper, (io.micrometer.core.instrument.MeterRegistry) null));
    }

    public List<JvmServiceOptionDto> listJvmServices(UUID tenantId, Instant from, Instant to) {
        TimeWindow w = clampWindow(from, to);
        Map<String, String> params = new LinkedHashMap<>();
        params.put("tenantId", tenantId.toString());
        params.put("from", w.from().toString());
        params.put("to", w.to().toString());

        String sql = "SELECT ServiceName, groupUniqArray(if(empty(ResourceAttributes['deployment.environment.name']), 'default', ResourceAttributes['deployment.environment.name'])) AS envs "
                + "FROM ("
                + "  SELECT ServiceName, ResourceAttributes FROM apm_telemetry.otel_metrics_sum "
                + "  WHERE ResourceAttributes['pulsetrace.tenant.id'] = {tenantId:String} "
                + "    AND TimeUnix >= parseDateTime64BestEffort({from:String}, 9) AND TimeUnix <= parseDateTime64BestEffort({to:String}, 9) "
                + "    AND (MetricName LIKE 'jvm.%' OR MetricName LIKE 'hikaricp.%' OR MetricName LIKE 'tomcat.%') "
                + "  UNION ALL "
                + "  SELECT ServiceName, ResourceAttributes FROM apm_telemetry.otel_metrics_gauge "
                + "  WHERE ResourceAttributes['pulsetrace.tenant.id'] = {tenantId:String} "
                + "    AND TimeUnix >= parseDateTime64BestEffort({from:String}, 9) AND TimeUnix <= parseDateTime64BestEffort({to:String}, 9) "
                + "    AND (MetricName LIKE 'jvm.%' OR MetricName LIKE 'hikaricp.%' OR MetricName LIKE 'tomcat.%') "
                + ") GROUP BY ServiceName ORDER BY ServiceName ASC LIMIT 200";

        List<JvmServiceOptionDto> out = new ArrayList<>();
        for (JsonNode row : executeQuery(sql, params)) {
            String svc = row.path("ServiceName").asText("");
            if (svc.isBlank()) continue;
            List<String> envs = new ArrayList<>();
            JsonNode envsNode = row.path("envs");
            if (envsNode.isArray()) {
                for (JsonNode e : envsNode) {
                    String val = e.asText("");
                    if (!val.isBlank() && !envs.contains(val)) envs.add(val);
                }
            }
            Collections.sort(envs);
            out.add(new JvmServiceOptionDto(svc, envs));
        }
        return out;
    }

    public JvmOverviewDto getOverview(UUID tenantId, String serviceName, String environment, Instant from, Instant to) {
        TimeWindow w = clampWindow(from, to);
        Map<String, String> params = new LinkedHashMap<>();
        params.put("tenantId", tenantId.toString());
        params.put("from", w.from().toString());
        params.put("to", w.to().toString());

        StringBuilder filter = new StringBuilder(
                "ResourceAttributes['pulsetrace.tenant.id'] = {tenantId:String} "
                        + "AND TimeUnix >= parseDateTime64BestEffort({from:String}, 9) "
                        + "AND TimeUnix <= parseDateTime64BestEffort({to:String}, 9)");
        if (serviceName != null && !serviceName.isBlank()) {
            params.put("serviceName", serviceName.trim());
            filter.append(" AND ServiceName = {serviceName:String}");
        }
        if (environment != null && !environment.isBlank()) {
            params.put("environment", environment.trim());
            filter.append(" AND if(empty(ResourceAttributes['deployment.environment.name']), 'default', ResourceAttributes['deployment.environment.name']) = {environment:String}");
        }

        // 1. Latest/summary values from otel_metrics_sum (memory pools summed per timestamp, then averaged/latest)
        String sumSql = "SELECT toStartOfMinute(TimeUnix) AS bucket, "
                + "sumIf(Value, MetricName = 'jvm.memory.used' AND Attributes['jvm.memory.type'] = 'heap') / greatest(uniqExactIf(TimeUnix, MetricName = 'jvm.memory.used' AND Attributes['jvm.memory.type'] = 'heap'), 1) AS heap_used, "
                + "sumIf(Value, MetricName = 'jvm.memory.committed' AND Attributes['jvm.memory.type'] = 'heap') / greatest(uniqExactIf(TimeUnix, MetricName = 'jvm.memory.committed' AND Attributes['jvm.memory.type'] = 'heap'), 1) AS heap_committed, "
                + "sumIf(Value, MetricName = 'jvm.memory.limit' AND Attributes['jvm.memory.type'] = 'heap') / greatest(uniqExactIf(TimeUnix, MetricName = 'jvm.memory.limit' AND Attributes['jvm.memory.type'] = 'heap'), 1) AS heap_max, "
                + "sumIf(Value, MetricName = 'jvm.memory.used' AND Attributes['jvm.memory.type'] = 'non_heap') / greatest(uniqExactIf(TimeUnix, MetricName = 'jvm.memory.used' AND Attributes['jvm.memory.type'] = 'non_heap'), 1) AS non_heap_used, "
                + "countIf(MetricName = 'jvm.memory.used') AS mem_samples, "
                + "sumIf(Value, MetricName = 'jvm.thread.count') / greatest(uniqExactIf(TimeUnix, MetricName = 'jvm.thread.count'), 1) AS live_threads, "
                + "sumIf(Value, MetricName = 'jvm.thread.count' AND Attributes['jvm.thread.daemon'] = 'true') / greatest(uniqExactIf(TimeUnix, MetricName = 'jvm.thread.count' AND Attributes['jvm.thread.daemon'] = 'true'), 1) AS daemon_threads, "
                + "sumIf(Value, MetricName = 'jvm.thread.count' AND Attributes['jvm.thread.daemon'] = 'false') / greatest(uniqExactIf(TimeUnix, MetricName = 'jvm.thread.count' AND Attributes['jvm.thread.daemon'] = 'false'), 1) AS non_daemon_threads, "
                + "countIf(MetricName = 'jvm.thread.count') AS thread_samples, "
                + "avgIf(Value, MetricName = 'jvm.cpu.count') AS cpu_cnt, "
                + "avgIf(Value, MetricName = 'jvm.class.count') AS class_cnt, "
                + "avgIf(Value, MetricName = 'hikaricp.connections.timeout') AS hikari_timeouts, "
                + "count() AS total_rows "
                + "FROM apm_telemetry.otel_metrics_sum "
                + "WHERE " + filter + " AND (MetricName LIKE 'jvm.%' OR MetricName LIKE 'hikaricp.%') "
                + "GROUP BY bucket ORDER BY bucket ASC LIMIT 1000";

        String gaugeSql = "SELECT toStartOfMinute(TimeUnix) AS bucket, "
                + "avgIf(Value, MetricName = 'jvm.cpu.recent_utilization') * 100 AS cpu_pct, "
                + "countIf(MetricName = 'jvm.cpu.recent_utilization') AS cpu_samples, "
                + "avgIf(Value, MetricName = 'hikaricp.connections.active') AS hikari_active, "
                + "avgIf(Value, MetricName = 'hikaricp.connections.idle') AS hikari_idle, "
                + "avgIf(Value, MetricName = 'hikaricp.connections.pending') AS hikari_pending, "
                + "countIf(MetricName LIKE 'hikaricp.%') AS hikari_samples, "
                + "avgIf(Value, MetricName = 'tomcat.threads.busy') AS tomcat_busy, "
                + "avgIf(Value, MetricName = 'tomcat.threads.current') AS tomcat_current, "
                + "avgIf(Value, MetricName = 'tomcat.threads.max') AS tomcat_max, "
                + "avgIf(Value, MetricName = 'tomcat.connections.current') AS tomcat_conns, "
                + "countIf(MetricName LIKE 'tomcat.%') AS tomcat_samples, "
                + "count() AS total_rows "
                + "FROM apm_telemetry.otel_metrics_gauge "
                + "WHERE " + filter + " AND (MetricName LIKE 'jvm.%' OR MetricName LIKE 'hikaricp.%' OR MetricName LIKE 'tomcat.%') "
                + "GROUP BY bucket ORDER BY bucket ASC LIMIT 1000";

        String gcSql = "SELECT toStartOfMinute(TimeUnix) AS bucket, "
                + "sum(Count) AS gc_cnt, "
                + "sum(Sum) AS gc_sum_sec, "
                + "count() AS gc_rows "
                + "FROM apm_telemetry.otel_metrics_histogram "
                + "WHERE " + filter + " AND MetricName = 'jvm.gc.duration' "
                + "GROUP BY bucket ORDER BY bucket ASC LIMIT 1000";

        Map<Instant, MutablePoint> byBucket = new TreeMap<>();
        long sampleCount = 0;

        Double lastHeapUsed = null, lastHeapCommitted = null, lastHeapMax = null, lastNonHeapUsed = null;
        Long lastLiveThreads = null, lastDaemonThreads = null, lastNonDaemonThreads = null;
        Long lastCpuCount = null, lastLoadedClasses = null;
        Double lastHikariTimeouts = null;

        for (JsonNode row : executeQuery(sumSql, params)) {
            Instant bucket = parseInstant(row.path("bucket").asText(null));
            sampleCount += row.path("total_rows").asLong(0);
            MutablePoint pt = byBucket.computeIfAbsent(bucket, k -> new MutablePoint());
            if (row.path("mem_samples").asLong(0) > 0) {
                lastHeapUsed = row.path("heap_used").asDouble(0);
                lastHeapCommitted = row.path("heap_committed").asDouble(0);
                double hm = row.path("heap_max").asDouble(0);
                lastHeapMax = hm > 0 ? hm : lastHeapMax;
                lastNonHeapUsed = row.path("non_heap_used").asDouble(0);
                pt.heapUsedMb = toMb(lastHeapUsed);
                pt.heapCommittedMb = toMb(lastHeapCommitted);
                pt.nonHeapUsedMb = toMb(lastNonHeapUsed);
            }
            if (row.path("thread_samples").asLong(0) > 0) {
                lastLiveThreads = Math.round(row.path("live_threads").asDouble(0));
                double dt = row.path("daemon_threads").asDouble(0);
                double ndt = row.path("non_daemon_threads").asDouble(0);
                if (dt > 0 || ndt > 0) {
                    lastDaemonThreads = Math.round(dt);
                    lastNonDaemonThreads = Math.round(ndt);
                }
                pt.liveThreads = lastLiveThreads;
            }
            if (!row.path("cpu_cnt").isNull() && row.path("cpu_cnt").asDouble(0) > 0) {
                lastCpuCount = Math.round(row.path("cpu_cnt").asDouble(0));
            }
            if (!row.path("class_cnt").isNull() && row.path("class_cnt").asDouble(0) > 0) {
                lastLoadedClasses = Math.round(row.path("class_cnt").asDouble(0));
            }
            if (!row.path("hikari_timeouts").isNull() && row.path("hikari_timeouts").asDouble(-1) >= 0) {
                lastHikariTimeouts = round2(row.path("hikari_timeouts").asDouble(0));
            }
        }

        Double lastCpuPct = null;
        Double lastHikariActive = null, lastHikariIdle = null, lastHikariPending = null;
        Double lastTomcatBusy = null, lastTomcatCurrent = null, lastTomcatMax = null, lastTomcatConns = null;

        for (JsonNode row : executeQuery(gaugeSql, params)) {
            Instant bucket = parseInstant(row.path("bucket").asText(null));
            sampleCount += row.path("total_rows").asLong(0);
            MutablePoint pt = byBucket.computeIfAbsent(bucket, k -> new MutablePoint());
            if (row.path("cpu_samples").asLong(0) > 0) {
                lastCpuPct = round2(row.path("cpu_pct").asDouble(0));
                pt.cpuPct = lastCpuPct;
            }
            if (row.path("hikari_samples").asLong(0) > 0) {
                lastHikariActive = round2(row.path("hikari_active").asDouble(0));
                lastHikariIdle = round2(row.path("hikari_idle").asDouble(0));
                lastHikariPending = round2(row.path("hikari_pending").asDouble(0));
                pt.hikariActive = lastHikariActive;
                pt.hikariIdle = lastHikariIdle;
                pt.hikariPending = lastHikariPending;
            }
            if (row.path("tomcat_samples").asLong(0) > 0) {
                lastTomcatBusy = round2(row.path("tomcat_busy").asDouble(0));
                lastTomcatCurrent = round2(row.path("tomcat_current").asDouble(0));
                double tm = row.path("tomcat_max").asDouble(0);
                lastTomcatMax = tm > 0 ? round2(tm) : lastTomcatMax;
                lastTomcatConns = round2(row.path("tomcat_conns").asDouble(0));
                pt.tomcatBusy = lastTomcatBusy;
                pt.tomcatCurrent = lastTomcatCurrent;
            }
        }

        long totalGcCount = 0;
        double totalGcSec = 0.0;
        boolean hasGc = false;
        for (JsonNode row : executeQuery(gcSql, params)) {
            Instant bucket = parseInstant(row.path("bucket").asText(null));
            long gcCnt = row.path("gc_cnt").asLong(0);
            double gcSec = row.path("gc_sum_sec").asDouble(0);
            sampleCount += row.path("gc_rows").asLong(0);
            hasGc = true;
            totalGcCount += gcCnt;
            totalGcSec += gcSec;
            MutablePoint pt = byBucket.computeIfAbsent(bucket, k -> new MutablePoint());
            pt.gcCount = gcCnt;
            pt.gcPauseAvgMs = gcCnt > 0 ? round2((gcSec * 1000.0) / gcCnt) : 0.0;
        }

        Double memoryUtilPct = (lastHeapUsed != null && lastHeapMax != null && lastHeapMax > 0)
                ? round2((lastHeapUsed * 100.0) / lastHeapMax)
                : null;
        Double gcAvgMs = (hasGc && totalGcCount > 0) ? round2((totalGcSec * 1000.0) / totalGcCount) : null;

        JvmSummaryDto summary = new JvmSummaryDto(
                lastHeapUsed,
                lastHeapCommitted,
                lastHeapMax,
                lastNonHeapUsed,
                memoryUtilPct,
                hasGc ? totalGcCount : null,
                gcAvgMs,
                null,
                lastLiveThreads,
                lastDaemonThreads,
                lastNonDaemonThreads,
                lastCpuPct,
                lastCpuCount,
                lastLoadedClasses,
                lastHikariActive,
                lastHikariIdle,
                lastHikariPending,
                lastHikariTimeouts,
                lastTomcatBusy,
                lastTomcatCurrent,
                lastTomcatMax,
                lastTomcatConns
        );

        List<JvmTimeseriesPointDto> series = new ArrayList<>(byBucket.size());
        for (Map.Entry<Instant, MutablePoint> entry : byBucket.entrySet()) {
            MutablePoint p = entry.getValue();
            series.add(new JvmTimeseriesPointDto(
                    entry.getKey(),
                    p.heapUsedMb, p.heapCommittedMb, p.nonHeapUsedMb,
                    p.gcPauseAvgMs, p.gcCount,
                    p.liveThreads, p.cpuPct,
                    p.hikariActive, p.hikariIdle, p.hikariPending,
                    p.tomcatBusy, p.tomcatCurrent
            ));
        }

        return new JvmOverviewDto(
                serviceName != null ? serviceName : "",
                environment != null ? environment : "",
                sampleCount,
                summary,
                series
        );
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

    private static double toMb(double bytes) {
        return round2(bytes / (1024.0 * 1024.0));
    }

    private static double round2(double val) {
        return Math.round(val * 100.0) / 100.0;
    }

    private static final class MutablePoint {
        Double heapUsedMb;
        Double heapCommittedMb;
        Double nonHeapUsedMb;
        Double gcPauseAvgMs;
        Long gcCount;
        Long liveThreads;
        Double cpuPct;
        Double hikariActive;
        Double hikariIdle;
        Double hikariPending;
        Double tomcatBusy;
        Double tomcatCurrent;
    }

    private record TimeWindow(Instant from, Instant to) {
    }
}
