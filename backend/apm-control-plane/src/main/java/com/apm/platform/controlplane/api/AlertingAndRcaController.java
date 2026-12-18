package com.apm.platform.controlplane.api;

import com.apm.platform.controlplane.security.TenantContext;

import com.apm.platform.controlplane.api.dto.AlertingDtos.*;
import com.apm.platform.controlplane.service.AlertRuleAndLifecycleService;
import com.apm.platform.controlplane.service.AuditService;
import com.apm.platform.controlplane.service.NotificationDispatchService;
import com.apm.platform.controlplane.service.RcaAnalysisService;
import com.apm.platform.storage.clickhouse.AlertStorageDtos.AlertSignalDefinition;
import jakarta.validation.Valid;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1")
public class AlertingAndRcaController {

    private final AlertRuleAndLifecycleService alertService;
    private final NotificationDispatchService notificationService;
    private final RcaAnalysisService rcaService;

    public AlertingAndRcaController(
            AlertRuleAndLifecycleService alertService,
            NotificationDispatchService notificationService,
            RcaAnalysisService rcaService
    ) {
        this.alertService = alertService;
        this.notificationService = notificationService;
        this.rcaService = rcaService;
    }

    @GetMapping("/alerts/signals")
    public List<AlertSignalDefinition> listSignals() {
        return alertService.listSignals();
    }

    @GetMapping("/alerts/rules")
    public List<AlertRuleResponse> listRules() {
        return alertService.listRules(TenantContext.requireTenantId());
    }

    @PostMapping("/alerts/rules")
    @ResponseStatus(org.springframework.http.HttpStatus.CREATED)
    public AlertRuleResponse createRule(@Valid @RequestBody AlertRuleCreateRequest req, Authentication auth) {
        return alertService.createRule(TenantContext.requireTenantId(), actor(auth), req);
    }

    @PutMapping("/alerts/rules/{ruleId}")
    public AlertRuleResponse updateRule(@PathVariable UUID ruleId, @Valid @RequestBody AlertRuleCreateRequest req) {
        return alertService.updateRule(TenantContext.requireTenantId(), ruleId, req);
    }

    @DeleteMapping("/alerts/rules/{ruleId}")
    @ResponseStatus(org.springframework.http.HttpStatus.NO_CONTENT)
    public void deleteRule(@PathVariable UUID ruleId) {
        alertService.deleteRule(TenantContext.requireTenantId(), ruleId);
    }

    @PostMapping("/alerts/rules/{ruleId}/evaluate")
    public AlertEvaluationResultResponse evaluateRule(@PathVariable UUID ruleId) {
        return alertService.evaluateRuleById(TenantContext.requireTenantId(), ruleId);
    }

    @PostMapping("/alerts/evaluate-all")
    public List<AlertEvaluationResultResponse> evaluateAll() {
        return alertService.evaluateAllForTenant(TenantContext.requireTenantId());
    }

    @GetMapping("/alerts/instances")
    public List<AlertInstanceResponse> listInstances(@RequestParam(required = false) String state) {
        return alertService.listInstances(TenantContext.requireTenantId(), state);
    }

    @PostMapping("/alerts/instances/{instanceId}/acknowledge")
    public AlertInstanceResponse acknowledge(
            @PathVariable UUID instanceId,
            @RequestBody(required = false) ActionNoteRequest body,
            Authentication auth
    ) {
        return alertService.acknowledge(TenantContext.requireTenantId(), instanceId, actor(auth), body != null ? body.note() : null);
    }

    @PostMapping("/alerts/instances/{instanceId}/resolve")
    public AlertInstanceResponse resolve(
            @PathVariable UUID instanceId,
            @RequestBody(required = false) ActionNoteRequest body,
            Authentication auth
    ) {
        return alertService.resolve(TenantContext.requireTenantId(), instanceId, actor(auth), body != null ? body.note() : null);
    }

    @PostMapping("/alerts/instances/{instanceId}/silence")
    public AlertInstanceResponse silence(
            @PathVariable UUID instanceId,
            @Valid @RequestBody SilenceRequest body,
            Authentication auth
    ) {
        return alertService.silence(TenantContext.requireTenantId(), instanceId, actor(auth), body.durationMinutes(), body.reason());
    }

    @GetMapping("/alerts/history")
    public List<AlertHistoryResponse> listHistory(@RequestParam(required = false) UUID instanceId) {
        return alertService.listHistory(TenantContext.requireTenantId(), instanceId);
    }

    @GetMapping("/alerts/baseline-preview")
    public BaselinePreviewResponse previewBaseline(
            @RequestParam String signal,
            @RequestParam(required = false) String service,
            @RequestParam(required = false) String environment,
            @RequestParam(defaultValue = "EWMA") String method,
            @RequestParam(defaultValue = "3.0") Double sensitivity,
            @RequestParam(defaultValue = "24") Integer windowHours,
            @RequestParam(defaultValue = "10") Integer minDataPoints
    ) {
        return alertService.previewBaseline(
                TenantContext.requireTenantId(), signal, service, environment, method, sensitivity, windowHours, minDataPoints);
    }

    @GetMapping("/notifications/channels")
    public List<NotificationChannelResponse> listChannels() {
        return notificationService.listChannels(TenantContext.requireTenantId());
    }

    @PostMapping("/notifications/channels")
    @ResponseStatus(org.springframework.http.HttpStatus.CREATED)
    public NotificationChannelResponse createChannel(@Valid @RequestBody NotificationChannelCreateRequest req, Authentication auth) {
        return notificationService.createChannel(TenantContext.requireTenantId(), actor(auth), req);
    }

    @DeleteMapping("/notifications/channels/{channelId}")
    @ResponseStatus(org.springframework.http.HttpStatus.NO_CONTENT)
    public void deleteChannel(@PathVariable UUID channelId) {
        notificationService.deleteChannel(TenantContext.requireTenantId(), channelId);
    }

    @PostMapping("/notifications/channels/{channelId}/test")
    public NotificationDeliveryResponse testChannel(@PathVariable UUID channelId) {
        return notificationService.sendTestNotification(TenantContext.requireTenantId(), channelId);
    }

    @GetMapping("/notifications/deliveries")
    public List<NotificationDeliveryResponse> listDeliveries() {
        return notificationService.listDeliveries(TenantContext.requireTenantId());
    }

    @GetMapping("/rca/analyze")
    public RcaAnalysisResponse analyzeRca(
            @RequestParam String service,
            @RequestParam(required = false) String environment,
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to
    ) {
        return rcaService.analyze(TenantContext.requireTenantId(), service, environment, from, to);
    }

    private static String actor(Authentication auth) {
        return auth != null && auth.getName() != null ? auth.getName() : "admin";
    }
}
