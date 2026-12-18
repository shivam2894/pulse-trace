package com.apm.platform.controlplane.api;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * Authenticated inbound webhook receiver for Prometheus Alertmanager callbacks.
 * Enforces payload bounds, schema validation, and idempotent duplicate callback handling.
 */
@RestController
@RequestMapping("/api/v1/alerts/internal")
public class AlertmanagerSinkController {

    private static final Logger log = LoggerFactory.getLogger(AlertmanagerSinkController.class);
    private static final long MAX_CONTENT_LENGTH_BYTES = 262_144L; // 256 KiB

    private final Cache<String, Boolean> recentCallbacks = Caffeine.newBuilder()
            .maximumSize(10_000)
            .expireAfterWrite(Duration.ofMinutes(15))
            .build();

    @PostMapping("/alertmanager-sink")
    public ResponseEntity<AlertmanagerSinkResponse> receiveWebhook(
            HttpServletRequest httpRequest,
            @Valid @RequestBody AlertmanagerWebhookPayload payload
    ) {
        long contentLength = httpRequest.getContentLengthLong();
        if (contentLength > MAX_CONTENT_LENGTH_BYTES) {
            return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE)
                    .body(new AlertmanagerSinkResponse("rejected", 0, 0));
        }

        int accepted = 0;
        int deduplicated = 0;
        for (AlertmanagerAlert alert : payload.alerts()) {
            String fingerprint = alert.fingerprint() != null && !alert.fingerprint().isBlank()
                    ? alert.fingerprint().trim()
                    : String.valueOf(alert.labels().hashCode());
            String dedupKey = fingerprint + "|" + alert.status() + "|" + (alert.startsAt() == null ? "" : alert.startsAt());
            if (recentCallbacks.getIfPresent(dedupKey) != null) {
                deduplicated++;
            } else {
                recentCallbacks.put(dedupKey, Boolean.TRUE);
                accepted++;
            }
        }

        log.info("Processed Alertmanager webhook callback: status={}, accepted={}, deduplicated={}",
                payload.status(), accepted, deduplicated);
        return ResponseEntity.ok(new AlertmanagerSinkResponse("ok", accepted, deduplicated));
    }

    public record AlertmanagerWebhookPayload(
            @NotBlank String status,
            @NotEmpty @Size(max = 100) List<@Valid AlertmanagerAlert> alerts,
            Map<String, String> groupLabels,
            Map<String, String> commonLabels,
            String groupKey
    ) {
    }

    public record AlertmanagerAlert(
            @NotBlank String status,
            @NotEmpty Map<String, String> labels,
            Map<String, String> annotations,
            String startsAt,
            String endsAt,
            String fingerprint
    ) {
    }

    public record AlertmanagerSinkResponse(
            String status,
            int accepted,
            int deduplicated
    ) {
    }
}
