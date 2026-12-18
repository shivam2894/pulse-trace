package com.apm.platform.storage.clickhouse;

import com.apm.platform.shared.exception.QueryOverloadException;
import com.apm.platform.shared.exception.QueryTimeoutException;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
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
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Bounded, tenant-fair analytical ClickHouse query executor.
 * Isolates analytical ClickHouse workloads from control-plane Tomcat threads and OTLP authentication.
 */
@Service
@EnableConfigurationProperties(ClickHouseProperties.class)
public class ClickHouseQueryExecutor {

    private final ClickHouseProperties props;
    private final ObjectMapper objectMapper;
    private final ThreadPoolExecutor executor;
    private final HttpClient httpClient;
    private final ConcurrentHashMap<String, AtomicInteger> perTenantInFlight = new ConcurrentHashMap<>();

    private final Counter rejectedTenantCounter;
    private final Counter rejectedQueueCounter;
    private final Counter timeoutCounter;
    private final Counter completedCounter;

    @Autowired
    public ClickHouseQueryExecutor(
            ClickHouseProperties props,
            ObjectMapper objectMapper,
            ObjectProvider<MeterRegistry> meterRegistryProvider) {
        this(props, objectMapper, meterRegistryProvider != null ? meterRegistryProvider.getIfAvailable() : null);
    }

    public ClickHouseQueryExecutor(
            ClickHouseProperties props,
            ObjectMapper objectMapper,
            MeterRegistry meterRegistry) {
        this.props = props;
        this.objectMapper = objectMapper;
        ClickHouseProperties.Query q = props.getQuery();
        int maxConcurrent = Math.max(1, q.getMaxConcurrent());
        int queueCap = Math.max(1, q.getQueueCapacity());

        ThreadFactory tf = r -> {
            Thread t = new Thread(r, "apm-ch-query");
            t.setDaemon(true);
            return t;
        };
        this.executor = new ThreadPoolExecutor(
                maxConcurrent,
                maxConcurrent,
                60L,
                TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(queueCap),
                tf,
                new ThreadPoolExecutor.AbortPolicy());

        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(3))
                .executor(Executors.newFixedThreadPool(Math.min(maxConcurrent, 8), r -> {
                    Thread t = new Thread(r, "apm-ch-http");
                    t.setDaemon(true);
                    return t;
                }))
                .build();

