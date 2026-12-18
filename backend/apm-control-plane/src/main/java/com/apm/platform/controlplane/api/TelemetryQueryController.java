package com.apm.platform.controlplane.api;

import com.apm.platform.controlplane.security.TenantContext;

import com.apm.platform.controlplane.service.AuditService;
import com.apm.platform.storage.clickhouse.ClickHouseTelemetryQueryService;
import com.apm.platform.storage.clickhouse.TelemetryDtos.*;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.List;

@RestController
@RequestMapping("/api/v1/telemetry")
public class TelemetryQueryController {

    private final ClickHouseTelemetryQueryService queryService;

    public TelemetryQueryController(ClickHouseTelemetryQueryService queryService) {
        this.queryService = queryService;
    }

    @GetMapping("/services")
    public List<ServiceSummaryDto> listServices(
            @RequestParam(required = false) String environment,
            @RequestParam(required = false) String search,
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to,
            @RequestParam(defaultValue = "false") boolean compareDayBefore) {
        return queryService.listServices(
                TenantContext.requireTenantId(), environment, search, from, to, compareDayBefore);
    }

    @GetMapping("/services/timeseries")
    public ServiceTimeSeriesDto getServiceTimeSeries(
            @RequestParam(required = false) String service,
            @RequestParam(required = false) String environment,
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to,
            @RequestParam(defaultValue = "false") boolean compareDayBefore) {
        return queryService.getServiceTimeSeries(
                TenantContext.requireTenantId(), service, environment, from, to, compareDayBefore);
    }

    @GetMapping("/traces")
    public TraceSearchResponse searchTraces(
            @RequestParam(required = false) String service,
            @RequestParam(required = false) String environment,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) Double minDurationMs,
            @RequestParam(required = false) String search,
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to,
            @RequestParam(defaultValue = "50") int limit,
            @RequestParam(defaultValue = "0") int offset) {
        return queryService.searchTraces(
                TenantContext.requireTenantId(),
                service,
                environment,
                status,
                minDurationMs,
                search,
                from,
                to,
                limit,
                offset);
    }

    @GetMapping("/traces/{traceId}")
    public TraceDetailDto getTraceDetail(@PathVariable String traceId) {
        return queryService.getTraceDetail(TenantContext.requireTenantId(), traceId);
    }

    @GetMapping("/errors")
    public ErrorGroupSearchResponse searchErrors(
            @RequestParam(required = false) String service,
            @RequestParam(required = false) String environment,
            @RequestParam(required = false) String exceptionType,
            @RequestParam(required = false) String search,
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to,
            @RequestParam(defaultValue = "50") int limit,
            @RequestParam(defaultValue = "0") int offset) {
        return queryService.searchErrorGroups(
                TenantContext.requireTenantId(),
                service,
                environment,
                exceptionType,
                search,
                from,
                to,
                limit,
                offset);
    }

    @GetMapping("/errors/{fingerprint}")
    public ErrorGroupDetailDto getErrorGroupDetail(
            @PathVariable String fingerprint,
            @RequestParam(required = false) String service,
            @RequestParam(required = false) String environment,
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to) {
        return queryService.getErrorGroupDetail(
                TenantContext.requireTenantId(),
                fingerprint,
                service,
                environment,
                from,
                to);
    }
}
