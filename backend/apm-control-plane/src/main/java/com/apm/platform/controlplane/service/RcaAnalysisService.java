package com.apm.platform.controlplane.service;

import com.apm.platform.controlplane.api.dto.AlertingDtos.RcaAnalysisResponse;
import com.apm.platform.controlplane.api.dto.AlertingDtos.RcaCandidateDto;
import com.apm.platform.controlplane.api.dto.AlertingDtos.RcaDeploymentCorrelationDto;
import com.apm.platform.controlplane.api.dto.AlertingDtos.RcaProfilingEvidenceDto;
import com.apm.platform.controlplane.api.dto.AlertingDtos.RcaProfilingHotspotDto;
import com.apm.platform.controlplane.api.dto.SloAndReleaseDtos.DeploymentRegressionResponse;
import com.apm.platform.controlplane.domain.AlertInstanceEntity;
import com.apm.platform.controlplane.domain.DeploymentMarkerEntity;
import com.apm.platform.controlplane.repository.AlertInstanceRepository;
import com.apm.platform.controlplane.repository.DeploymentMarkerRepository;
import com.apm.platform.storage.clickhouse.AlertStorageDtos.RcaNodeSignalSummary;
import com.apm.platform.storage.clickhouse.ClickHouseDbmService;
import com.apm.platform.storage.clickhouse.ClickHouseRcaEvidenceService;
import com.apm.platform.storage.clickhouse.ClickHouseTopologyService;
import com.apm.platform.storage.clickhouse.TopologyDtos.TopologyEdgeDto;
import com.apm.platform.storage.clickhouse.TopologyDtos.TopologyGraphDto;
import com.apm.platform.storage.clickhouse.TopologyDtos.TopologyNodeDto;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.*;

/**
 * Deterministic, explainable graph-based Causal Root-Cause Analysis (RCA) engine.
 * Combines Phase 6 service topology, per-node onset timestamps, baseline vs peak deltas,
 * HikariCP pool saturation, trace/error evidence, and active firing alerts.
 */
@Service
public class RcaAnalysisService {

    private final ClickHouseTopologyService topologyService;
    private final ClickHouseRcaEvidenceService rcaEvidenceService;
    private final AlertInstanceRepository alertInstanceRepository;
    private final DeploymentMarkerRepository deploymentMarkerRepository;
    private final DeploymentMarkerService deploymentMarkerService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private ProfilingEvidencePort profilingEvidencePort;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private ClickHouseDbmService clickHouseDbmService;

    @org.springframework.beans.factory.annotation.Autowired
    public RcaAnalysisService(
            ClickHouseTopologyService topologyService,
            ClickHouseRcaEvidenceService rcaEvidenceService,
            AlertInstanceRepository alertInstanceRepository,
            DeploymentMarkerRepository deploymentMarkerRepository,
            DeploymentMarkerService deploymentMarkerService
    ) {
        this.topologyService = topologyService;
        this.rcaEvidenceService = rcaEvidenceService;
        this.alertInstanceRepository = alertInstanceRepository;
        this.deploymentMarkerRepository = deploymentMarkerRepository;
        this.deploymentMarkerService = deploymentMarkerService;
    }

    public RcaAnalysisService(
            ClickHouseTopologyService topologyService,
            ClickHouseRcaEvidenceService rcaEvidenceService,
            AlertInstanceRepository alertInstanceRepository
    ) {
        this(topologyService, rcaEvidenceService, alertInstanceRepository, null, null);
    }