        if (meterRegistry != null) {
            Gauge.builder("pulsetrace.clickhouse.query.active", executor, ThreadPoolExecutor::getActiveCount)
                    .description("Active ClickHouse analytical queries")
                    .register(meterRegistry);
            Gauge.builder("pulsetrace.clickhouse.query.queued", executor, ex -> ex.getQueue().size())
                    .description("Queued ClickHouse analytical queries")
                    .register(meterRegistry);
            this.rejectedTenantCounter = Counter.builder("pulsetrace.clickhouse.query.rejected")
                    .tag("reason", "tenant_limit")
                    .register(meterRegistry);
            this.rejectedQueueCounter = Counter.builder("pulsetrace.clickhouse.query.rejected")
                    .tag("reason", "queue_full")
                    .register(meterRegistry);
            this.timeoutCounter = Counter.builder("pulsetrace.clickhouse.query.timeout")
                    .register(meterRegistry);
            this.completedCounter = Counter.builder("pulsetrace.clickhouse.query.completed")
                    .register(meterRegistry);
        } else {
            this.rejectedTenantCounter = null;
            this.rejectedQueueCounter = null;
            this.timeoutCounter = null;
            this.completedCounter = null;
        }
    }

    public JsonNode executeJson(UUID tenantId, String sql, Map<String, String> params) {
        return executeJson(tenantId != null ? tenantId.toString() : "global", sql, params);
    }

    public JsonNode executeJson(String tenantKey, String sql, Map<String, String> params) {
        String body = executeRaw(tenantKey, sql, params, true);
        try {
            return objectMapper.readTree(body).path("data");
        } catch (Exception e) {
            throw new IllegalStateException("Failed to parse ClickHouse JSON response: " + e.getMessage(), e);
        }
    }

    public java.util.List<JsonNode> executeJsonEachRow(String tenantKey, String sql, Map<String, String> params) {
        String body = executeRaw(tenantKey, sql, params, true, "JSONEachRow");
        try {
            java.util.List<JsonNode> rows = new java.util.ArrayList<>();
            for (String line : body.split("\n")) {
                String trimmed = line.trim();
                if (!trimmed.isEmpty()) {
                    rows.add(objectMapper.readTree(trimmed));
                }
            }
            return rows;
        } catch (Exception e) {
            throw new IllegalStateException("Failed to parse ClickHouse JSONEachRow response: " + e.getMessage(), e);
        }
    }

    public String executeRaw(String tenantKey, String sql, Map<String, String> params, boolean readOnly) {
        return executeRaw(tenantKey, sql, params, readOnly, "JSON");
    }

    public String executeRaw(String tenantKey, String sql, Map<String, String> params, boolean readOnly, String defaultFormat) {
        String effectiveTenant = (tenantKey == null || tenantKey.isBlank()) ? "global" : tenantKey.trim();
        int maxPerTenant = Math.max(1, props.getQuery().getMaxPerTenant());
        int timeoutSeconds = Math.max(1, props.getQuery().getTimeoutSeconds());
        int maxExecSeconds = Math.max(1, props.getQuery().getMaxExecutionTimeSeconds());

        AtomicInteger counter = perTenantInFlight.computeIfAbsent(effectiveTenant, k -> new AtomicInteger(0));
        int current = counter.incrementAndGet();
        if (current > maxPerTenant) {
            counter.decrementAndGet();
            if (rejectedTenantCounter != null) {
                rejectedTenantCounter.increment();
            }
            throw new QueryOverloadException(
                    "QUERY_TENANT_LIMIT_EXCEEDED",
                    429,
                    "Too many concurrent analytical queries for tenant (limit=" + maxPerTenant + ")");
        }

        CompletableFuture<String> future;
        try {
            future = CompletableFuture.supplyAsync(
                    () -> doHttpPost(sql, params, readOnly, defaultFormat, timeoutSeconds, maxExecSeconds),
                    executor);
        } catch (RejectedExecutionException rex) {
            decrementTenant(effectiveTenant, counter);
            if (rejectedQueueCounter != null) {
                rejectedQueueCounter.increment();
            }
            throw new QueryOverloadException(
                    "QUERY_QUEUE_FULL",
                    503,
                    "Analytical query queue is saturated; please retry shortly");
        }

        try {
            String result = future.get(timeoutSeconds, TimeUnit.SECONDS);
            if (completedCounter != null) {
                completedCounter.increment();
            }
            return result;
        } catch (TimeoutException tex) {
            future.cancel(true);
            if (timeoutCounter != null) {
                timeoutCounter.increment();
            }
            throw new QueryTimeoutException(
                    "QUERY_TIMEOUT",
                    "Analytical query exceeded " + timeoutSeconds + "s timeout",
                    tex);
        } catch (InterruptedException iex) {
            Thread.currentThread().interrupt();
            future.cancel(true);
            throw new IllegalStateException("Analytical query interrupted", iex);
        } catch (ExecutionException eex) {
            Throwable cause = eex.getCause();
            if (cause instanceof RuntimeException re) {
                throw re;
            }
            throw new IllegalStateException("Telemetry query execution failed: " + cause.getMessage(), cause);
        } finally {
            decrementTenant(effectiveTenant, counter);
        }
    }

    private String doHttpPost(
            String sql,
            Map<String, String> params,
            boolean readOnly,
            String defaultFormat,
            int timeoutSeconds,
            int maxExecSeconds) {
        StringBuilder urlBuilder = new StringBuilder(props.httpBaseUrl())
                .append("/?database=").append(URLEncoder.encode(props.databaseName(), StandardCharsets.UTF_8))
                .append("&default_format=").append(URLEncoder.encode(defaultFormat, StandardCharsets.UTF_8))
                .append("&max_execution_time=").append(maxExecSeconds);
        if (readOnly) {
            urlBuilder.append("&readonly=1");
        }
        if (params != null) {
            for (Map.Entry<String, String> entry : params.entrySet()) {
                urlBuilder.append("&param_")
                        .append(URLEncoder.encode(entry.getKey(), StandardCharsets.UTF_8))
                        .append("=")
                        .append(URLEncoder.encode(entry.getValue(), StandardCharsets.UTF_8));
            }
        }

        HttpRequest.Builder req = HttpRequest.newBuilder()
                .uri(URI.create(urlBuilder.toString()))
                .timeout(Duration.ofSeconds(timeoutSeconds))
                .header("Content-Type", "text/plain; charset=UTF-8")
                .POST(HttpRequest.BodyPublishers.ofString(sql, StandardCharsets.UTF_8));

        if (props.getUsername() != null && !props.getUsername().isBlank()) {
            String creds = props.getUsername() + ":" + (props.getPassword() != null ? props.getPassword() : "");
            String basic = Base64.getEncoder().encodeToString(creds.getBytes(StandardCharsets.UTF_8));
            req.header("Authorization", "Basic " + basic);
        }

        try {
            HttpResponse<String> resp = httpClient.send(req.build(), HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
                throw new IllegalStateException("Telemetry query backend unavailable (HTTP " + resp.statusCode() + ")");
            }
            return resp.body();
        } catch (java.net.http.HttpTimeoutException hte) {
            if (timeoutCounter != null) {
                timeoutCounter.increment();
            }
            throw new QueryTimeoutException(
                    "QUERY_TIMEOUT",
                    "Analytical query exceeded " + timeoutSeconds + "s timeout",
                    hte);
        } catch (IllegalStateException | QueryTimeoutException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("Telemetry query execution failed: " + e.getMessage(), e);
        }
    }

    private void decrementTenant(String tenantKey, AtomicInteger counter) {
        if (counter.decrementAndGet() <= 0) {
            perTenantInFlight.remove(tenantKey, counter);
        }
    }

    public int getActiveCount() {
        return executor.getActiveCount();
    }

    public int getQueuedCount() {
        return executor.getQueue().size();
    }

    @PreDestroy
    public void shutdown() {
        executor.shutdownNow();
    }
}
