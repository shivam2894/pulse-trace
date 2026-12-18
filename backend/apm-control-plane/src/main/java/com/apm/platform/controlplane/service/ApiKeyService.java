package com.apm.platform.controlplane.service;

import com.apm.platform.controlplane.api.dto.ApiKeyDtos.*;
import com.apm.platform.controlplane.domain.*;
import com.apm.platform.controlplane.repository.ApiKeyRepository;
import com.apm.platform.controlplane.repository.EnvironmentRepository;
import com.apm.platform.controlplane.security.ApiKeyPrincipal;
import com.apm.platform.shared.exception.ResourceNotFoundException;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class ApiKeyService {

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();
    private static final Duration LAST_USED_DEBOUNCE = Duration.ofSeconds(60);

    private final ApiKeyRepository apiKeyRepository;
    private final ApplicationService applicationService;
    private final EnvironmentService environmentService;
    private final EnvironmentRepository environmentRepository;
    private final AuditService auditService;
    private final ConcurrentHashMap<UUID, Instant> lastUsedDebounceCache = new ConcurrentHashMap<>();
    private final Cache<String, Optional<ApiKeyPrincipal>> otlpAuthCache = Caffeine.newBuilder()
            .maximumSize(10_000)
            .expireAfterWrite(Duration.ofSeconds(30))
            .build();

    public ApiKeyService(
            ApiKeyRepository apiKeyRepository,
            ApplicationService applicationService,
            EnvironmentService environmentService,
            EnvironmentRepository environmentRepository,
            AuditService auditService) {
        this.apiKeyRepository = apiKeyRepository;
        this.applicationService = applicationService;
        this.environmentService = environmentService;
        this.environmentRepository = environmentRepository;
        this.auditService = auditService;
    }

    @Transactional
    public CreateApiKeyResponse create(UUID tenantId, UUID appId, CreateApiKeyRequest req, String actor) {
        ApplicationEntity app = applicationService.requireApp(tenantId, appId);
        UUID envId = null;
        String envName = null;
        if (req.environmentName() != null && !req.environmentName().isBlank()) {
            EnvironmentEntity env = environmentService.requireByName(tenantId, req.environmentName());
            envId = env.getId();
            envName = env.getName();
        }

        byte[] tokenBytes = new byte[32]; // 256-bit entropy
        SECURE_RANDOM.nextBytes(tokenBytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(tokenBytes);

        byte[] prefixBytes = new byte[4];
        SECURE_RANDOM.nextBytes(prefixBytes);
        String keyPrefix = "pt_" + HexFormat.of().formatHex(prefixBytes);
        String rawKey = keyPrefix + "_" + token;
        String keyHash = sha256Hex(rawKey);

        ApiKeyEntity entity = new ApiKeyEntity();
        entity.setTenantId(tenantId);
        entity.setApplicationId(app.getId());
        entity.setEnvironmentId(envId);
        entity.setLabel(req.label());
        entity.setKeyPrefix(keyPrefix);
        entity.setKeyHash(keyHash);
        entity.setStatus(ApiKeyStatus.ACTIVE);
        entity.setExpiresAt(req.expiresAt());

        ApiKeyEntity saved = apiKeyRepository.save(entity);
        auditService.record(tenantId, "API_KEY_CREATED", "API_KEY", saved.getId(), actor,
                Map.of("applicationId", app.getId().toString(), "keyPrefix", keyPrefix,
                        "environment", envName != null ? envName : "ALL"));

        return new CreateApiKeyResponse(
                saved.getId(),
                saved.getKeyPrefix(),
                rawKey,
                envName,
                saved.getStatus().name(),
                saved.getExpiresAt(),
                saved.getCreatedAt()
        );
    }

    public List<ApiKeySummaryResponse> list(UUID tenantId, UUID appId) {
        applicationService.requireApp(tenantId, appId);
        Map<UUID, String> envNames = new HashMap<>();
        environmentRepository.findAllByTenantIdOrderByNameAsc(tenantId)
                .forEach(e -> envNames.put(e.getId(), e.getName()));

        return apiKeyRepository.findAllByApplicationIdOrderByCreatedAtDesc(appId).stream()
                .map(k -> new ApiKeySummaryResponse(
                        k.getId(),
                        k.getLabel(),
                        k.getKeyPrefix(),
                        k.getEnvironmentId() != null ? envNames.get(k.getEnvironmentId()) : null,
                        k.getStatus().name(),
                        k.getCreatedAt(),
                        k.getLastUsedAt(),
                        k.getRevokedAt(),
                        k.getExpiresAt()
                ))
                .toList();
    }

    @Transactional
    public void revoke(UUID tenantId, UUID keyId, String actor) {
        ApiKeyEntity key = apiKeyRepository.findByIdAndTenantId(keyId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("API_KEY_NOT_FOUND", "API key not found: " + keyId));
        if (key.getStatus() != ApiKeyStatus.REVOKED) {
            key.setStatus(ApiKeyStatus.REVOKED);
            key.setRevokedAt(Instant.now());
            apiKeyRepository.save(key);
            otlpAuthCache.invalidate(key.getKeyHash());
            auditService.record(tenantId, "API_KEY_REVOKED", "API_KEY", key.getId(), actor,
                    Map.of("keyPrefix", key.getKeyPrefix()));
        }
    }

    @Transactional
    public Optional<ApiKeyPrincipal> authenticateCachedForOtlp(String rawKey) {
        if (rawKey == null || rawKey.isBlank() || !rawKey.startsWith("pt_")) {
            return Optional.empty();
        }
        String hash = sha256Hex(rawKey);
        return otlpAuthCache.get(hash, k -> authenticateByHash(hash));
    }

    @Transactional
    public Optional<ApiKeyPrincipal> authenticate(String rawKey) {
        if (rawKey == null || rawKey.isBlank() || !rawKey.startsWith("pt_")) {
            return Optional.empty();
        }
        return authenticateByHash(sha256Hex(rawKey));
    }

    private Optional<ApiKeyPrincipal> authenticateByHash(String hash) {
        Optional<ApiKeyEntity> opt = apiKeyRepository.findByKeyHash(hash);
        if (opt.isEmpty()) {
            return Optional.empty();
        }
        ApiKeyEntity k = opt.get();
        Instant now = Instant.now();
        if (k.getStatus() != ApiKeyStatus.ACTIVE || k.getRevokedAt() != null) {
            return Optional.empty();
        }
        if (k.getExpiresAt() != null && !k.getExpiresAt().isAfter(now)) {
            return Optional.empty();
        }

        // Debounce last_used_at writes (inspired by SigNoz apikeyidentn)
        Instant prev = lastUsedDebounceCache.get(k.getId());
        if (prev == null || Duration.between(prev, now).compareTo(LAST_USED_DEBOUNCE) >= 0) {
            lastUsedDebounceCache.put(k.getId(), now);
            apiKeyRepository.updateLastUsedAt(k.getId(), now);
        }

        return Optional.of(new ApiKeyPrincipal(
                k.getId(),
                k.getTenantId(),
                k.getApplicationId(),
                k.getEnvironmentId(),
                k.getKeyPrefix()
        ));
    }

    public static String sha256Hex(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(input.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }
}
