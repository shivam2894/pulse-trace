package com.pulsetrace.agent.tracing;

import com.pulsetrace.agent.config.DynamicAgentConfig;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.common.AttributesBuilder;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.trace.data.DelegatingSpanData;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SpanExporter;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;

/**
 * SpanExporter wrapper that enriches ended spans with PulseTrace business-transaction
 * naming, URL normalization, and slow-request classification without mutating read-only
 * {@code ReadableSpan} instances in {@code SpanProcessor.onEnd}.
 */
public final class PulseTraceSpanExporter implements SpanExporter {

    private static final int MAX_TX_NAME_CACHE = 1024;
    private final ConcurrentHashMap<String, String> txNameCache = new ConcurrentHashMap<>();
    private volatile List<String> cachedRulesRef;

    public static final AttributeKey<String> ATTR_TRANSACTION_NAME =
            AttributeKey.stringKey("pulsetrace.transaction.name");
    public static final AttributeKey<String> ATTR_TRANSACTION_TYPE =
            AttributeKey.stringKey("pulsetrace.transaction.type");
    public static final AttributeKey<Boolean> ATTR_SLOW =
            AttributeKey.booleanKey("pulsetrace.slow");
    public static final AttributeKey<Long> ATTR_SLOW_THRESHOLD_MS =
            AttributeKey.longKey("pulsetrace.slow_threshold_ms");

    private static final AttributeKey<String> HTTP_ROUTE = AttributeKey.stringKey("http.route");
    private static final AttributeKey<String> URL_PATH = AttributeKey.stringKey("url.path");
    private static final AttributeKey<String> HTTP_TARGET = AttributeKey.stringKey("http.target");
    private static final AttributeKey<String> HTTP_REQUEST_METHOD = AttributeKey.stringKey("http.request.method");
    private static final AttributeKey<String> HTTP_METHOD = AttributeKey.stringKey("http.method");

    private static final Pattern UUID_PATTERN = Pattern.compile(
            "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");
    private static final Pattern NUMERIC_SEGMENT_PATTERN = Pattern.compile("/\\d+(?=/|$)");

    private final SpanExporter delegate;
    private final AtomicReference<DynamicAgentConfig> dynamicConfigRef;

    public PulseTraceSpanExporter(
            SpanExporter delegate,
            AtomicReference<DynamicAgentConfig> dynamicConfigRef) {
        this.delegate = delegate;
        this.dynamicConfigRef = dynamicConfigRef;
    }

    @Override
    public CompletableResultCode export(Collection<SpanData> spans) {
        DynamicAgentConfig cfg = dynamicConfigRef.get();
        List<String> rules = cfg.urlNormalizationRules();
        if (cachedRulesRef != rules) {
            txNameCache.clear();
            cachedRulesRef = rules;
        }
        List<SpanData> enriched = new ArrayList<>(spans.size());
        for (SpanData span : spans) {
            enriched.add(enrichSpan(span, cfg, txNameCache));
        }
        return delegate.export(enriched);
    }

    static SpanData enrichSpan(SpanData span, DynamicAgentConfig cfg) {
        return enrichSpan(span, cfg, null);
    }

    static SpanData enrichSpan(SpanData span, DynamicAgentConfig cfg, ConcurrentHashMap<String, String> cache) {
        Attributes attrs = span.getAttributes();
        long durationMs = (span.getEndEpochNanos() - span.getStartEpochNanos()) / 1_000_000L;
        boolean isSlow = durationMs >= cfg.slowRequestThresholdMs();
        boolean isServerSpan = span.getKind() == SpanKind.SERVER;

        String txName = null;
        if (isServerSpan) {
            String method = firstNonNull(attrs.get(HTTP_REQUEST_METHOD), attrs.get(HTTP_METHOD));
            String route = firstNonNull(attrs.get(HTTP_ROUTE), attrs.get(URL_PATH), attrs.get(HTTP_TARGET));
            if (route != null) {
                String cacheKey = cache != null ? (method != null ? method + " " + route : route) : null;
                if (cacheKey != null) {
                    txName = cache.get(cacheKey);
                }
                if (txName == null) {
                    String normalized = normalizeRoute(route, cfg.urlNormalizationRules());
                    txName = (method != null ? method + " " : "") + normalized;
                    if (cacheKey != null && cache.size() < MAX_TX_NAME_CACHE) {
                        cache.putIfAbsent(cacheKey, txName);
                    }
                }
            }
        }

        if (!isSlow && txName == null) {
            return span;
        }

        AttributesBuilder builder = attrs.toBuilder();
        if (txName != null) {
            builder.put(ATTR_TRANSACTION_NAME, txName);
            builder.put(ATTR_TRANSACTION_TYPE, "request");
        }
        if (isSlow) {
            builder.put(ATTR_SLOW, true);
            builder.put(ATTR_SLOW_THRESHOLD_MS, cfg.slowRequestThresholdMs());
        }
        Attributes updated = builder.build();
        return new EnrichedSpanData(span, updated);
    }

    public static String normalizeRoute(String rawPath, List<String> rules) {
        if (rawPath == null || rawPath.isEmpty()) {
            return "/";
        }
        int queryIdx = rawPath.indexOf('?');
        String path = queryIdx >= 0 ? rawPath.substring(0, queryIdx) : rawPath;

        if (rules != null) {
            for (String rule : rules) {
                if (rule == null || rule.isBlank()) {
                    continue;
                }
                if (matchesTemplate(path, rule)) {
                    return rule;
                }
            }
        }

        if (!containsDigits(path)) {
            return path;
        }
        String normalized = UUID_PATTERN.matcher(path).replaceAll("{uuid}");
        normalized = NUMERIC_SEGMENT_PATTERN.matcher(normalized).replaceAll("/{id}");
        return normalized;
    }

    private static boolean containsDigits(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= '0' && c <= '9') {
                return true;
            }
        }
        return false;
    }

    private static boolean matchesTemplate(String path, String template) {
        String[] pathParts = path.split("/");
        String[] tmplParts = template.split("/");
        if (pathParts.length != tmplParts.length) {
            return false;
        }
        for (int i = 0; i < tmplParts.length; i++) {
            String t = tmplParts[i];
            if (t.startsWith("{") && t.endsWith("}")) {
                if (pathParts[i].isEmpty()) {
                    return false;
                }
            } else if (!t.equals(pathParts[i])) {
                return false;
            }
        }
        return true;
    }

    private static String firstNonNull(String... values) {
        for (String v : values) {
            if (v != null && !v.isBlank()) {
                return v;
            }
        }
        return null;
    }

    @Override
    public CompletableResultCode flush() {
        return delegate.flush();
    }

    @Override
    public CompletableResultCode shutdown() {
        return delegate.shutdown();
    }

    private static final class EnrichedSpanData extends DelegatingSpanData {
        private final Attributes enrichedAttributes;

        EnrichedSpanData(SpanData delegate, Attributes enrichedAttributes) {
            super(delegate);
            this.enrichedAttributes = enrichedAttributes;
        }

        @Override
        public Attributes getAttributes() {
            return enrichedAttributes;
        }

        @Override
        public int getTotalAttributeCount() {
            return enrichedAttributes.size();
        }
    }
}
