package com.apm.platform.controlplane.api;

import com.apm.platform.controlplane.api.dto.SloAndReleaseDtos.*;
import com.apm.platform.controlplane.security.TenantContext;
import com.apm.platform.controlplane.service.SloService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/slos")
public class SloController {

    private final SloService sloService;

    public SloController(SloService sloService) {
        this.sloService = sloService;
    }

    @GetMapping
    public List<SloResponse> listSlos() {
        return sloService.listSlos(TenantContext.requireTenantId());
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAnyRole('ORG_ADMIN', 'OPERATOR', 'DEVELOPER', 'ADMIN')")
    public SloResponse createSlo(@Valid @RequestBody SloCreateRequest request, Authentication auth) {
        String actor = auth != null ? auth.getName() : "system";
        return sloService.createSlo(TenantContext.requireTenantId(), actor, request);
    }

    @GetMapping("/{id}")
    public SloResponse getSlo(@PathVariable UUID id) {
        return sloService.getSlo(TenantContext.requireTenantId(), id);
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAnyRole('ORG_ADMIN', 'OPERATOR', 'DEVELOPER', 'ADMIN')")
    public SloResponse updateSlo(@PathVariable UUID id, @Valid @RequestBody SloCreateRequest request, Authentication auth) {
        String actor = auth != null ? auth.getName() : "system";
        return sloService.updateSlo(TenantContext.requireTenantId(), id, actor, request);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAnyRole('ORG_ADMIN', 'OPERATOR', 'ADMIN')")
    public void deleteSlo(@PathVariable UUID id, Authentication auth) {
        String actor = auth != null ? auth.getName() : "system";
        sloService.deleteSlo(TenantContext.requireTenantId(), id, actor);
    }

    @GetMapping("/{id}/status")
    public SloStatusResponse getSloStatus(@PathVariable UUID id) {
        return sloService.evaluateStatus(TenantContext.requireTenantId(), id);
    }

    @GetMapping("/{id}/error-budget")
    public ErrorBudgetDto getErrorBudget(@PathVariable UUID id) {
        return sloService.evaluateStatus(TenantContext.requireTenantId(), id).errorBudget();
    }

    @GetMapping("/{id}/burn-rate")
    public List<BurnRateWindowPairDto> getBurnRate(@PathVariable UUID id) {
        return sloService.evaluateStatus(TenantContext.requireTenantId(), id).burnWindows();
    }

    @GetMapping("/{id}/history")
    public SloHistoryResponse getHistory(@PathVariable UUID id) {
        return sloService.getHistory(TenantContext.requireTenantId(), id);
    }

    @PostMapping("/{id}/evaluate")
    @PreAuthorize("hasAnyRole('ORG_ADMIN', 'OPERATOR', 'DEVELOPER', 'ADMIN')")
    public SloStatusResponse evaluateAndSync(@PathVariable UUID id) {
        return sloService.evaluateAndSyncAlert(TenantContext.requireTenantId(), id);
    }
}
