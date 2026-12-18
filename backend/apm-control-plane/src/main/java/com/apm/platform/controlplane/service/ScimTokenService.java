package com.apm.platform.controlplane.service;

import com.apm.platform.controlplane.domain.ScimTokenEntity;
import com.apm.platform.controlplane.repository.ScimTokenRepository;
import com.apm.platform.shared.exception.ConflictException;
import com.apm.platform.shared.exception.ResourceNotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;

@Service
public class ScimTokenService {

    public record CreateScimTokenRequest(String name, Integer expiresInDays) {}

    public record ScimTokenResponse(
            UUID id,
            String name,
            String tokenPrefix,
            String status,
            Instant expiresAt,
            Instant lastUsedAt,
            Instant revokedAt,
            String createdBy,
            Instant createdAt
    ) {}

    public record CreatedScimTokenResponse(
            ScimTokenResponse token,
            String rawToken
    ) {}

    public record AuthenticatedScimToken(
            UUID tokenId,
            UUID tenantId,
            String tokenName
    ) {}

    private static final SecureRandom RNG = new SecureRandom();
    private final ScimTokenRepository tokenRepo;
    private final AuditService auditService;

    public ScimTokenService(ScimTokenRepository tokenRepo, AuditService auditService) {
        this.tokenRepo = tokenRepo;
        this.auditService = auditService;
    }

    public List<ScimTokenResponse> listTokens(UUID tenantId) {
        return tokenRepo.findAllByTenantIdOrderByCreatedAtDesc(tenantId).stream()
                .map(ScimTokenService::toResponse)
                .toList();
    }

    @Transactional
    public CreatedScimTokenResponse createToken(UUID tenantId, String actor, CreateScimTokenRequest req) {
        String name = req.name().trim();
        if (tokenRepo.existsByTenantIdAndName(tenantId, name)) {
            throw new ConflictException("SCIM_TOKEN_EXISTS", "SCIM token already exists: " + name);
        }
        String rawToken = generateRawToken();
        ScimTokenEntity entity = new ScimTokenEntity();
        entity.setTenantId(tenantId);
        entity.setName(name);
        entity.setTokenPrefix(rawToken.substring(0, 14));
        entity.setTokenHash(ApiKeyService.sha256Hex(rawToken));
        entity.setStatus("ACTIVE");
        if (req.expiresInDays() != null && req.expiresInDays() > 0) {
            entity.setExpiresAt(Instant.now().plus(req.expiresInDays(), ChronoUnit.DAYS));
        }
        entity.setCreatedBy(actor);

        ScimTokenEntity saved = tokenRepo.save(entity);
        auditService.record(tenantId, "SCIM_TOKEN_CREATED", "SCIM_TOKEN", saved.getId(), actor,
                Map.of("name", saved.getName(), "tokenPrefix", saved.getTokenPrefix()));
        return new CreatedScimTokenResponse(toResponse(saved), rawToken);
    }

    @Transactional
    public CreatedScimTokenResponse rotateToken(UUID tenantId, UUID tokenId, String actor) {
        ScimTokenEntity entity = tokenRepo.findByIdAndTenantId(tokenId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("SCIM_TOKEN_NOT_FOUND", "SCIM token not found"));
        String rawToken = generateRawToken();
        entity.setTokenPrefix(rawToken.substring(0, 14));
        entity.setTokenHash(ApiKeyService.sha256Hex(rawToken));
        entity.setStatus("ACTIVE");
        entity.setRevokedAt(null);
        ScimTokenEntity saved = tokenRepo.save(entity);
        auditService.record(tenantId, "SCIM_TOKEN_ROTATED", "SCIM_TOKEN", saved.getId(), actor,
                Map.of("name", saved.getName(), "tokenPrefix", saved.getTokenPrefix()));
        return new CreatedScimTokenResponse(toResponse(saved), rawToken);
    }

    @Transactional
    public ScimTokenResponse revokeToken(UUID tenantId, UUID tokenId, String actor) {
        ScimTokenEntity entity = tokenRepo.findByIdAndTenantId(tokenId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("SCIM_TOKEN_NOT_FOUND", "SCIM token not found"));
        entity.setStatus("REVOKED");
        entity.setRevokedAt(Instant.now());
        ScimTokenEntity saved = tokenRepo.save(entity);
        auditService.record(tenantId, "SCIM_TOKEN_REVOKED", "SCIM_TOKEN", saved.getId(), actor,
                Map.of("name", saved.getName(), "tokenPrefix", saved.getTokenPrefix()));
        return toResponse(saved);
    }

    @Transactional
    public Optional<AuthenticatedScimToken> authenticateBearerToken(String rawToken) {
        if (rawToken == null || rawToken.isBlank()) {
            return Optional.empty();
        }
        String hash = ApiKeyService.sha256Hex(rawToken.trim());
        Optional<ScimTokenEntity> opt = tokenRepo.findByTokenHash(hash);
        if (opt.isEmpty()) {
            return Optional.empty();
        }
        ScimTokenEntity e = opt.get();
        if (!"ACTIVE".equalsIgnoreCase(e.getStatus())) {
            return Optional.empty();
        }
        if (e.getExpiresAt() != null && Instant.now().isAfter(e.getExpiresAt())) {
            return Optional.empty();
        }
        e.setLastUsedAt(Instant.now());
        tokenRepo.save(e);
        return Optional.of(new AuthenticatedScimToken(e.getId(), e.getTenantId(), e.getName()));
    }

    private static String generateRawToken() {
        byte[] bytes = new byte[24];
        RNG.nextBytes(bytes);
        return "pt_scim_" + HexFormat.of().formatHex(bytes);
    }

    private static ScimTokenResponse toResponse(ScimTokenEntity e) {
        return new ScimTokenResponse(
                e.getId(),
                e.getName(),
                e.getTokenPrefix(),
                e.getStatus(),
                e.getExpiresAt(),
                e.getLastUsedAt(),
                e.getRevokedAt(),
                e.getCreatedBy(),
                e.getCreatedAt()
        );
    }
}
