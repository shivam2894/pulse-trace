package com.apm.platform.profiling;

import com.apm.platform.controlplane.security.TenantContext;
import com.apm.platform.profiling.ProfilingDtos.DeploymentComparisonResponse;
import com.apm.platform.profiling.ProfilingDtos.HotspotItem;
import com.apm.platform.profiling.ProfilingDtos.ProfileComparisonResponse;
import com.apm.platform.profiling.ProfilingDtos.ProfileMoverItem;
import com.apm.platform.profiling.ProfilingDtos.ProfilingStatusResponse;
import com.apm.platform.profiling.ProfilingDtos.TraceCorrelationResponse;
import com.apm.platform.shared.exception.QueryOverloadException;
import com.apm.platform.shared.exception.QueryTimeoutException;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import java.util.regex.Pattern;

/**
 * Tenant-scoped adapter for Grafana Pyroscope HTTP/Connect APIs.
 * Enforces TenantContext, X-Scope-OrgID injection, profile-type allowlists,
 * bounded time ranges, bounded concurrency, and strict timeouts.
 */
@Service
public class ProfilingQueryAdapter {

    public static final String SCOPE_ORG_HEADER = "X-Scope-OrgID";
    private static final long MAX_RANGE_MS = Duration.ofDays(7).toMillis();
    private static final long DEFAULT_RANGE_MS = Duration.ofHours(1).toMillis();
    private static final int DEFAULT_MAX_NODES = 2048;
    private static final int MAX_ALLOWED_NODES = 8192;
    private static final Pattern SAFE_VALUE_PATTERN = Pattern.compile("^[a-zA-Z0-9_.:/@\\-]+$");
    private static final Pattern SAFE_LABEL_NAME_PATTERN = Pattern.compile("^[a-zA-Z0-9_]+$");

    private static final Map<String, String> PROFILE_TYPE_ALLOWLIST = Map.ofEntries(
            Map.entry("cpu", "process_cpu:cpu:nanoseconds:cpu:nanoseconds"),
            Map.entry("process_cpu:cpu:nanoseconds:cpu:nanoseconds", "process_cpu:cpu:nanoseconds:cpu:nanoseconds"),
            Map.entry("alloc_bytes", "memory:alloc_in_new_tlab_bytes:bytes:space:bytes"),
            Map.entry("memory:alloc_in_new_tlab_bytes:bytes:space:bytes", "memory:alloc_in_new_tlab_bytes:bytes:space:bytes"),
            Map.entry("alloc_objects", "memory:alloc_in_new_tlab_objects:count:objects:count"),
            Map.entry("memory:alloc_in_new_tlab_objects:count:objects:count", "memory:alloc_in_new_tlab_objects:count:objects:count"),
            Map.entry("inuse_space", "memory:inuse_space:bytes:space:bytes"),
            Map.entry("memory:inuse_space:bytes:space:bytes", "memory:inuse_space:bytes:space:bytes"),
            Map.entry("inuse_objects", "memory:inuse_objects:count:objects:count"),
            Map.entry("memory:inuse_objects:count:objects:count", "memory:inuse_objects:count:objects:count"),
            Map.entry("mutex_count", "mutex:contentions:count:contentions:count"),
            Map.entry("mutex:contentions:count:contentions:count", "mutex:contentions:count:contentions:count"),
            Map.entry("mutex_delay", "mutex:delay:nanoseconds:lock:nanoseconds"),
            Map.entry("mutex:delay:nanoseconds:lock:nanoseconds", "mutex:delay:nanoseconds:lock:nanoseconds"),
            Map.entry("block_count", "block:contentions:count:contentions:count"),
            Map.entry("block:contentions:count:contentions:count", "block:contentions:count:contentions:count"),
            Map.entry("block_delay", "block:delay:nanoseconds:block:nanoseconds"),
            Map.entry("block:delay:nanoseconds:block:nanoseconds", "block:delay:nanoseconds:block:nanoseconds"),
            Map.entry("wall", "wall:wall:nanoseconds:wall:nanoseconds"),
            Map.entry("wall:wall:nanoseconds:wall:nanoseconds", "wall:wall:nanoseconds:wall:nanoseconds")
    );

