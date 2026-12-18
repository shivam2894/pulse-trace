package com.apm.platform.controlplane.api;

import com.apm.platform.controlplane.security.TenantContext;

import com.apm.platform.controlplane.service.AuditService;
import com.apm.platform.controlplane.service.AuditService.AuditEventDto;
import org.springframework.data.domain.Page;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/audit")
@PreAuthorize("@authz.hasPermission('AUDIT_READ')")
public class AuditController {

    private final AuditService auditService;

    public AuditController(AuditService auditService) {
        this.auditService = auditService;
    }

    @GetMapping
    public AuditPageResponse listAuditEvents(
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to,
            @RequestParam(required = false) String action,
            @RequestParam(required = false) String actor,
            @RequestParam(required = false) String resourceType,
            @RequestParam(required = false) UUID resourceId,
            @RequestParam(required = false) String outcome,
            @RequestParam(required = false) String q,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size,
            @RequestParam(defaultValue = "desc") String sort
    ) {
        Page<AuditEventDto> result = auditService.query(
                TenantContext.requireTenantId(),
                from,
                to,
                action,
                actor,
                resourceType,
                resourceId,
                outcome,
                q,
                page,
                size,
                sort
        );
        return new AuditPageResponse(
                result.getContent(),
                result.getNumber(),
                result.getSize(),
                result.getTotalElements(),
                result.getTotalPages()
        );
    }

    public record AuditPageResponse(
            List<AuditEventDto> items,
            int page,
            int size,
            long totalElements,
            int totalPages
    ) {
    }
}
