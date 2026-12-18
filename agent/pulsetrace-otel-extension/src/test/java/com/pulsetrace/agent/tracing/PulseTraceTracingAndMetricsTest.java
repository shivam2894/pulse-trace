package com.pulsetrace.agent.tracing;

import com.pulsetrace.agent.config.DynamicAgentConfig;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.TraceFlags;
import io.opentelemetry.api.trace.TraceState;
import io.opentelemetry.context.Context;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.resources.Resource;
import io.opentelemetry.sdk.testing.trace.TestSpanData;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.data.StatusData;
import io.opentelemetry.sdk.trace.export.SpanExporter;
import io.opentelemetry.sdk.trace.samplers.SamplingDecision;
import io.opentelemetry.sdk.trace.samplers.SamplingResult;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class PulseTraceTracingAndMetricsTest {

    @Test
    void dynamicSamplerRespondsToLiveRateChanges() {
        AtomicReference<DynamicAgentConfig> ref = new AtomicReference<>(
                new DynamicAgentConfig("e1", 0.0, 500, false, Collections.emptyList()));
        PulseTraceDynamicSampler sampler = new PulseTraceDynamicSampler(ref);

        SamplingResult dropResult = sampler.shouldSample(
                Context.root(),
                "0123456789abcdef0123456789abcdef",
                "GET /api/test",
                SpanKind.SERVER,
                Attributes.empty(),
                Collections.emptyList());
        assertEquals(SamplingDecision.DROP, dropResult.getDecision());

        ref.set(new DynamicAgentConfig("e2", 1.0, 500, false, Collections.emptyList()));
        SamplingResult sampleResult = sampler.shouldSample(
                Context.root(),
                "0123456789abcdef0123456789abcdef",
                "GET /api/test",
                SpanKind.SERVER,
                Attributes.empty(),
                Collections.emptyList());
        assertEquals(SamplingDecision.RECORD_AND_SAMPLE, sampleResult.getDecision());

        // Remote sampled parent overrides 0.0 rate
        ref.set(new DynamicAgentConfig("e3", 0.0, 500, false, Collections.emptyList()));
        SpanContext remoteParent = SpanContext.createFromRemoteParent(
                "0123456789abcdef0123456789abcdef",
                "0123456789abcdef",
                TraceFlags.getSampled(),
                TraceState.getDefault());
        SamplingResult parentSampled = sampler.shouldSample(
                Context.root().with(Span.wrap(remoteParent)),
                "0123456789abcdef0123456789abcdef",
                "child",
                SpanKind.CLIENT,
                Attributes.empty(),
                Collections.emptyList());
        assertEquals(SamplingDecision.RECORD_AND_SAMPLE, parentSampled.getDecision());
    }

    @Test
    void spanExporterEnrichesTransactionNameAndSlowTag() {
        AtomicReference<DynamicAgentConfig> ref = new AtomicReference<>(
                new DynamicAgentConfig("e1", 1.0, 200, false, List.of("/api/orders/{orderId}/items")));
        List<SpanData> exported = new ArrayList<>();
        SpanExporter delegate = new SpanExporter() {
            @Override
            public CompletableResultCode export(Collection<SpanData> spans) {
                exported.addAll(spans);
                return CompletableResultCode.ofSuccess();
            }
            @Override public CompletableResultCode flush() { return CompletableResultCode.ofSuccess(); }
            @Override public CompletableResultCode shutdown() { return CompletableResultCode.ofSuccess(); }
        };

        PulseTraceSpanExporter wrapper = new PulseTraceSpanExporter(delegate, ref);

        SpanData fastOrderSpan = TestSpanData.builder()
                .setHasEnded(true)
                .setName("GET")
                .setKind(SpanKind.SERVER)
                .setStartEpochNanos(1_000_000_000L)
                .setEndEpochNanos(1_050_000_000L) // 50 ms
                .setStatus(StatusData.ok())
                .setResource(Resource.empty())
                .setAttributes(Attributes.of(
                        AttributeKey.stringKey("http.request.method"), "GET",
                        AttributeKey.stringKey("url.path"), "/api/orders/abc-999/items"))
                .build();

        SpanData slowUuidSpan = TestSpanData.builder()
                .setHasEnded(true)
                .setName("POST")
                .setKind(SpanKind.SERVER)
                .setStartEpochNanos(1_000_000_000L)
                .setEndEpochNanos(1_350_000_000L) // 350 ms >= 200 ms
                .setStatus(StatusData.ok())
                .setResource(Resource.empty())
                .setAttributes(Attributes.of(
                        AttributeKey.stringKey("http.request.method"), "POST",
                        AttributeKey.stringKey("url.path"), "/api/users/550e8400-e29b-41d4-a716-446655440000/12345"))
                .build();

        wrapper.export(List.of(fastOrderSpan, slowUuidSpan));
        assertEquals(2, exported.size());

        SpanData out1 = exported.get(0);
        assertEquals("GET /api/orders/{orderId}/items", out1.getAttributes().get(PulseTraceSpanExporter.ATTR_TRANSACTION_NAME));
        assertNull(out1.getAttributes().get(PulseTraceSpanExporter.ATTR_SLOW));

        SpanData out2 = exported.get(1);
        assertEquals("POST /api/users/{uuid}/{id}", out2.getAttributes().get(PulseTraceSpanExporter.ATTR_TRANSACTION_NAME));
        assertEquals(Boolean.TRUE, out2.getAttributes().get(PulseTraceSpanExporter.ATTR_SLOW));
        assertEquals(200L, out2.getAttributes().get(PulseTraceSpanExporter.ATTR_SLOW_THRESHOLD_MS));
    }
}
