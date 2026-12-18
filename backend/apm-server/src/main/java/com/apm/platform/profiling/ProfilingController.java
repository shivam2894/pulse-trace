package com.apm.platform.profiling;

import com.apm.platform.profiling.ProfilingDtos.DeploymentComparisonResponse;
import com.apm.platform.profiling.ProfilingDtos.ProfileComparisonResponse;
import com.apm.platform.profiling.ProfilingDtos.ProfilingStatusResponse;
import com.apm.platform.profiling.ProfilingDtos.TraceCorrelationResponse;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

import java.time.Instant;

@RestController
@RequestMapping("/api/v1/profiling")
public class ProfilingController {

    private final ProfilingQueryAdapter adapter;

    public ProfilingController(ProfilingQueryAdapter adapter) {
        this.adapter = adapter;
    }

    @GetMapping("/status")
    @PreAuthorize("@authz.hasPermission('TELEMETRY_READ')")
    public ProfilingStatusResponse status() {
        return adapter.getStatus();
    }

    @GetMapping("/labels")
    @PreAuthorize("@authz.hasPermission('TELEMETRY_READ')")
    public JsonNode listLabels(
            @RequestParam(required = false) Long from,
            @RequestParam(required = false) Long to) {
        return adapter.listLabelNames(from, to);
    }

    @GetMapping("/label-values")
    @PreAuthorize("@authz.hasPermission('TELEMETRY_READ')")
    public JsonNode listLabelValues(
            @RequestParam String labelName,
            @RequestParam(required = false) Long from,
            @RequestParam(required = false) Long to) {
        return adapter.listLabelValues(labelName, from, to);
    }

    @GetMapping("/profile-types")
    @PreAuthorize("@authz.hasPermission('TELEMETRY_READ')")
    public JsonNode listProfileTypes(
            @RequestParam(required = false) Long from,
            @RequestParam(required = false) Long to) {
        return adapter.listProfileTypes(from, to);
    }

    @GetMapping("/flamegraph")
    @PreAuthorize("@authz.hasPermission('TELEMETRY_READ')")
    public JsonNode flamegraph(
            @RequestParam(defaultValue = "cpu") String profileType,
            @RequestParam String serviceName,
            @RequestParam(required = false) String environment,
            @RequestParam(required = false) String spanId,
            @RequestParam(required = false) String traceId,
            @RequestParam(required = false) Long from,
            @RequestParam(required = false) Long to,
            @RequestParam(required = false) Integer maxNodes) {
        return adapter.selectFlamegraph(profileType, serviceName, environment, spanId, traceId, from, to, maxNodes);
    }

    @GetMapping("/diff")
    @PreAuthorize("@authz.hasPermission('TELEMETRY_READ')")
    public JsonNode diff(
            @RequestParam(defaultValue = "cpu") String profileType,
            @RequestParam String serviceName,
            @RequestParam(required = false) String environment,
            @RequestParam Long baselineFrom,
            @RequestParam Long baselineTo,
            @RequestParam Long comparisonFrom,
            @RequestParam Long comparisonTo,
            @RequestParam(required = false) Integer maxNodes) {
        return adapter.diffFlamegraph(
                profileType, serviceName, environment, baselineFrom, baselineTo, comparisonFrom, comparisonTo, maxNodes);
    }

    @GetMapping("/compare")
    @PreAuthorize("@authz.hasPermission('TELEMETRY_READ')")
    public ProfileComparisonResponse compare(
            @RequestParam(defaultValue = "cpu") String profileType,
            @RequestParam String serviceName,
            @RequestParam(required = false) String environment,
            @RequestParam Long baselineFrom,
            @RequestParam Long baselineTo,
            @RequestParam Long comparisonFrom,
            @RequestParam Long comparisonTo,
            @RequestParam(required = false) Integer maxNodes) {
        return adapter.compareProfiles(
                profileType, serviceName, environment, baselineFrom, baselineTo, comparisonFrom, comparisonTo, maxNodes);
    }

    @GetMapping("/trace-correlation")
    @PreAuthorize("@authz.hasPermission('TELEMETRY_READ')")
    public TraceCorrelationResponse traceCorrelation(
            @RequestParam(defaultValue = "cpu") String profileType,
            @RequestParam String serviceName,
            @RequestParam(required = false) String environment,
            @RequestParam(required = false) String spanId,
            @RequestParam(required = false) String traceId,
            @RequestParam(required = false) Long from,
            @RequestParam(required = false) Long to) {
        return adapter.correlateTrace(profileType, serviceName, environment, spanId, traceId, from, to);
    }

    @GetMapping("/deployment-comparison")
    @PreAuthorize("@authz.hasPermission('TELEMETRY_READ')")
    public DeploymentComparisonResponse deploymentComparison(
            @RequestParam(defaultValue = "cpu") String profileType,
            @RequestParam String serviceName,
            @RequestParam(required = false) String environment,
            @RequestParam Instant deployedAt,
            @RequestParam(defaultValue = "30") int windowMinutes,
            @RequestParam(required = false) Integer maxNodes) {
        return adapter.compareDeployment(profileType, serviceName, environment, deployedAt, windowMinutes, maxNodes);
    }
}
