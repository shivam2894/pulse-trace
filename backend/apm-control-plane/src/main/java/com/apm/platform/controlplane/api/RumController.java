package com.apm.platform.controlplane.api;

import com.apm.platform.controlplane.security.TenantContext;

import com.apm.platform.controlplane.domain.ApplicationEntity;
import com.apm.platform.controlplane.domain.ApplicationStatus;
import com.apm.platform.controlplane.repository.ApplicationRepository;
import com.apm.platform.controlplane.security.ApiKeyPrincipal;
import com.apm.platform.controlplane.service.AuditService;
import com.apm.platform.storage.clickhouse.ClickHouseRumService;
import com.apm.platform.storage.clickhouse.Phase8Dtos.*;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/v1/rum")
public class RumController {

    private final ClickHouseRumService rumService;
    private final ApplicationRepository applicationRepository;

    public RumController(ClickHouseRumService rumService, ApplicationRepository applicationRepository) {
        this.rumService = rumService;
        this.applicationRepository = applicationRepository;
    }

    @PostMapping("/ingest")
    public ResponseEntity<Map<String, Object>> ingest(
            Authentication authentication,
            @RequestBody RumIngestBatchRequestDto request) {
        if (authentication == null || !(authentication.getPrincipal() instanceof ApiKeyPrincipal principal)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        if (!TenantContext.requireTenantId().equals(principal.tenantId())) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of(
                    "error", "TENANT_MISMATCH",
                    "message", "API key tenant is not authorized for this single-tenant deployment"
            ));
        }
        ApplicationEntity app = applicationRepository
                .findByIdAndTenantId(principal.applicationId(), principal.tenantId())
                .orElse(null);
        if (app == null || app.getStatus() != ApplicationStatus.ACTIVE) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of(
                    "error", "APPLICATION_INACTIVE_OR_MISSING",
                    "message", "Authenticated application is missing or archived"
            ));
        }
        String defaultEnv = principal.environmentId() != null ? principal.environmentId().toString() : "default";
        int accepted = rumService.ingestEvents(
                principal.tenantId(),
                principal.applicationId(),
                app.getServiceName(),
                defaultEnv,
                request
        );
        return ResponseEntity.accepted().body(Map.of("accepted", accepted));
    }

    @GetMapping("/overview")
    public RumOverviewDto getOverview(
            @RequestParam(required = false) String appName,
            @RequestParam(required = false) String environment,
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to) {
        return rumService.getOverview(TenantContext.requireTenantId(), appName, environment, from, to);
    }

    @GetMapping("/routes")
    public List<RumRoutePerformanceDto> getRoutes(
            @RequestParam(required = false) String appName,
            @RequestParam(required = false) String environment,
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to,
            @RequestParam(defaultValue = "30") int limit) {
        return rumService.getRoutes(TenantContext.requireTenantId(), appName, environment, from, to, limit);
    }

    @GetMapping("/errors")
    public List<RumErrorSummaryDto> getErrors(
            @RequestParam(required = false) String appName,
            @RequestParam(required = false) String environment,
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to,
            @RequestParam(defaultValue = "50") int limit) {
        return rumService.getErrors(TenantContext.requireTenantId(), appName, environment, from, to, limit);
    }
}
