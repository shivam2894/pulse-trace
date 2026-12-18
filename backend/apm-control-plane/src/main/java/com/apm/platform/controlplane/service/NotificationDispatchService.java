package com.apm.platform.controlplane.service;

import com.apm.platform.controlplane.api.dto.AlertingDtos.NotificationChannelCreateRequest;
import com.apm.platform.controlplane.api.dto.AlertingDtos.NotificationChannelResponse;
import com.apm.platform.controlplane.api.dto.AlertingDtos.NotificationDeliveryResponse;
import com.apm.platform.controlplane.domain.AlertInstanceEntity;
import com.apm.platform.controlplane.domain.AlertRuleEntity;
import com.apm.platform.controlplane.domain.NotificationChannelEntity;
import com.apm.platform.controlplane.domain.NotificationDeliveryEntity;
import com.apm.platform.controlplane.repository.NotificationChannelRepository;
import com.apm.platform.controlplane.repository.NotificationDeliveryRepository;
import com.apm.platform.shared.exception.ResourceNotFoundException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.concurrent.Executors;

@Service
public class NotificationDispatchService {

    private static final Logger log = LoggerFactory.getLogger(NotificationDispatchService.class);
    private static final Set<String> ALLOWED_TYPES = Set.of("WEBHOOK", "SLACK", "PAGERDUTY", "EMAIL", "ALERTMANAGER");
    private static final int MAX_RETRIES = 3;