    private final ProfilingProperties properties;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;
    private final Semaphore concurrencyLimiter;
    private final Semaphore ingestLimiter;
    private final MeterRegistry meterRegistry;

    public ProfilingQueryAdapter(ProfilingProperties properties, ObjectMapper objectMapper) {
        this(properties, objectMapper, null);
    }

    @Autowired
    public ProfilingQueryAdapter(
            ProfilingProperties properties,
            ObjectMapper objectMapper,
            ObjectProvider<MeterRegistry> meterRegistryProvider) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(Math.max(200, properties.getConnectTimeoutMs())))
                .build();
        this.concurrencyLimiter = new Semaphore(Math.max(1, properties.getMaxConcurrentQueries()));
        this.ingestLimiter = new Semaphore(Math.max(1, properties.getMaxConcurrentIngest()));
        this.meterRegistry = meterRegistryProvider != null ? meterRegistryProvider.getIfAvailable() : null;
    }

    public int getMaxIngestBytes() {
        return properties.getMaxIngestBytes();
    }

    public void recordIngestRejected(String reason) {
        if (meterRegistry != null) {
            meterRegistry.counter("pulsetrace.profiling.ingest.requests", "status", "rejected", "reason", reason).increment();
        }
    }

    public ProfilingStatusResponse getStatus() {
        TenantContext.requireTenantId();
        if (!properties.isEnabled()) {
            return new ProfilingStatusResponse(false, false, "Continuous profiling is disabled in platform configuration.");
        }
        try {
            listLabelNames(null, null);
            return new ProfilingStatusResponse(true, true, "Profiling backend is reachable.");
        } catch (QueryTimeoutException e) {
            return new ProfilingStatusResponse(true, false, "Profiling backend timed out.");
        } catch (QueryOverloadException e) {
            return new ProfilingStatusResponse(true, false, "Profiling backend is currently unavailable.");
        }
    }

    public JsonNode listLabelNames(Long fromMs, Long toMs) {
        UUID tenantId = TenantContext.requireTenantId();
        TimeRange range = resolveTimeRange(fromMs, toMs);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("start", range.fromMs());
        body.put("end", range.toMs());
        return postConnectJson("/querier.v1.QuerierService/LabelNames", tenantId, body);
    }

    public JsonNode listLabelValues(String labelName, Long fromMs, Long toMs) {
        UUID tenantId = TenantContext.requireTenantId();
        if (labelName == null || !SAFE_LABEL_NAME_PATTERN.matcher(labelName.trim()).matches()) {
            throw new IllegalArgumentException("Invalid labelName");
        }
        TimeRange range = resolveTimeRange(fromMs, toMs);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", labelName.trim());
        body.put("start", range.fromMs());
        body.put("end", range.toMs());
        return postConnectJson("/querier.v1.QuerierService/LabelValues", tenantId, body);
    }

    public JsonNode listProfileTypes(Long fromMs, Long toMs) {
        UUID tenantId = TenantContext.requireTenantId();
        TimeRange range = resolveTimeRange(fromMs, toMs);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("start", range.fromMs());
        body.put("end", range.toMs());
        return postConnectJson("/querier.v1.QuerierService/ProfileTypes", tenantId, body);
    }

    public JsonNode selectFlamegraph(
            String profileType,
            String serviceName,
            String spanId,
            String traceId,
            Long fromMs,
            Long toMs,
            Integer maxNodes) {
        return selectFlamegraph(profileType, serviceName, null, spanId, traceId, fromMs, toMs, maxNodes);
    }

    public JsonNode selectFlamegraph(
            String profileType,
            String serviceName,
            String environment,
            String spanId,
            String traceId,
            Long fromMs,
            Long toMs,
            Integer maxNodes) {
        UUID tenantId = TenantContext.requireTenantId();
        String canonicalType = resolveCanonicalProfileType(profileType);
        TimeRange range = resolveTimeRange(fromMs, toMs);
        String selector = buildLabelSelector(canonicalType, serviceName, environment, spanId, traceId);
        int boundedMaxNodes = clampMaxNodes(maxNodes);

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("profileTypeID", canonicalType);
        body.put("labelSelector", selector);
        body.put("start", range.fromMs());
        body.put("end", range.toMs());
        body.put("maxNodes", boundedMaxNodes);
        return postConnectJson("/querier.v1.QuerierService/SelectMergeStacktraces", tenantId, body);
    }

    public JsonNode diffFlamegraph(
            String profileType,
            String serviceName,
            Long baselineFromMs,
            Long baselineToMs,
            Long comparisonFromMs,
            Long comparisonToMs,
            Integer maxNodes) {
        return diffFlamegraph(profileType, serviceName, null, baselineFromMs, baselineToMs,
                comparisonFromMs, comparisonToMs, maxNodes);
    }

    public JsonNode diffFlamegraph(
            String profileType,
            String serviceName,
            String environment,
            Long baselineFromMs,
            Long baselineToMs,
            Long comparisonFromMs,
            Long comparisonToMs,
            Integer maxNodes) {
        UUID tenantId = TenantContext.requireTenantId();
        String canonicalType = resolveCanonicalProfileType(profileType);
        if (baselineFromMs == null || baselineToMs == null || comparisonFromMs == null || comparisonToMs == null) {
            throw new IllegalArgumentException("baselineFrom, baselineTo, comparisonFrom, and comparisonTo are required");
        }
        TimeRange baseline = resolveTimeRange(baselineFromMs, baselineToMs);
        TimeRange comparison = resolveTimeRange(comparisonFromMs, comparisonToMs);
        String selector = buildLabelSelector(canonicalType, serviceName, environment, null, null);
        int boundedMaxNodes = clampMaxNodes(maxNodes);

        Map<String, Object> left = new LinkedHashMap<>();
        left.put("profileTypeID", canonicalType);
        left.put("labelSelector", selector);
        left.put("start", baseline.fromMs());
        left.put("end", baseline.toMs());

        Map<String, Object> right = new LinkedHashMap<>();
        right.put("profileTypeID", canonicalType);
        right.put("labelSelector", selector);
        right.put("start", comparison.fromMs());
        right.put("end", comparison.toMs());

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("left", left);
        body.put("right", right);
        body.put("maxNodes", boundedMaxNodes);
        return postConnectJson("/querier.v1.QuerierService/Diff", tenantId, body);
    }

    public TraceCorrelationResponse correlateTrace(
            String profileType,
            String serviceName,
            String environment,
            String spanId,
            String traceId,
            Long fromMs,
            Long toMs) {
        TenantContext.requireTenantId();
        String canonicalType = resolveCanonicalProfileType(profileType);
        if (serviceName == null || serviceName.isBlank()) {
            throw new IllegalArgumentException("serviceName is required");
        }
        TimeRange range = resolveTimeRange(fromMs, toMs);
        if (!properties.isEnabled()) {
            return new TraceCorrelationResponse(
                    serviceName, environment, canonicalType, traceId, spanId,
                    range.fromMs(), range.toMs(),
                    "UNAVAILABLE", "Profiling Disabled",
                    "Continuous profiling is disabled in platform configuration.",
                    0L, List.of(), null);
        }

        try {
            if (spanId != null && !spanId.isBlank()) {
                JsonNode spanFg = selectFlamegraph(
                        canonicalType, serviceName, environment, spanId, null,
                        range.fromMs(), range.toMs(), DEFAULT_MAX_NODES);
                long spanTotal = extractTotalSamples(spanFg);
                if (spanTotal > 0) {
                    return new TraceCorrelationResponse(
                            serviceName, environment, canonicalType, traceId, spanId,
                            range.fromMs(), range.toMs(),
                            "EXACT_SPAN", "Exact Span Correlation",
                            "Matched " + spanTotal + " profile samples explicitly tagged with span_id=" + spanId + ".",
                            spanTotal, extractTopHotspots(spanFg, 10), spanFg);
                }
            }

            JsonNode temporalFg = selectFlamegraph(
                    canonicalType, serviceName, environment, null, null,
                    range.fromMs(), range.toMs(), DEFAULT_MAX_NODES);
            long total = extractTotalSamples(temporalFg);
            if (total > 0) {
                return new TraceCorrelationResponse(
                        serviceName, environment, canonicalType, traceId, spanId,
                        range.fromMs(), range.toMs(),
                        "TEMPORAL_WINDOW", "Temporal Service-Window Correlation",
                        "Exact span_id metadata was not present in stored profile samples; showing service-level profile for "
                                + serviceName + " within the selected trace time window (temporal association only).",
                        total, extractTopHotspots(temporalFg, 10), temporalFg);
            }
            return new TraceCorrelationResponse(
                    serviceName, environment, canonicalType, traceId, spanId,
                    range.fromMs(), range.toMs(),
                    "UNAVAILABLE", "No Profile Data",
                    "No profile samples were recorded for " + serviceName + " in the selected window.",
                    0L, List.of(), null);
        } catch (QueryOverloadException | QueryTimeoutException e) {
            return new TraceCorrelationResponse(
                    serviceName, environment, canonicalType, traceId, spanId,
                    range.fromMs(), range.toMs(),
                    "UNAVAILABLE", "Profiling Backend Unavailable",
                    "Profiling backend is currently unreachable or timed out; trace data remains unaffected.",
                    0L, List.of(), null);
        }
    }

    public ProfileComparisonResponse compareProfiles(
            String profileType,
            String serviceName,
            String environment,
            Long baselineFromMs,
            Long baselineToMs,
            Long comparisonFromMs,
            Long comparisonToMs,
            Integer maxNodes) {
        TenantContext.requireTenantId();
        String canonicalType = resolveCanonicalProfileType(profileType);
        if (baselineFromMs == null || baselineToMs == null || comparisonFromMs == null || comparisonToMs == null) {
            throw new IllegalArgumentException("baselineFrom, baselineTo, comparisonFrom, and comparisonTo are required");
        }
        TimeRange baseline = resolveTimeRange(baselineFromMs, baselineToMs);
        TimeRange comparison = resolveTimeRange(comparisonFromMs, comparisonToMs);

        JsonNode leftNode = selectFlamegraph(
                canonicalType, serviceName, environment, null, null,
                baseline.fromMs(), baseline.toMs(), maxNodes);
        JsonNode rightNode = selectFlamegraph(
                canonicalType, serviceName, environment, null, null,
                comparison.fromMs(), comparison.toMs(), maxNodes);

        long leftTotal = extractTotalSamples(leftNode);
        long rightTotal = extractTotalSamples(rightNode);
        boolean baselineAvailable = leftTotal > 0;
        boolean comparisonAvailable = rightTotal > 0;

        JsonNode diffNode = null;
        if (baselineAvailable || comparisonAvailable) {
            diffNode = diffFlamegraph(
                    canonicalType, serviceName, environment,
                    baseline.fromMs(), baseline.toMs(),
                    comparison.fromMs(), comparison.toMs(), maxNodes);
        }

        List<ProfileMoverItem> movers = computeTopMovers(leftNode, leftTotal, rightNode, rightTotal, 15);
        long delta = rightTotal - leftTotal;
        Double deltaPct = leftTotal > 0 ? Math.round(((double) delta / leftTotal) * 10000.0) / 100.0 : null;

        String explanation;
        if (!baselineAvailable && !comparisonAvailable) {
            explanation = "Neither the baseline nor the comparison window contains recorded profile samples.";
        } else if (!baselineAvailable) {
            explanation = "Baseline window has no recorded profile samples; differences cannot be interpreted as a regression or improvement.";
        } else if (!comparisonAvailable) {
            explanation = "Comparison window has no recorded profile samples; zero samples indicates missing data rather than a performance improvement.";
        } else if (delta > 0) {
            explanation = String.format("Observed +%s%% total sample change between baseline and comparison windows.", deltaPct);
        } else if (delta < 0) {
            explanation = String.format("Observed %s%% total sample reduction between baseline and comparison windows.", deltaPct);
        } else {
            explanation = "Total profile sample volume is unchanged between the two windows.";
        }

        return new ProfileComparisonResponse(
                serviceName,
                environment,
                canonicalType,
                baseline.fromMs(),
                baseline.toMs(),
                comparison.fromMs(),
                comparison.toMs(),
                baselineAvailable,
                comparisonAvailable,
                leftTotal,
                rightTotal,
                delta,
                deltaPct,
                explanation,
                movers,
                diffNode
        );
    }

    public DeploymentComparisonResponse compareDeployment(
            String profileType,
            String serviceName,
            String environment,
            Instant deployedAt,
            int windowMinutes,
            Integer maxNodes) {
        if (deployedAt == null) {
            throw new IllegalArgumentException("deployedAt is required");
        }
        int boundedMinutes = Math.max(5, Math.min(windowMinutes, 360));
        long windowMs = Duration.ofMinutes(boundedMinutes).toMillis();
        long deployMs = deployedAt.toEpochMilli();
        ProfileComparisonResponse comparison = compareProfiles(
                profileType,
                serviceName,
                environment,
                deployMs - windowMs,
                deployMs,
                deployMs,
                deployMs + windowMs,
                maxNodes
        );
        return new DeploymentComparisonResponse(
                serviceName,
                environment,
                comparison.profileType(),
                deployedAt.toString(),
                boundedMinutes,
                "TEMPORAL_OBSERVATION",
                "Before/after deployment profiling comparison shows temporal changes around the deployment timestamp; corroborate with traces and SLO metrics before attributing root cause.",
                comparison
        );
    }

    public ForwardIngestResult forwardIngest(String queryString, String contentType, byte[] payload) {
        UUID tenantId = TenantContext.requireTenantId();
        if (!properties.isEnabled()) {
            recordIngestRejected("disabled");
            throw new QueryOverloadException("PROFILING_DISABLED", 503, "Continuous profiling is disabled");
        }
        if (payload == null || payload.length == 0) {
            recordIngestRejected("empty");
            throw new IllegalArgumentException("Profiling payload must not be empty");
        }
        if (payload.length > properties.getMaxIngestBytes()) {
            recordIngestRejected("oversized");
            throw new QueryOverloadException("PROFILING_PAYLOAD_TOO_LARGE", 413, "Profiling payload exceeds maximum allowed size");
        }
        return sendIngestRequest(
                tenantId,
                queryString,
                contentType,
                HttpRequest.BodyPublishers.ofByteArray(payload),
                payload.length);
    }

    public ForwardIngestResult forwardIngestFile(String queryString, String contentType, Path filePath, long byteLength) {
        UUID tenantId = TenantContext.requireTenantId();
        if (!properties.isEnabled()) {
            recordIngestRejected("disabled");
            throw new QueryOverloadException("PROFILING_DISABLED", 503, "Continuous profiling is disabled");
        }
        if (byteLength <= 0) {
            recordIngestRejected("empty");
            throw new IllegalArgumentException("Profiling payload must not be empty");
        }
        if (byteLength > properties.getMaxIngestBytes()) {
            recordIngestRejected("oversized");
            throw new QueryOverloadException("PROFILING_PAYLOAD_TOO_LARGE", 413, "Profiling payload exceeds maximum allowed size");
        }
        try {
            return sendIngestRequest(
                    tenantId,
                    queryString,
                    contentType,
                    HttpRequest.BodyPublishers.ofFile(filePath),
                    byteLength);
        } catch (IOException e) {
            recordIngestRejected("io_error");
            throw new QueryOverloadException("PROFILING_INGEST_IO_ERROR", 503, "Unable to read staged profile file: " + e.getMessage());
        }
    }

    private ForwardIngestResult sendIngestRequest(
            UUID tenantId,
            String queryString,
            String contentType,
            HttpRequest.BodyPublisher bodyPublisher,
            long byteLength) {
        if (!ingestLimiter.tryAcquire()) {
            recordIngestRejected("overload");
            throw new QueryOverloadException("PROFILING_INGEST_OVERLOAD", 503, "Profiling ingest concurrency limit reached");
        }
        try {
            String base = stripTrailingSlash(properties.getBaseUrl());
            String targetUrl = base + "/ingest" + (queryString != null && !queryString.isBlank() ? "?" + queryString : "");
            HttpRequest.Builder reqBuilder = HttpRequest.newBuilder()
                    .uri(URI.create(targetUrl))
                    .timeout(Duration.ofMillis(Math.max(500, properties.getRequestTimeoutMs())))
                    .header(SCOPE_ORG_HEADER, tenantId.toString())
                    .POST(bodyPublisher);
            if (contentType != null && !contentType.isBlank()) {
                reqBuilder.header("Content-Type", contentType);
            }
            HttpResponse<byte[]> resp = httpClient.send(reqBuilder.build(), HttpResponse.BodyHandlers.ofByteArray());
            if (resp.statusCode() >= 500) {
                recordIngestRejected("backend_5xx");
                throw new QueryOverloadException(
                        "PROFILING_BACKEND_ERROR",
                        503,
                        "Profiling backend returned status " + resp.statusCode());
            }
            if (meterRegistry != null) {
                String outcome = resp.statusCode() >= 200 && resp.statusCode() < 300 ? "accepted" : "rejected";
                meterRegistry.counter("pulsetrace.profiling.ingest.requests", "status", outcome, "reason", "http_" + resp.statusCode()).increment();
                meterRegistry.summary("pulsetrace.profiling.ingest.bytes").record(byteLength);
            }
            return new ForwardIngestResult(resp.statusCode(), resp.body());
        } catch (HttpTimeoutException e) {
            recordIngestRejected("timeout");
            throw new QueryTimeoutException("PROFILING_INGEST_TIMEOUT", "Profiling ingest timed out", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            recordIngestRejected("interrupted");
            throw new QueryOverloadException("PROFILING_INTERRUPTED", 503, "Profiling ingest interrupted");
        } catch (IOException e) {
            recordIngestRejected("unavailable");
            throw new QueryOverloadException("PROFILING_UNAVAILABLE", 503, "Profiling backend unavailable: " + e.getMessage());
        } finally {
            ingestLimiter.release();
        }
    }

    private JsonNode postConnectJson(String path, UUID tenantId, Map<String, Object> payload) {
        if (!properties.isEnabled()) {
            throw new QueryOverloadException("PROFILING_DISABLED", 503, "Continuous profiling is disabled");
        }
        if (!concurrencyLimiter.tryAcquire()) {
            throw new QueryOverloadException("PROFILING_OVERLOAD", 503, "Profiling query concurrency limit reached");
        }
        try {
            String base = stripTrailingSlash(properties.getBaseUrl());
            String json = objectMapper.writeValueAsString(payload);
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(base + path))
                    .timeout(Duration.ofMillis(Math.max(500, properties.getRequestTimeoutMs())))
                    .header("Content-Type", "application/json")
                    .header(SCOPE_ORG_HEADER, tenantId.toString())
                    .POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8))
                    .build();

            HttpResponse<InputStream> response = httpClient.send(request, HttpResponse.BodyHandlers.ofInputStream());
            byte[] bodyBytes = readBounded(response.body(), properties.getMaxResponseBytes());
            int status = response.statusCode();
            if (status == 400 || status == 422) {
                throw new IllegalArgumentException("Invalid profiling query: " + new String(bodyBytes, StandardCharsets.UTF_8));
            }
            if (status >= 500) {
                throw new QueryOverloadException("PROFILING_BACKEND_ERROR", 503, "Pyroscope returned HTTP " + status);
            }
            if (status < 200 || status >= 300) {
                throw new QueryOverloadException("PROFILING_BACKEND_ERROR", 503, "Unexpected Pyroscope HTTP " + status);
            }
            return bodyBytes.length == 0 ? objectMapper.createObjectNode() : objectMapper.readTree(bodyBytes);
        } catch (HttpTimeoutException e) {
            throw new QueryTimeoutException("PROFILING_TIMEOUT", "Profiling query timed out", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new QueryOverloadException("PROFILING_INTERRUPTED", 503, "Profiling query interrupted");
        } catch (IOException e) {
            throw new QueryOverloadException("PROFILING_UNAVAILABLE", 503, "Profiling backend unavailable: " + e.getMessage());
        } finally {
            concurrencyLimiter.release();
        }
    }

    static long extractTotalSamples(JsonNode response) {
        if (response == null || response.isNull()) {
            return 0L;
        }
        JsonNode fg = response.path("flamegraph");
        if (!fg.isMissingNode() && fg.has("total")) {
            return fg.path("total").asLong(0L);
        }
        return response.path("flamebearer").path("total").asLong(0L);
    }

    static List<HotspotItem> extractTopHotspots(JsonNode response, int limit) {
        Map<String, long[]> agg = aggregateByFunction(response);
        long total = extractTotalSamples(response);
        if (agg.isEmpty() || total <= 0) {
            return List.of();
        }
        return agg.entrySet().stream()
                .filter(e -> e.getValue()[0] > 0)
                .sorted((a, b) -> Long.compare(b.getValue()[0], a.getValue()[0]))
                .limit(limit)
                .map(e -> new HotspotItem(
                        e.getKey(),
                        e.getValue()[0],
                        e.getValue()[1],
                        Math.round(((double) e.getValue()[0] / total) * 10000.0) / 100.0))
                .toList();
    }

    static List<ProfileMoverItem> computeTopMovers(
            JsonNode leftNode, long leftTotal,
            JsonNode rightNode, long rightTotal,
            int limit) {
        Map<String, long[]> leftMap = aggregateByFunction(leftNode);
        Map<String, long[]> rightMap = aggregateByFunction(rightNode);
        Set<String> allFuncs = new HashSet<>();
        allFuncs.addAll(leftMap.keySet());
        allFuncs.addAll(rightMap.keySet());

        List<ProfileMoverItem> movers = new ArrayList<>();
        for (String fn : allFuncs) {
            long lSelf = leftMap.getOrDefault(fn, new long[]{0L, 0L})[0];
            long rSelf = rightMap.getOrDefault(fn, new long[]{0L, 0L})[0];
            if (lSelf == 0 && rSelf == 0) {
                continue;
            }
            long delta = rSelf - lSelf;
            double lPct = leftTotal > 0 ? Math.round(((double) lSelf / leftTotal) * 10000.0) / 100.0 : 0.0;
            double rPct = rightTotal > 0 ? Math.round(((double) rSelf / rightTotal) * 10000.0) / 100.0 : 0.0;
            double deltaPts = Math.round((rPct - lPct) * 100.0) / 100.0;
            String dir = delta > 0 ? "INCREASED" : (delta < 0 ? "DECREASED" : "UNCHANGED");
            movers.add(new ProfileMoverItem(fn, lSelf, rSelf, delta, lPct, rPct, deltaPts, dir));
        }
        movers.sort(Comparator.comparingLong((ProfileMoverItem m) -> Math.abs(m.deltaSelf())).reversed());
        return movers.size() > limit ? movers.subList(0, limit) : movers;
    }

    private static Map<String, long[]> aggregateByFunction(JsonNode response) {
        if (response == null || response.isNull()) {
            return Map.of();
        }
        JsonNode fg = response.has("flamegraph") ? response.path("flamegraph") : response.path("flamebearer");
        JsonNode names = fg.path("names");
        JsonNode levels = fg.path("levels");
        if (!names.isArray() || !levels.isArray() || names.isEmpty()) {
            return Map.of();
        }
        Map<String, long[]> map = new HashMap<>();
        for (JsonNode level : levels) {
            if (!level.isArray()) continue;
            for (int i = 0; i + 3 < level.size(); i += 4) {
                long totalVal = level.get(i + 1).asLong(0L);
                long selfVal = level.get(i + 2).asLong(0L);
                int nameIdx = level.get(i + 3).asInt(-1);
                if (nameIdx <= 0 || nameIdx >= names.size()) {
                    continue;
                }
                String fn = names.get(nameIdx).asText("");
                if (fn.isBlank()) {
                    continue;
                }
                long[] acc = map.computeIfAbsent(fn, k -> new long[]{0L, 0L});
                acc[0] += selfVal;
                acc[1] += totalVal;
            }
        }
        return map;
    }

    private static byte[] readBounded(InputStream is, int maxBytes) throws IOException {
        try (is) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int total = 0;
            int n;
            while ((n = is.read(buf)) != -1) {
                total += n;
                if (total > maxBytes) {
                    throw new QueryOverloadException(
                            "PROFILING_RESPONSE_TOO_LARGE",
                            503,
                            "Profiling response exceeded maxResponseBytes (" + maxBytes + ")");
                }
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        }
    }

    static String resolveCanonicalProfileType(String raw) {
        if (raw == null || raw.isBlank()) {
            return "process_cpu:cpu:nanoseconds:cpu:nanoseconds";
        }
        String canonical = PROFILE_TYPE_ALLOWLIST.get(raw.trim());
        if (canonical == null) {
            throw new IllegalArgumentException("Unsupported profileType: " + raw);
        }
        return canonical;
    }

    static TimeRange resolveTimeRange(Long fromMs, Long toMs) {
        long now = Instant.now().toEpochMilli();
        long to = toMs != null ? toMs : now;
        long from = fromMs != null ? fromMs : (to - DEFAULT_RANGE_MS);
        if (from <= 0 || to <= 0 || from >= to) {
            throw new IllegalArgumentException("Invalid time range: from must be positive and strictly less than to");
        }
        if ((to - from) > MAX_RANGE_MS) {
            throw new IllegalArgumentException("Time range exceeds maximum allowed window of 7 days");
        }
        return new TimeRange(from, to);
    }

    static String buildLabelSelector(
            String canonicalType,
            String serviceName,
            String environment,
            String spanId,
            String traceId) {
        StringBuilder sb = new StringBuilder("{");
        boolean hasEntry = false;
        if (serviceName != null && !serviceName.isBlank()) {
            validateSafeLabelValue("serviceName", serviceName);
            sb.append("service_name=\"").append(serviceName.trim()).append("\"");
            hasEntry = true;
        }
        if (environment != null && !environment.isBlank()) {
            validateSafeLabelValue("environment", environment);
            if (hasEntry) sb.append(",");
            sb.append("environment=\"").append(environment.trim()).append("\"");
            hasEntry = true;
        }
        if (spanId != null && !spanId.isBlank()) {
            validateSafeLabelValue("spanId", spanId);
            if (hasEntry) sb.append(",");
            sb.append("span_id=\"").append(spanId.trim()).append("\"");
            hasEntry = true;
        }
        if (traceId != null && !traceId.isBlank()) {
            validateSafeLabelValue("traceId", traceId);
            if (hasEntry) sb.append(",");
            sb.append("trace_id=\"").append(traceId.trim()).append("\"");
            hasEntry = true;
        }
        if (!hasEntry) {
            throw new IllegalArgumentException("serviceName is required");
        }
        sb.append("}");
        return sb.toString();
    }

    private static void validateSafeLabelValue(String field, String value) {
        String trimmed = value.trim();
        if (trimmed.length() > 128 || !SAFE_VALUE_PATTERN.matcher(trimmed).matches()) {
            throw new IllegalArgumentException("Invalid characters in " + field);
        }
    }

    private static int clampMaxNodes(Integer maxNodes) {
        if (maxNodes == null) {
            return DEFAULT_MAX_NODES;
        }
        if (maxNodes < 1) {
            throw new IllegalArgumentException("maxNodes must be positive");
        }
        return Math.min(maxNodes, MAX_ALLOWED_NODES);
    }

    private static String stripTrailingSlash(String url) {
        if (url == null || url.isBlank()) {
            return "http://localhost:4040";
        }
        return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }

    public record TimeRange(long fromMs, long toMs) {}

    public record ForwardIngestResult(int statusCode, byte[] body) {}
}
