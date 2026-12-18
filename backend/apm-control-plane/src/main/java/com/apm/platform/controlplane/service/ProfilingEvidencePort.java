package com.apm.platform.controlplane.service;

import java.time.Instant;
import java.util.List;

/**
 * Port allowing control-plane RCA to query optional continuous profiling observations
 * without coupling apm-control-plane to a specific profiling backend.
 */
public interface ProfilingEvidencePort {

    Observation observeWindow(String serviceName, String environment, Instant from, Instant to);

    record Hotspot(
            String functionName,
            long selfValue,
            long totalValue,
            double pctOfTotal
    ) {}

    record Observation(
            boolean available,
            String serviceName,
            String profileType,
            long totalSamples,
            long fromMs,
            long toMs,
            String correlationStrength,
            String summary,
            String limitations,
            List<Hotspot> topHotspots
    ) {}
}
