package com.pulsetrace.agent.tracing;

import com.pulsetrace.agent.config.DynamicAgentConfig;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.context.Context;
import io.opentelemetry.sdk.trace.data.LinkData;
import io.opentelemetry.sdk.trace.samplers.Sampler;
import io.opentelemetry.sdk.trace.samplers.SamplingResult;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Dynamic ParentBased + TraceIdRatioBased sampler driven by {@link DynamicAgentConfig#samplingRate()}.
 * Caches the underlying ratio sampler for the active rate to avoid per-span allocations.
 */
public final class PulseTraceDynamicSampler implements Sampler {

    private final AtomicReference<DynamicAgentConfig> dynamicConfigRef;
    private volatile double cachedRate = -1.0;
    private volatile Sampler cachedRootSampler;

    public PulseTraceDynamicSampler(AtomicReference<DynamicAgentConfig> dynamicConfigRef) {
        this.dynamicConfigRef = dynamicConfigRef;
        refreshSampler(dynamicConfigRef.get().samplingRate());
    }

    @Override
    public SamplingResult shouldSample(
            Context parentContext,
            String traceId,
            String name,
            SpanKind spanKind,
            Attributes attributes,
            List<LinkData> parentLinks) {
        SpanContext parentSpanContext = Span.fromContext(parentContext).getSpanContext();
        if (parentSpanContext.isValid()) {
            return parentSpanContext.isSampled()
                    ? SamplingResult.recordAndSample()
                    : SamplingResult.drop();
        }
        double rate = dynamicConfigRef.get().samplingRate();
        Sampler delegate = getOrRefreshSampler(rate);
        return delegate.shouldSample(parentContext, traceId, name, spanKind, attributes, parentLinks);
    }

    private Sampler getOrRefreshSampler(double rate) {
        if (Double.compare(rate, cachedRate) != 0 || cachedRootSampler == null) {
            return refreshSampler(rate);
        }
        return cachedRootSampler;
    }

    private synchronized Sampler refreshSampler(double rate) {
        if (Double.compare(rate, cachedRate) != 0 || cachedRootSampler == null) {
            cachedRootSampler = Sampler.traceIdRatioBased(rate);
            cachedRate = rate;
        }
        return cachedRootSampler;
    }

    @Override
    public String getDescription() {
        return "PulseTraceDynamicSampler{rate=" + dynamicConfigRef.get().samplingRate() + "}";
    }
}
