package com.apm.platform.controlplane.api;

import com.apm.platform.controlplane.security.TenantContext;

import com.apm.platform.controlplane.service.AuditService;
import com.apm.platform.storage.clickhouse.ClickHouseLogQueryService;
import com.apm.platform.storage.clickhouse.Phase8Dtos.*;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.List;

@RestController
@RequestMapping("/api/v1/logs")
public class LogController {

    private final ClickHouseLogQueryService logQueryService;

    public LogController(ClickHouseLogQueryService logQueryService) {
        this.logQueryService = logQueryService;
    }

    @GetMapping
    public LogSearchResponseDto searchLogs(
            @RequestParam(required = false) String service,
            @RequestParam(required = false) String environment,
            @RequestParam(required = false) String severity,
            @RequestParam(required = false) String search,
            @RequestParam(required = false) String traceId,
            @RequestParam(required = false) String spanId,
            @RequestParam(required = false) String hostName,
            @RequestParam(required = false) String attrKey,
            @RequestParam(required = false) String attrValue,
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to,
            @RequestParam(defaultValue = "50") int limit,
            @RequestParam(defaultValue = "0") int offset) {
        return logQueryService.searchLogs(
                TenantContext.requireTenantId(),
                service,
                environment,
                severity,
                search,
                traceId,
                spanId,
                hostName,
                attrKey,
                attrValue,
                from,
                to,
                limit,
                offset);
    }

    @GetMapping("/histogram")
    public List<LogHistogramBucketDto> getHistogram(
            @RequestParam(required = false) String service,
            @RequestParam(required = false) String environment,
            @RequestParam(required = false) String severity,
            @RequestParam(required = false) String search,
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to) {
        return logQueryService.getLogHistogram(
                TenantContext.requireTenantId(), service, environment, severity, search, from, to);
    }

    @GetMapping("/by-trace/{traceId}")
    public List<LogRecordDto> getLogsByTrace(
            @PathVariable String traceId,
            @RequestParam(defaultValue = "100") int limit) {
        return logQueryService.getLogsForTrace(TenantContext.requireTenantId(), traceId, limit);
    }
}