    public RcaAnalysisResponse analyze(
            UUID tenantId,
            String targetService,
            String environment,
            Instant from,
            Instant to
    ) {
        if (targetService == null || targetService.isBlank()) {
            throw new IllegalArgumentException("service is required for RCA analysis");
        }
        long t0 = System.currentTimeMillis();
        Instant end = to != null ? to : Instant.now();
        Instant start = from != null ? from : end.minus(Duration.ofHours(1));
        String target = targetService.trim();

        TopologyGraphDto graph = topologyService.getTopology(
                tenantId, environment, target, 3, null, null, start, end);

        List<TopologyNodeDto> nodes = graph.nodes();
        List<TopologyEdgeDto> edges = graph.edges();
        if (nodes.isEmpty()) {
            return new RcaAnalysisResponse(
                    target, environment, start, end,
                    "No topology or telemetry evidence found for " + target + " in the selected window.",
                    List.of(), 0, 0, System.currentTimeMillis() - t0);
        }

        Map<String, List<RcaDeploymentCorrelationDto>> deployCorrByService = new HashMap<>();
        List<RcaDeploymentCorrelationDto> allDeployCorrelations = new ArrayList<>();
        if (deploymentMarkerRepository != null && deploymentMarkerService != null) {
            Set<String> nodeNames = new HashSet<>();
            nodes.forEach(n -> nodeNames.add(n.id()));
            nodeNames.add(target);
            List<DeploymentMarkerEntity> recentDeploys =
                    deploymentMarkerRepository.findByTenantIdAndDeployedAtBetweenOrderByDeployedAtDesc(
                            tenantId, start.minus(Duration.ofMinutes(30)), end);
            for (DeploymentMarkerEntity dm : recentDeploys) {
                if (!nodeNames.contains(dm.getServiceName())) continue;
                String regClass = "POSSIBLE_DEPLOYMENT_CORRELATION";
                String regSummary = "Deployment " + dm.getVersion() + " (" + dm.getStatus() + ") occurred at " + dm.getDeployedAt();
                try {
                    DeploymentRegressionResponse reg = deploymentMarkerService.analyzeRegression(tenantId, dm.getId(), 30);
                    regClass = reg.classification();
                    regSummary = reg.summary();
                } catch (Exception ignored) {
                }
                RcaDeploymentCorrelationDto dto = new RcaDeploymentCorrelationDto(
                        dm.getId(), dm.getServiceName(), dm.getEnvironment(), dm.getVersion(),
                        dm.getStatus(), dm.getDeployedAt(), regClass, regSummary);
                allDeployCorrelations.add(dto);
                deployCorrByService.computeIfAbsent(dm.getServiceName(), k -> new ArrayList<>()).add(dto);
            }
        }

        Map<String, RcaNodeSignalSummary> evidenceByNode =
                rcaEvidenceService.collectNodeEvidence(tenantId, environment, start, end, nodes);

        List<AlertInstanceEntity> activeAlerts = alertInstanceRepository.findByTenantIdAndStateInOrderByUpdatedAtDesc(
                tenantId, List.of("FIRING", "ACKNOWLEDGED"));
        Map<String, List<UUID>> alertsByNode = new HashMap<>();
        int totalCorrelatedAlerts = 0;
        for (AlertInstanceEntity a : activeAlerts) {
            if (a.getServiceName() != null) {
                alertsByNode.computeIfAbsent(a.getServiceName(), k -> new ArrayList<>()).add(a.getId());
                totalCorrelatedAlerts++;
            }
        }

        // BFS from target along outgoing dependency edges (target -> dependency)
        Map<String, List<String>> adj = new HashMap<>();
        for (TopologyEdgeDto e : edges) {
            adj.computeIfAbsent(e.source(), k -> new ArrayList<>()).add(e.target());
        }
        Map<String, Integer> hopDistance = new LinkedHashMap<>();
        Map<String, String> parentInChain = new HashMap<>();
        Queue<String> queue = new ArrayDeque<>();
        hopDistance.put(target, 0);
        queue.add(target);
        while (!queue.isEmpty()) {
            String cur = queue.poll();
            int d = hopDistance.get(cur);
            for (String next : adj.getOrDefault(cur, List.of())) {
                if (!hopDistance.containsKey(next)) {
                    hopDistance.put(next, d + 1);
                    parentInChain.put(next, cur);
                    queue.add(next);
                }
            }
        }

        RcaNodeSignalSummary targetEv = evidenceByNode.get(target);
        Instant targetOnset = targetEv != null ? targetEv.onsetTime() : null;

        boolean anyDependencyDegraded = false;
        Map<String, Boolean> degradedMap = new HashMap<>();
        for (TopologyNodeDto node : nodes) {
            RcaNodeSignalSummary ev = evidenceByNode.get(node.id());
            boolean deg = isDegraded(node, ev, alertsByNode.containsKey(node.id()));
            degradedMap.put(node.id(), deg);
            if (deg && hopDistance.getOrDefault(node.id(), 0) >= 1) {
                anyDependencyDegraded = true;
            }
        }

        List<RcaCandidateDto> candidates = new ArrayList<>();
        for (TopologyNodeDto node : nodes) {
            String id = node.id();
            int hop = hopDistance.getOrDefault(id, -1);
            boolean isTarget = id.equals(target);
            boolean isDependency = hop >= 1;
            RcaNodeSignalSummary ev = evidenceByNode.get(id);
            boolean degraded = degradedMap.getOrDefault(id, false);
            List<UUID> nodeAlerts = alertsByNode.getOrDefault(id, List.of());

            if (!degraded && nodeAlerts.isEmpty() && !isTarget) {
                continue;
            }

            List<String> bullets = new ArrayList<>();
            int score = 0;

            if (isDependency) {
                score += 30;
                bullets.add("Downstream dependency of " + target + " (" + hop + " hop" + (hop > 1 ? "s" : "") + ", type=" + node.nodeType() + ")");
                boolean hasDegradedChild = adj.getOrDefault(id, List.of()).stream()
                        .anyMatch(child -> degradedMap.getOrDefault(child, false));
                if (!hasDegradedChild && degraded) {
                    score += 15;
                    bullets.add("Terminal degraded dependency in causal chain (no degraded dependencies below it)");
                }
            } else if (isTarget && !anyDependencyDegraded && degraded) {
                score += 20;
                bullets.add("Target service shows internal degradation with no degraded downstream dependencies");
            }

            Instant nodeOnset = ev != null ? ev.onsetTime() : null;
            boolean temporalPrecedence = false;
            if (nodeOnset != null && (targetOnset == null || !nodeOnset.isAfter(targetOnset))) {
                temporalPrecedence = true;
                score += 25;
                if (targetOnset != null && nodeOnset.isBefore(targetOnset)) {
                    score += 10;
                    bullets.add("Strict temporal precedence: onset at " + nodeOnset + " (precedes symptom onset " + targetOnset + ")");
                } else {
                    bullets.add("Temporal precedence: onset at " + nodeOnset + (targetOnset != null ? " (at/before symptom onset " + targetOnset + ")" : ""));
                }
            } else if (nodeOnset != null) {
                bullets.add("Onset observed at " + nodeOnset + " (after symptom onset " + targetOnset + ")");
            }

            if (ev != null) {
                boolean latSpike = ev.peakP95Ms() >= Math.max(ev.baselineP95Ms() * 1.6, ev.baselineP95Ms() + 40.0);
                boolean errSpike = ev.peakErrorRatePct() >= Math.max(ev.baselineErrorRatePct() + 2.0, 1.0);
                if (latSpike) {
                    score += 15;
                    bullets.add(String.format(Locale.US, "P95 latency elevated: baseline %.1f ms -> peak %.1f ms", ev.baselineP95Ms(), ev.peakP95Ms()));
                }
                if (errSpike) {
                    score += 15;
                    bullets.add(String.format(Locale.US, "Error rate elevated: baseline %.2f%% -> peak %.2f%%", ev.baselineErrorRatePct(), ev.peakErrorRatePct()));
                }
                if (ev.peakPendingConnections() > 0) {
                    score += 10;
                    bullets.add(String.format(Locale.US, "HikariCP pending connection threads peaked at %.0f", ev.peakPendingConnections()));
                }
                if (!ev.sampleTraceIds().isEmpty() || !ev.sampleErrorFingerprints().isEmpty()) {
                    score += 10;
                    bullets.add("Direct trace/error evidence linked (" + ev.sampleTraceIds().size() + " traces, " + ev.sampleErrorFingerprints().size() + " error groups)");
                }
            }

            if (!nodeAlerts.isEmpty()) {
                score += 10;
                bullets.add(nodeAlerts.size() + " active firing/acknowledged alert(s) on this node");
            }

            List<RcaDeploymentCorrelationDto> nodeDeploys = deployCorrByService.getOrDefault(id, List.of());
            boolean hasRegressingDeploy = false;
            for (RcaDeploymentCorrelationDto dc : nodeDeploys) {
                bullets.add("Deployment v" + dc.version() + " (" + dc.classification() + ") at " + dc.deployedAt());
                if ("REGRESSION_OBSERVED".equals(dc.classification()) || "POSSIBLE_DEPLOYMENT_CORRELATION".equals(dc.classification())) {
                    hasRegressingDeploy = true;
                }
            }

            score = Math.min(100, score);
            boolean hasDirectEvidence = ev != null && (!ev.sampleTraceIds().isEmpty()
                    || !ev.sampleErrorFingerprints().isEmpty()
                    || ev.peakPendingConnections() > 0
                    || !nodeAlerts.isEmpty());

            String classification;
            if (isDependency && degraded && temporalPrecedence && hasDirectEvidence && score >= 75) {
                classification = "CONFIRMED_CAUSE";
            } else if ((isDependency && degraded && score >= 50)
                    || (isTarget && !anyDependencyDegraded && degraded && score >= 45 && !hasRegressingDeploy)) {
                classification = "LIKELY_UPSTREAM_CAUSE";
            } else if (hasRegressingDeploy && degraded) {
                classification = "POSSIBLE_DEPLOYMENT_CORRELATION";
            } else if (!degraded && !hasDirectEvidence && nodeDeploys.isEmpty()) {
                classification = "INSUFFICIENT_EVIDENCE";
            } else {
                classification = "OBSERVED_CORRELATION";
            }

            candidates.add(new RcaCandidateDto(
                    id,
                    node.nodeType(),
                    classification,
                    score,
                    nodeOnset,
                    ev != null ? ev.baselineP95Ms() : node.p95LatencyMs(),
                    ev != null ? ev.peakP95Ms() : node.p95LatencyMs(),
                    ev != null ? ev.baselineErrorRatePct() : node.errorRate(),
                    ev != null ? ev.peakErrorRatePct() : node.errorRate(),
                    ev != null ? ev.peakPendingConnections() : 0.0,
                    bullets,
                    ev != null ? ev.sampleTraceIds() : List.of(),
                    ev != null ? ev.sampleErrorFingerprints() : List.of(),
                    nodeAlerts
            ));
        }

        candidates.sort(Comparator.comparingInt(RcaCandidateDto::evidenceScore).reversed()
                .thenComparing(RcaCandidateDto::onsetTime, Comparator.nullsLast(Comparator.naturalOrder())));

        String summary = buildCausalChainSummary(target, candidates, parentInChain);
        if (clickHouseDbmService != null) {
            try {
                var dbm = clickHouseDbmService.getDbmWaitEvidenceSummary(tenantId, start, end);
                if (dbm != null && (dbm.blockedSessions() > 0 || dbm.maxWaitMs() >= 500.0)) {
                    summary = summary + " Database contention detected: " + dbm.blockedSessions()
                            + " blocked session(s) (top wait: " + (dbm.topWaitEvent().isBlank() ? "lock" : dbm.topWaitEvent())
                            + ", max wait: " + dbm.maxWaitMs() + "ms).";
                }
            } catch (Exception ignored) {
                // DBM enrichment is best-effort during RCA
            }
        }
        List<RcaProfilingEvidenceDto> profilingEvidence = collectProfilingEvidence(target, candidates, environment, start, end);
        return new RcaAnalysisResponse(
                target,
                environment,
                start,
                end,
                summary,
                candidates,
                nodes.size(),
                totalCorrelatedAlerts,
                System.currentTimeMillis() - t0,
                allDeployCorrelations,
                profilingEvidence
        );
    }

