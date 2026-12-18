package com.apm.platform.controlplane.service;

import com.apm.platform.controlplane.api.dto.SyntheticControlDtos.*;
import com.apm.platform.controlplane.domain.SyntheticMonitorEntity;
import com.apm.platform.controlplane.repository.SyntheticMonitorRepository;
import com.apm.platform.shared.exception.ConflictException;
import com.apm.platform.shared.exception.ResourceNotFoundException;
import com.apm.platform.storage.clickhouse.ClickHouseSyntheticService;
import com.apm.platform.storage.clickhouse.SyntheticDtos.SyntheticRunRecord;
import jakarta.annotation.PreDestroy;
import com.apm.platform.controlplane.security.TenantContext;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;

@Service
public class SyntheticMonitorService {

    private static final Logger log = LoggerFactory.getLogger(SyntheticMonitorService.class);
    private static final long STALE_LOCK_SECONDS = 120L;

    private final SyntheticMonitorRepository repo;
    private final SyntheticUrlValidator urlValidator;
    private final NotificationSecretCrypto crypto;
    private final ClickHouseSyntheticService clickHouseSynthetic;
    private final AuditService auditService;
    private final ObjectMapper objectMapper;
    private final String runnerUrl;
    private final String runnerToken;
    private final HttpClient httpClient;
    private final ExecutorService executor = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "apm-synth-dispatch");
        t.setDaemon(true);
        return t;
    });

    public SyntheticMonitorService(
            SyntheticMonitorRepository repo,
            SyntheticUrlValidator urlValidator,
            NotificationSecretCrypto crypto,
            ClickHouseSyntheticService clickHouseSynthetic,
            AuditService auditService,
            ObjectMapper objectMapper,
            @Value("${apm.synthetics.runner-url:http://localhost:8090}") String runnerUrl,
            @Value("${apm.synthetics.runner-token:pulsetrace-dev-runner-token}") String runnerToken) {
        this.repo = repo;
        this.urlValidator = urlValidator;
        this.crypto = crypto;
        this.clickHouseSynthetic = clickHouseSynthetic;
        this.auditService = auditService;
        this.objectMapper = objectMapper;
        this.runnerUrl = runnerUrl.replaceAll("/+$", "");
        this.runnerToken = runnerToken;
        this.httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    }

    @PreDestroy
    public void shutdown() {
        executor.shutdownNow();
    }

    public List<SyntheticMonitorResponse> list(UUID tenantId) {
        return repo.findAllByTenantIdOrderByCreatedAtDesc(tenantId).stream()
                .map(this::toResponse)
                .toList();
    }

    @Transactional
    public SyntheticMonitorResponse create(UUID tenantId, CreateSyntheticMonitorRequest req) {
        String name = req.name().trim();
        if (repo.existsByTenantIdAndName(tenantId, name)) {
            throw new ConflictException("MONITOR_EXISTS", "Synthetic monitor already exists: " + name);
        }
        urlValidator.validate(req.targetUrl());

        SyntheticMonitorEntity e = new SyntheticMonitorEntity();
        e.setTenantId(tenantId);
        e.setName(name);
        e.setMonitorType(req.monitorType().trim().toUpperCase(Locale.ROOT));
        e.setTargetUrl(req.targetUrl().trim());
        e.setHttpMethod(req.httpMethod() != null ? req.httpMethod().trim().toUpperCase(Locale.ROOT) : "GET");
        e.setHeadersEncrypted(encryptHeaders(req.headers()));
        e.setRequestBody(req.requestBody());
        e.setScheduleIntervalSec(req.scheduleIntervalSec() != null ? req.scheduleIntervalSec() : 60);
        e.setTimeoutMs(req.timeoutMs() != null ? req.timeoutMs() : 10000);
        e.setAssertionsJson(serializeAssertions(req.assertions()));
        e.setEnabled(req.enabled() == null || req.enabled());
        e.setNextRunAt(Instant.now());
        e.setLastStatus("PENDING");
        SyntheticMonitorEntity saved = repo.save(e);
        auditService.record(tenantId, "SYNTHETIC_MONITOR_CREATED", "SYNTHETIC_MONITOR", saved.getId(),
                AuditService.currentActor(),
                Map.of("name", saved.getName(), "monitorType", saved.getMonitorType(),
                        "targetUrl", saved.getTargetUrl(), "enabled", saved.isEnabled()));
        return toResponse(saved);
    }

    @Transactional
    public SyntheticMonitorResponse update(UUID tenantId, UUID id, UpdateSyntheticMonitorRequest req) {
        SyntheticMonitorEntity e = repo.findByIdAndTenantId(id, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("MONITOR_NOT_FOUND", "Synthetic monitor not found"));
        boolean wasEnabled = e.isEnabled();
        boolean headersUpdated = req.headers() != null;
        if (req.name() != null && !req.name().isBlank()) e.setName(req.name().trim());
        if (req.targetUrl() != null && !req.targetUrl().isBlank()) {
            urlValidator.validate(req.targetUrl());
            e.setTargetUrl(req.targetUrl().trim());
        }
        if (req.httpMethod() != null) e.setHttpMethod(req.httpMethod().trim().toUpperCase(Locale.ROOT));
        if (headersUpdated) e.setHeadersEncrypted(encryptHeaders(req.headers()));
        if (req.requestBody() != null) e.setRequestBody(req.requestBody());
        if (req.scheduleIntervalSec() != null) e.setScheduleIntervalSec(req.scheduleIntervalSec());
        if (req.timeoutMs() != null) e.setTimeoutMs(req.timeoutMs());
        if (req.assertions() != null) e.setAssertionsJson(serializeAssertions(req.assertions()));
        if (req.enabled() != null) e.setEnabled(req.enabled());
        e.setUpdatedAt(Instant.now());
        SyntheticMonitorEntity saved = repo.save(e);
        auditService.record(tenantId, "SYNTHETIC_MONITOR_UPDATED", "SYNTHETIC_MONITOR", saved.getId(),
                AuditService.currentActor(),
                Map.of("name", saved.getName(), "monitorType", saved.getMonitorType(),
                        "targetUrl", saved.getTargetUrl(), "enabled", saved.isEnabled(),
                        "headersUpdated", headersUpdated));
        if (req.enabled() != null && wasEnabled != saved.isEnabled()) {
            auditService.record(tenantId, saved.isEnabled() ? "SYNTHETIC_MONITOR_ENABLED" : "SYNTHETIC_MONITOR_DISABLED",
                    "SYNTHETIC_MONITOR", saved.getId(), AuditService.currentActor(),
                    Map.of("name", saved.getName(), "enabled", saved.isEnabled()));
        }
        return toResponse(saved);
    }

    @Transactional
    public void delete(UUID tenantId, UUID id) {
        SyntheticMonitorEntity e = repo.findByIdAndTenantId(id, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("MONITOR_NOT_FOUND", "Synthetic monitor not found"));
        repo.delete(e);
        auditService.record(tenantId, "SYNTHETIC_MONITOR_DELETED", "SYNTHETIC_MONITOR", e.getId(),
                AuditService.currentActor(),
                Map.of("name", e.getName(), "monitorType", e.getMonitorType(), "targetUrl", e.getTargetUrl()));
    }

    public SyntheticMonitorResponse runNow(UUID tenantId, UUID id) {
        SyntheticMonitorEntity e = repo.findByIdAndTenantId(id, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("MONITOR_NOT_FOUND", "Synthetic monitor not found"));
        executeMonitor(e);
        return toResponse(repo.findByIdAndTenantId(id, tenantId).orElse(e));
    }

    @Scheduled(fixedDelay = 15000, initialDelay = 15000)
    @SchedulerLock(name = "synthetic_scheduled_run_due", lockAtMostFor = "PT45S", lockAtLeastFor = "PT5S")
    public void scheduledRunDueMonitors() {
        Instant now = Instant.now();
        List<SyntheticMonitorEntity> enabled = repo.findAllByEnabledTrue();
        List<CompletableFuture<Void>> futures = new ArrayList<>();
        for (SyntheticMonitorEntity m : enabled) {
            boolean due = m.getNextRunAt() == null || !m.getNextRunAt().isAfter(now);
            boolean locked = m.getRunningSince() != null
                    && now.getEpochSecond() - m.getRunningSince().getEpochSecond() < STALE_LOCK_SECONDS;
            if (!due || locked) continue;

            futures.add(CompletableFuture.runAsync(
                    () -> TenantContext.runWithTenant(m.getTenantId(), () -> executeMonitor(m)),
                    executor)
                    .orTimeout(35, TimeUnit.SECONDS)
                    .exceptionally(ex -> {
                        log.debug("Synthetic dispatch error for {}: {}", m.getName(), ex.getMessage());
                        return null;
                    }));
        }
        if (!futures.isEmpty()) {
            CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new)).join();
        }
    }

    public void executeMonitor(SyntheticMonitorEntity m) {
        Instant now = Instant.now();
        m.setRunningSince(now);
        repo.save(m);

        String runId = UUID.randomUUID().toString();
        try {
            urlValidator.validate(m.getTargetUrl());

            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("monitorType", m.getMonitorType());
            payload.put("targetUrl", m.getTargetUrl());
            payload.put("httpMethod", m.getHttpMethod());
            payload.put("headers", decryptHeaders(m.getHeadersEncrypted()));
            payload.put("requestBody", m.getRequestBody());
            payload.put("timeoutMs", m.getTimeoutMs());
            payload.put("assertions", parseAssertions(m.getAssertionsJson()));

            JsonNode result = callRunnerWithRetry(objectMapper.writeValueAsString(payload), m.getTimeoutMs());
            String status = result.path("status").asText("FAIL");
            String failureCategory = result.path("failureCategory").asText("NONE");
            double latencyMs = result.path("latencyMs").asDouble(0.0);
            int httpStatus = result.path("httpStatus").asInt(0);
            String diagnostics = objectMapper.writeValueAsString(result.path("diagnostics"));
            String consoleErrors = objectMapper.writeValueAsString(result.path("consoleErrors"));
            String traceId = result.path("traceId").asText("");

            clickHouseSynthetic.recordRun(new SyntheticRunRecord(
                    m.getTenantId().toString(),
                    m.getId().toString(),
                    m.getName(),
                    m.getMonitorType(),
                    m.getTargetUrl(),
                    runId,
                    status,
                    failureCategory,
                    latencyMs,
                    httpStatus,
                    diagnostics,
                    consoleErrors,
                    traceId,
                    now
            ));

            m.setLastRunAt(now);
            m.setLastStatus(status);
            m.setLastLatencyMs(latencyMs);
            m.setLastError("PASS".equals(status) ? null : failureCategory);
        } catch (Exception ex) {
            String safeMsg = ex.getMessage() != null ? ex.getMessage() : "Execution failed";
            if (safeMsg.length() > 480) safeMsg = safeMsg.substring(0, 480);
            m.setLastRunAt(now);
            m.setLastStatus("FAIL");
            m.setLastError(safeMsg);
            try {
                clickHouseSynthetic.recordRun(new SyntheticRunRecord(
                        m.getTenantId().toString(),
                        m.getId().toString(),
                        m.getName(),
                        m.getMonitorType(),
                        m.getTargetUrl(),
                        runId,
                        "FAIL",
                        "RUNNER_OR_VALIDATION_ERROR",
                        0.0,
                        0,
                        "[{\"step\":\"dispatch\",\"passed\":false,\"message\":" + objectMapper.writeValueAsString(safeMsg) + "}]",
                        "[]",
                        "",
                        now
                ));
            } catch (Exception ignored) {
            }
        } finally {
            Instant finish = Instant.now();
            m.setRunningSince(null);
            m.setNextRunAt(finish.plusSeconds(m.getScheduleIntervalSec()));
            m.setUpdatedAt(finish);
            repo.save(m);
        }
    }

    private JsonNode callRunnerWithRetry(String bodyJson, int timeoutMs) throws Exception {
        Exception lastEx = null;
        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                HttpRequest req = HttpRequest.newBuilder()
                        .uri(URI.create(runnerUrl + "/execute"))
                        .timeout(Duration.ofMillis(Math.min(35000, timeoutMs + 5000L)))
                        .header("Content-Type", "application/json")
                        .header("X-PulseTrace-Runner-Token", runnerToken)
                        .POST(HttpRequest.BodyPublishers.ofString(bodyJson, StandardCharsets.UTF_8))
                        .build();
                HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                if (resp.statusCode() >= 500 || resp.statusCode() == 429) {
                    throw new IllegalStateException("Synthetic runner returned HTTP " + resp.statusCode());
                }
                if (resp.statusCode() >= 400) {
                    throw new IllegalArgumentException("Synthetic runner rejected request: HTTP " + resp.statusCode());
                }
                return objectMapper.readTree(resp.body());
            } catch (IllegalArgumentException ex) {
                throw ex;
            } catch (Exception ex) {
                lastEx = ex;
            }
        }
        throw lastEx != null ? lastEx : new IllegalStateException("Synthetic runner unreachable");
    }

    private String encryptHeaders(Map<String, String> headers) {
        if (headers == null || headers.isEmpty()) return "";
        try {
            return crypto.encrypt(objectMapper.writeValueAsString(headers));
        } catch (Exception e) {
            throw new IllegalStateException("Failed to encrypt monitor headers", e);
        }
    }

    private Map<String, String> decryptHeaders(String encrypted) {
        if (encrypted == null || encrypted.isBlank()) return Map.of();
        try {
            return objectMapper.readValue(crypto.decrypt(encrypted), new TypeReference<>() {});
        } catch (Exception e) {
            return Map.of();
        }
    }

    private String serializeAssertions(Map<String, Object> assertions) {
        if (assertions == null || assertions.isEmpty()) return "{}";
        try {
            return objectMapper.writeValueAsString(assertions);
        } catch (Exception e) {
            return "{}";
        }
    }

    private Map<String, Object> parseAssertions(String json) {
        if (json == null || json.isBlank()) return Map.of();
        try {
            return objectMapper.readValue(json, new TypeReference<>() {});
        } catch (Exception e) {
            return Map.of();
        }
    }

    private SyntheticMonitorResponse toResponse(SyntheticMonitorEntity e) {
        return new SyntheticMonitorResponse(
                e.getId(),
                e.getName(),
                e.getMonitorType(),
                e.getTargetUrl(),
                e.getHttpMethod(),
                e.getHeadersEncrypted() != null && !e.getHeadersEncrypted().isBlank(),
                e.getScheduleIntervalSec(),
                e.getTimeoutMs(),
                parseAssertions(e.getAssertionsJson()),
                e.isEnabled(),
                e.getLastRunAt(),
                e.getLastStatus(),
                e.getLastLatencyMs(),
                e.getLastError(),
                e.getCreatedAt(),
                e.getUpdatedAt()
        );
    }
}