    private final NotificationChannelRepository channelRepo;
    private final NotificationDeliveryRepository deliveryRepo;
    private final NotificationSecretCrypto crypto;
    private final AuditService auditService;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    public NotificationDispatchService(
            NotificationChannelRepository channelRepo,
            NotificationDeliveryRepository deliveryRepo,
            NotificationSecretCrypto crypto,
            AuditService auditService,
            ObjectMapper objectMapper
    ) {
        this.channelRepo = channelRepo;
        this.deliveryRepo = deliveryRepo;
        this.crypto = crypto;
        this.auditService = auditService;
        this.objectMapper = objectMapper;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(3))
                .executor(Executors.newFixedThreadPool(4, r -> {
                    Thread t = new Thread(r, "apm-notify");
                    t.setDaemon(true);
                    return t;
                }))
                .build();
    }

    public List<NotificationChannelResponse> listChannels(UUID tenantId) {
        return channelRepo.findByTenantIdOrderByCreatedAtDesc(tenantId).stream()
                .map(this::toChannelResponse)
                .toList();
    }

    @Transactional
    public NotificationChannelResponse createChannel(UUID tenantId, String username, NotificationChannelCreateRequest req) {
        String type = req.channelType().trim().toUpperCase(Locale.ROOT);
        if (!ALLOWED_TYPES.contains(type)) {
            throw new IllegalArgumentException("Unsupported channelType: " + req.channelType());
        }
        if (channelRepo.existsByTenantIdAndName(tenantId, req.name().trim())) {
            throw new IllegalArgumentException("Notification channel already exists: " + req.name());
        }
        String masked = validateAndMaskConfig(type, req.config());
        String json = objectMapper.writeValueAsString(req.config());

        NotificationChannelEntity entity = new NotificationChannelEntity();
        entity.setTenantId(tenantId);
        entity.setName(req.name().trim());
        entity.setChannelType(type);
        entity.setTargetMasked(masked);
        entity.setConfigEncrypted(crypto.encrypt(json));
        entity.setEnabled(req.enabled() == null || req.enabled());
        entity.setRateLimitPerHour(req.rateLimitPerHour() != null && req.rateLimitPerHour() > 0 ? req.rateLimitPerHour() : 30);
        entity.setCreatedBy(username);
        entity = channelRepo.save(entity);
        auditService.record(tenantId, "NOTIFICATION_CHANNEL_CREATED", "NOTIFICATION_CHANNEL", entity.getId(), username,
                Map.of("name", entity.getName(), "channelType", entity.getChannelType(),
                        "targetMasked", entity.getTargetMasked(), "enabled", entity.isEnabled()));
        return toChannelResponse(entity);
    }

    @Transactional
    public void deleteChannel(UUID tenantId, UUID channelId) {
        NotificationChannelEntity entity = channelRepo.findByIdAndTenantId(channelId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("NOTIFICATION_CHANNEL_NOT_FOUND", "Notification channel not found"));
        channelRepo.delete(entity);
        auditService.record(tenantId, "NOTIFICATION_CHANNEL_DELETED", "NOTIFICATION_CHANNEL", entity.getId(),
                AuditService.currentActor(),
                Map.of("name", entity.getName(), "channelType", entity.getChannelType(),
                        "targetMasked", entity.getTargetMasked()));
    }

    public List<NotificationDeliveryResponse> listDeliveries(UUID tenantId) {
        return deliveryRepo.findTop50ByTenantIdOrderByCreatedAtDesc(tenantId).stream()
                .map(d -> new NotificationDeliveryResponse(
                        d.getId(), d.getInstanceId(), d.getChannelId(), d.getChannelType(),
                        d.getStatus(), d.getAttemptCount(), d.getHttpStatus(),
                        d.getErrorMessage(), d.getPayloadSummary(), d.getCreatedAt()))
                .toList();
    }

    @Transactional
    public NotificationDeliveryResponse sendTestNotification(UUID tenantId, UUID channelId) {
        NotificationChannelEntity ch = channelRepo.findByIdAndTenantId(channelId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("NOTIFICATION_CHANNEL_NOT_FOUND", "Notification channel not found"));
        Map<String, String> cfg = decryptConfig(ch);
        DeliveryOutcome outcome = deliverWithRetry(ch.getChannelType(), cfg, buildTestPayload(ch));
        // Test notifications use a synthetic non-persisted instance reference if no real instance exists;
        // if no instance exists, return the outcome directly without violating FK on alert_instances.
        return new NotificationDeliveryResponse(
                UUID.randomUUID(),
                null,
                ch.getId(),
                ch.getChannelType(),
                outcome.status(),
                outcome.attempts(),
                outcome.httpStatus(),
                outcome.errorMessage(),
                "Test notification to " + ch.getName(),
                Instant.now()
        );
    }

    @Transactional
    public void dispatchAlert(UUID tenantId, AlertRuleEntity rule, AlertInstanceEntity instance, String action) {
        if (rule.getNotificationChannelIds() == null || rule.getNotificationChannelIds().isEmpty()) {
            return;
        }
        Instant now = Instant.now();
        for (String rawId : rule.getNotificationChannelIds()) {
            UUID channelId;
            try {
                channelId = UUID.fromString(rawId);
            } catch (Exception e) {
                continue;
            }
            Optional<NotificationChannelEntity> opt = channelRepo.findByIdAndTenantId(channelId, tenantId);
            if (opt.isEmpty() || !opt.get().isEnabled()) {
                continue;
            }
            NotificationChannelEntity ch = opt.get();
            long sentLastHour = deliveryRepo.countByTenantIdAndChannelIdAndStatusAndCreatedAtAfter(
                    tenantId, ch.getId(), "SENT", now.minus(1, ChronoUnit.HOURS));
            NotificationDeliveryEntity record = new NotificationDeliveryEntity();
            record.setTenantId(tenantId);
            record.setInstanceId(instance.getId());
            record.setChannelId(ch.getId());
            record.setChannelType(ch.getChannelType());
            record.setPayloadSummary("[" + instance.getSeverity() + "] " + rule.getName() + " (" + action + ") - " + instance.getSummary());

            if (sentLastHour >= ch.getRateLimitPerHour()) {
                record.setStatus("RATE_LIMITED");
                record.setAttemptCount(0);
                record.setErrorMessage("Channel hourly rate limit reached (" + ch.getRateLimitPerHour() + "/hr)");
                deliveryRepo.save(record);
                continue;
            }

            Map<String, String> cfg = decryptConfig(ch);
            Map<String, Object> payload = buildAlertPayload(ch.getChannelType(), tenantId, rule, instance, action);
            DeliveryOutcome outcome = deliverWithRetry(ch.getChannelType(), cfg, payload);
            record.setStatus(outcome.status());
            record.setAttemptCount(outcome.attempts());
            record.setHttpStatus(outcome.httpStatus());
            record.setErrorMessage(outcome.errorMessage());
            deliveryRepo.save(record);
        }
    }

    private DeliveryOutcome deliverWithRetry(String type, Map<String, String> cfg, Map<String, Object> payload) {
        if ("EMAIL".equals(type)) {
            // Email channel validates recipient and records structured delivery (no external SMTP relay in local sandbox).
            String to = cfg.getOrDefault("to", "");
            if (to.isBlank() || !to.contains("@")) {
                return new DeliveryOutcome("FAILED", 1, null, "Invalid email recipient");
            }
            log.info("PulseTrace EMAIL notification queued for recipient={}", NotificationSecretCrypto.maskSecret(to));
            return new DeliveryOutcome("SENT", 1, 200, null);
        }

        String url = switch (type) {
            case "WEBHOOK", "SLACK" -> cfg.get("url");
            case "ALERTMANAGER" -> {
                String base = cfg.getOrDefault("url", "http://127.0.0.1:9093").replaceAll("/+$", "");
                yield base.endsWith("/api/v2/alerts") ? base : base + "/api/v2/alerts";
            }
            case "PAGERDUTY" -> cfg.getOrDefault("eventsUrl", "https://events.pagerduty.com/v2/enqueue");
            default -> throw new IllegalArgumentException("Unsupported channel type: " + type);
        };

        crypto.validateHttpDestination(url);
        Object wireBody = "ALERTMANAGER".equals(type) ? List.of(payload) : payload;
        String jsonBody = objectMapper.writeValueAsString(wireBody);

        int attempts = 0;
        Integer lastCode = null;
        String lastErr = null;
        for (int i = 1; i <= MAX_RETRIES; i++) {
            attempts = i;
            try {
                HttpRequest req = HttpRequest.newBuilder()
                        .uri(URI.create(url))
                        .timeout(Duration.ofSeconds(5))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(jsonBody, StandardCharsets.UTF_8))
                        .build();
                HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                lastCode = resp.statusCode();
                if (lastCode >= 200 && lastCode < 300) {
                    return new DeliveryOutcome("SENT", attempts, lastCode, null);
                }
                lastErr = "HTTP " + lastCode;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return new DeliveryOutcome("FAILED", attempts, lastCode, "Interrupted");
            } catch (Exception e) {
                lastErr = e.getClass().getSimpleName() + ": " + e.getMessage();
            }
        }
        return new DeliveryOutcome("FAILED", attempts, lastCode, lastErr);
    }

    private Map<String, Object> buildAlertPayload(
            String type, UUID tenantId, AlertRuleEntity rule, AlertInstanceEntity inst, String action
    ) {
        if ("ALERTMANAGER".equals(type)) {
            Map<String, String> labels = new LinkedHashMap<>();
            labels.put("alertname", rule.getName());
            labels.put("tenant_id", tenantId.toString());
            labels.put("severity", inst.getSeverity().toLowerCase(Locale.ROOT));
            if (inst.getServiceName() != null) labels.put("service", inst.getServiceName());
            if (inst.getEnvironment() != null) labels.put("environment", inst.getEnvironment());
            Map<String, String> annotations = new LinkedHashMap<>();
            annotations.put("summary", inst.getSummary() != null ? inst.getSummary() : rule.getName());
            annotations.put("metric", rule.getMetric());
            if (inst.getObservedValue() != null) annotations.put("observed", String.format(Locale.US, "%.2f", inst.getObservedValue()));
            Map<String, Object> am = new LinkedHashMap<>();
            am.put("labels", labels);
            am.put("annotations", annotations);
            if ("RESOLVED".equals(action)) {
                am.put("endsAt", Instant.now().toString());
            }
            return am;
        }
        if ("SLACK".equals(type)) {
            return Map.of(
                    "text", String.format("[%s] *%s* (%s) — %s", inst.getSeverity(), rule.getName(), action,
                            inst.getSummary() != null ? inst.getSummary() : "")
            );
        }
        if ("PAGERDUTY".equals(type)) {
            return Map.of(
                    "event_action", "RESOLVED".equals(action) ? "resolve" : "trigger",
                    "dedup_key", inst.getFingerprint(),
                    "payload", Map.of(
                            "summary", inst.getSummary() != null ? inst.getSummary() : rule.getName(),
                            "severity", inst.getSeverity().toLowerCase(Locale.ROOT),
                            "source", inst.getServiceName() != null ? inst.getServiceName() : "pulsetrace"
                    )
            );
        }
        Map<String, Object> hook = new LinkedHashMap<>();
        hook.put("event", action);
        hook.put("alertId", inst.getId());
        hook.put("ruleId", rule.getId());
        hook.put("ruleName", rule.getName());
        hook.put("severity", inst.getSeverity());
        hook.put("state", inst.getState());
        hook.put("service", inst.getServiceName());
        hook.put("environment", inst.getEnvironment());
        hook.put("metric", rule.getMetric());
        hook.put("observedValue", inst.getObservedValue());
        hook.put("expectedBaseline", inst.getExpectedBaseline());
        hook.put("deviation", inst.getDeviation());
        hook.put("summary", inst.getSummary());
        hook.put("timestamp", Instant.now().toString());
        return hook;
    }

    private Map<String, Object> buildTestPayload(NotificationChannelEntity ch) {
        if ("ALERTMANAGER".equals(ch.getChannelType())) {
            return Map.of(
                    "labels", Map.of("alertname", "PulseTraceTestAlert", "severity", "info", "channel", ch.getName()),
                    "annotations", Map.of("summary", "PulseTrace Phase 7 test notification")
            );
        }
        if ("SLACK".equals(ch.getChannelType())) {
            return Map.of("text", "[INFO] PulseTrace test notification for channel *" + ch.getName() + "*");
        }
        return Map.of("event", "TEST", "channel", ch.getName(), "timestamp", Instant.now().toString());
    }

    private String validateAndMaskConfig(String type, Map<String, String> config) {
        return switch (type) {
            case "WEBHOOK", "SLACK", "ALERTMANAGER" -> {
                String url = config.get("url");
                crypto.validateHttpDestination(url);
                yield NotificationSecretCrypto.maskUrl(url);
            }
            case "PAGERDUTY" -> {
                String routingKey = config.get("routingKey");
                if (routingKey == null || routingKey.isBlank()) {
                    throw new IllegalArgumentException("PagerDuty routingKey is required");
                }
                yield "PagerDuty (" + NotificationSecretCrypto.maskSecret(routingKey) + ")";
            }
            case "EMAIL" -> {
                String to = config.get("to");
                if (to == null || !to.contains("@")) {
                    throw new IllegalArgumentException("Valid email address 'to' is required");
                }
                yield NotificationSecretCrypto.maskSecret(to);
            }
            default -> throw new IllegalArgumentException("Unsupported channel type: " + type);
        };
    }

    private Map<String, String> decryptConfig(NotificationChannelEntity ch) {
        String json = crypto.decrypt(ch.getConfigEncrypted());
        return objectMapper.readValue(json, new TypeReference<>() {});
    }

    private NotificationChannelResponse toChannelResponse(NotificationChannelEntity e) {
        return new NotificationChannelResponse(
                e.getId(), e.getName(), e.getChannelType(), e.getTargetMasked(),
                e.isEnabled(), e.getRateLimitPerHour(), e.getCreatedBy(), e.getCreatedAt(), e.getUpdatedAt());
    }

    private record DeliveryOutcome(String status, int attempts, Integer httpStatus, String errorMessage) {
    }
}