    private List<RcaProfilingEvidenceDto> collectProfilingEvidence(
            String target,
            List<RcaCandidateDto> candidates,
            String environment,
            Instant start,
            Instant end
    ) {
        if (profilingEvidencePort == null) {
            return List.of();
        }
        LinkedHashSet<String> services = new LinkedHashSet<>();
        services.add(target);
        for (RcaCandidateDto c : candidates) {
            if ("SERVICE".equalsIgnoreCase(c.nodeType()) && services.size() < 3) {
                services.add(c.nodeId());
            }
        }
        List<RcaProfilingEvidenceDto> results = new ArrayList<>();
        for (String svc : services) {
            try {
                ProfilingEvidencePort.Observation obs = profilingEvidencePort.observeWindow(svc, environment, start, end);
                if (obs != null && obs.available()) {
                    List<RcaProfilingHotspotDto> hotspots = obs.topHotspots().stream()
                            .map(h -> new RcaProfilingHotspotDto(h.functionName(), h.selfValue(), h.totalValue(), h.pctOfTotal()))
                            .toList();
                    results.add(new RcaProfilingEvidenceDto(
                            obs.serviceName(),
                            obs.profileType(),
                            obs.totalSamples(),
                            obs.fromMs(),
                            obs.toMs(),
                            obs.correlationStrength(),
                            obs.summary(),
                            obs.limitations(),
                            hotspots
                    ));
                }
            } catch (Exception ignored) {
                // Profiling is an optional diagnostic signal and must never fail RCA
            }
        }
        return results;
    }

