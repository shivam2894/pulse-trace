package com.apm.platform.controlplane.api;

import com.apm.platform.controlplane.security.TenantContext;

import com.apm.platform.controlplane.service.AuditService;
import com.apm.platform.storage.clickhouse.ClickHouseQueryBuilderService;
import com.apm.platform.storage.clickhouse.QueryBuilderDtos.*;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/query-builder")
public class QueryBuilderController {

    private final ClickHouseQueryBuilderService queryBuilderService;

    public QueryBuilderController(ClickHouseQueryBuilderService queryBuilderService) {
        this.queryBuilderService = queryBuilderService;
    }

    @GetMapping("/metadata")
    public QueryMetadataResponse metadata() {
        return queryBuilderService.getMetadata();
    }

    @PostMapping("/execute")
    public QueryExecutionResponse execute(@RequestBody QuerySpecRequest request) {
        return queryBuilderService.execute(TenantContext.requireTenantId(), request);
    }
}
