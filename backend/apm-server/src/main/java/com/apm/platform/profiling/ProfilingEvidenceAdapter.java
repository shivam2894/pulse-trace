package com.apm.platform.profiling;

import com.apm.platform.controlplane.service.ProfilingEvidencePort;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

import java.time.Instant;
import java.util.List;

/**
 * Bridges apm-control-plane RCA analysis to the tenant-scoped ProfilingQueryAdapter.
 */
@Component
public class ProfilingEvidenceAdapter implements ProfilingEvidencePort {

    private final ProfilingQueryAdapter adapter;
    private final ProfilingProperties properties;

    public ProfilingEvidenceAdapter(ProfilingQueryAdapter adapter, ProfilingProperties properties) {
        this.adapter = adapter;
        this.properties = properties;
    }

    @Override
    public Observation observeWindow(String serviceName, String environment, Instant from, Instant to) {
        if (!properties.isEnabled() || serviceName == null || serviceName.isBlank()) {
            return null;
        }
        long fromMs = from != null ? from.toEpochMilli() : Instant.now().minusSeconds(3600).toEpochMilli();
        long toMs = to != null ? to.toEpochMilli() : Instant.now().toEpochMilli();
        JsonNode fg = adapter.selectFlamegraph("cpu", serviceName, environment, null, null, fromMs, toMs, 1024);
        long total = ProfilingQueryAdapter.extractTotalSamples(fg);
        if (total <= 0) {
            return null;
        }
        List<Hotspot> hotspots = ProfilingQueryAdapter.extractTopHotspots(fg, 5).stream()
                .map(h -> new Hotspot(h.functionName(), h.selfValue(), h.totalValue(), h.pctOfTotal()))
                .toList();
        String topFn = hotspots.isEmpty() ? "unknown" : hotspots.get(0).functionName() + " (" + hotspots.get(0).pctOfTotal() + "% self)";
        return new Observation(
                true,
                serviceName,
                "process_cpu:cpu:nanoseconds:cpu:nanoseconds",
                total,
                fromMs,
                toMs,
                "TEMPORAL_ASSOCIATION",
                "Observed CPU profile activity for " + serviceName + " during incident window; top frame: " + topFn + ".",
                "Service-level temporal overlap within the RCA window; does not independently prove causation without trace/metric corroboration.",
                hotspots
        );
    }
}