    private static boolean isDegraded(TopologyNodeDto node, RcaNodeSignalSummary ev, boolean hasActiveAlert) {
        if ("ERROR".equals(node.health()) || "DEGRADED".equals(node.health()) || hasActiveAlert) {
            return true;
        }
        if (ev == null) {
            return false;
        }
        boolean latSpike = ev.peakP95Ms() >= Math.max(ev.baselineP95Ms() * 1.6, ev.baselineP95Ms() + 40.0);
        boolean errSpike = ev.peakErrorRatePct() >= Math.max(ev.baselineErrorRatePct() + 2.0, 1.0);
        return latSpike || errSpike || ev.peakPendingConnections() > 0;
    }

    private static String buildCausalChainSummary(
            String target,
            List<RcaCandidateDto> candidates,
            Map<String, String> parentInChain
    ) {
        if (candidates.isEmpty()) {
            return "No abnormal degradation detected on " + target + " or its dependencies.";
        }
        RcaCandidateDto top = candidates.get(0);
        if (top.nodeId().equals(target)) {
            return String.format(Locale.US, "%s (%s, score %d/100): internal degradation (%.1f ms peak P95, %.2f%% peak error)",
                    top.nodeId(), top.classification(), top.evidenceScore(), top.peakP95Ms(), top.peakErrorRatePct());
        }
        List<String> chain = new ArrayList<>();
        String cur = top.nodeId();
        Set<String> seen = new HashSet<>();
        while (cur != null && seen.add(cur)) {
            chain.add(cur);
            if (cur.equals(target)) break;
            cur = parentInChain.get(cur);
        }
        return String.join(" -> ", chain)
                + String.format(Locale.US, " (%s on %s: %.1f ms peak P95, %.2f%% peak error)",
                top.classification(), top.nodeId(), top.peakP95Ms(), top.peakErrorRatePct());
    }
}
