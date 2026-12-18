package com.apm.platform.controlplane.service;

import com.apm.platform.controlplane.domain.SamlIdentityProviderEntity;
import com.apm.platform.controlplane.repository.SamlIdentityProviderRepository;
import com.apm.platform.controlplane.security.PulseTraceRelyingPartyRegistrationRepository;
import com.apm.platform.shared.exception.ConflictException;
import com.apm.platform.shared.exception.ResourceNotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.cert.X509Certificate;
import java.time.Instant;
import java.util.*;

@Service
public class SamlAdminService {

    public record SamlIdpRequest(
            String displayName,
            String idpEntityId,
            String idpSsoUrl,
            String idpMetadataUrl,
            String idpSigningCertPem,
            String spEntityId,
            Map<String, String> attributeMappings,
            Map<String, String> roleMappings,
            String defaultRole,
            Boolean jitProvisioning,
            Boolean allowIdpInitiated,
            Boolean enabled
    ) {}

    public record RotateCertRequest(
            String newSigningCertPem,
            Boolean keepPreviousAsSecondary
    ) {}

    public record SamlIdpResponse(
            UUID id,
            String registrationId,
            String displayName,
            String idpEntityId,
            String idpSsoUrl,
            String idpMetadataUrl,
            Instant certNotBefore,
            Instant certNotAfter,
            boolean hasSecondaryCert,
            String spEntityId,
            String spAcsUrl,
            String spMetadataUrl,
            String loginUrl,
            Map<String, String> attributeMappings,
            Map<String, String> roleMappings,
            String defaultRole,
            boolean jitProvisioning,
            boolean allowIdpInitiated,
            boolean enabled,
            String lastAuthError,
            Instant createdAt,
            Instant updatedAt
    ) {}

    private final SamlIdentityProviderRepository idpRepo;
    private final PulseTraceRelyingPartyRegistrationRepository registrationRepo;
    private final AuditService auditService;

    public SamlAdminService(
            SamlIdentityProviderRepository idpRepo,
            PulseTraceRelyingPartyRegistrationRepository registrationRepo,
            AuditService auditService) {
        this.idpRepo = idpRepo;
        this.registrationRepo = registrationRepo;
        this.auditService = auditService;
    }

    public List<SamlIdpResponse> list(UUID tenantId) {
        return idpRepo.findAllByTenantIdOrderByCreatedAtDesc(tenantId).stream()
                .map(SamlAdminService::toResponse)
                .toList();
    }

    @Transactional
    public SamlIdpResponse create(UUID tenantId, String actor, SamlIdpRequest req) {
        String name = req.displayName().trim();
        if (idpRepo.existsByTenantIdAndDisplayName(tenantId, name)) {
            throw new ConflictException("SAML_IDP_EXISTS", "SAML Identity Provider already exists: " + name);
        }
        X509Certificate cert = PulseTraceRelyingPartyRegistrationRepository.parseCertificate(req.idpSigningCertPem());
        String regId = "saml-" + UUID.randomUUID().toString().substring(0, 12);

        SamlIdentityProviderEntity e = new SamlIdentityProviderEntity();
        e.setTenantId(tenantId);
        e.setRegistrationId(regId);
        e.setDisplayName(name);
        e.setIdpEntityId(req.idpEntityId().trim());
        e.setIdpSsoUrl(req.idpSsoUrl().trim());
        e.setIdpMetadataUrl(req.idpMetadataUrl() != null ? req.idpMetadataUrl().trim() : null);
        e.setIdpSigningCertPem(req.idpSigningCertPem().trim());
        e.setIdpCertNotBefore(cert.getNotBefore().toInstant());
        e.setIdpCertNotAfter(cert.getNotAfter().toInstant());
        e.setSpEntityId(req.spEntityId() != null && !req.spEntityId().isBlank() ? req.spEntityId().trim() : null);
        e.setAttributeMappings(req.attributeMappings() != null ? new LinkedHashMap<>(req.attributeMappings()) : Map.of());
        e.setRoleMappings(req.roleMappings() != null ? new LinkedHashMap<>(req.roleMappings()) : Map.of());
        e.setDefaultRole(normalizeDefaultRole(req.defaultRole()));
        e.setJitProvisioning(Boolean.TRUE.equals(req.jitProvisioning()));
        e.setAllowIdpInitiated(Boolean.TRUE.equals(req.allowIdpInitiated()));
        e.setEnabled(req.enabled() == null || req.enabled());

        SamlIdentityProviderEntity saved = idpRepo.save(e);
        registrationRepo.evict(saved.getRegistrationId());
        auditService.record(tenantId, "SAML_IDP_CREATED", "SAML_IDP", saved.getId(), actor,
                Map.of("registrationId", saved.getRegistrationId(), "displayName", saved.getDisplayName(),
                        "idpEntityId", saved.getIdpEntityId(), "jitProvisioning", saved.isJitProvisioning()));
        return toResponse(saved);
    }

    @Transactional
    public SamlIdpResponse update(UUID tenantId, UUID id, String actor, SamlIdpRequest req) {
        SamlIdentityProviderEntity e = idpRepo.findByIdAndTenantId(id, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("SAML_IDP_NOT_FOUND", "SAML Identity Provider not found"));
        boolean wasEnabled = e.isEnabled();
        if (req.displayName() != null && !req.displayName().isBlank()) e.setDisplayName(req.displayName().trim());
        if (req.idpEntityId() != null && !req.idpEntityId().isBlank()) e.setIdpEntityId(req.idpEntityId().trim());
        if (req.idpSsoUrl() != null && !req.idpSsoUrl().isBlank()) e.setIdpSsoUrl(req.idpSsoUrl().trim());
        if (req.idpMetadataUrl() != null) e.setIdpMetadataUrl(req.idpMetadataUrl().trim());
        if (req.idpSigningCertPem() != null && !req.idpSigningCertPem().isBlank()) {
            X509Certificate cert = PulseTraceRelyingPartyRegistrationRepository.parseCertificate(req.idpSigningCertPem());
            e.setIdpSigningCertPem(req.idpSigningCertPem().trim());
            e.setIdpCertNotBefore(cert.getNotBefore().toInstant());
            e.setIdpCertNotAfter(cert.getNotAfter().toInstant());
        }
        if (req.spEntityId() != null) e.setSpEntityId(req.spEntityId().isBlank() ? null : req.spEntityId().trim());
        if (req.attributeMappings() != null) e.setAttributeMappings(new LinkedHashMap<>(req.attributeMappings()));
        if (req.roleMappings() != null) e.setRoleMappings(new LinkedHashMap<>(req.roleMappings()));
        if (req.defaultRole() != null) e.setDefaultRole(normalizeDefaultRole(req.defaultRole()));
        if (req.jitProvisioning() != null) e.setJitProvisioning(req.jitProvisioning());
        if (req.allowIdpInitiated() != null) e.setAllowIdpInitiated(req.allowIdpInitiated());
        if (req.enabled() != null) e.setEnabled(req.enabled());
        e.setUpdatedAt(Instant.now());

        SamlIdentityProviderEntity saved = idpRepo.save(e);
        registrationRepo.evict(saved.getRegistrationId());
        auditService.record(tenantId, "SAML_IDP_UPDATED", "SAML_IDP", saved.getId(), actor,
                Map.of("registrationId", saved.getRegistrationId(), "enabled", saved.isEnabled()));
        if (req.enabled() != null && wasEnabled != saved.isEnabled()) {
            auditService.record(tenantId, saved.isEnabled() ? "SAML_IDP_ENABLED" : "SAML_IDP_DISABLED",
                    "SAML_IDP", saved.getId(), actor, Map.of("registrationId", saved.getRegistrationId()));
        }
        return toResponse(saved);
    }

    @Transactional
    public SamlIdpResponse rotateCertificate(UUID tenantId, UUID id, String actor, RotateCertRequest req) {
        SamlIdentityProviderEntity e = idpRepo.findByIdAndTenantId(id, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("SAML_IDP_NOT_FOUND", "SAML Identity Provider not found"));
        X509Certificate cert = PulseTraceRelyingPartyRegistrationRepository.parseCertificate(req.newSigningCertPem());
        if (Boolean.TRUE.equals(req.keepPreviousAsSecondary())) {
            e.setIdpSecondaryCertPem(e.getIdpSigningCertPem());
        } else {
            e.setIdpSecondaryCertPem(null);
        }
        e.setIdpSigningCertPem(req.newSigningCertPem().trim());
        e.setIdpCertNotBefore(cert.getNotBefore().toInstant());
        e.setIdpCertNotAfter(cert.getNotAfter().toInstant());
        e.setUpdatedAt(Instant.now());
        SamlIdentityProviderEntity saved = idpRepo.save(e);
        registrationRepo.evict(saved.getRegistrationId());
        auditService.record(tenantId, "SAML_CERTIFICATE_ROTATED", "SAML_IDP", saved.getId(), actor,
                Map.of("registrationId", saved.getRegistrationId(),
                        "keptSecondary", Boolean.TRUE.equals(req.keepPreviousAsSecondary())));
        return toResponse(saved);
    }

    @Transactional
    public void delete(UUID tenantId, UUID id, String actor) {
        SamlIdentityProviderEntity e = idpRepo.findByIdAndTenantId(id, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("SAML_IDP_NOT_FOUND", "SAML Identity Provider not found"));
        registrationRepo.evict(e.getRegistrationId());
        idpRepo.delete(e);
        auditService.record(tenantId, "SAML_IDP_DISABLED", "SAML_IDP", e.getId(), actor,
                Map.of("registrationId", e.getRegistrationId(), "deleted", true));
    }

    private static String normalizeDefaultRole(String role) {
        if (role == null || role.isBlank()) return "VIEWER";
        String upper = role.trim().toUpperCase(Locale.ROOT);
        if ("ORG_ADMIN".equals(upper) || "ADMIN".equals(upper)) return "VIEWER";
        return Set.of("OPERATOR", "DEVELOPER", "VIEWER").contains(upper) ? upper : "VIEWER";
    }

    private static SamlIdpResponse toResponse(SamlIdentityProviderEntity e) {
        return new SamlIdpResponse(
                e.getId(),
                e.getRegistrationId(),
                e.getDisplayName(),
                e.getIdpEntityId(),
                e.getIdpSsoUrl(),
                e.getIdpMetadataUrl(),
                e.getIdpCertNotBefore(),
                e.getIdpCertNotAfter(),
                e.getIdpSecondaryCertPem() != null && !e.getIdpSecondaryCertPem().isBlank(),
                e.getSpEntityId(),
                "/login/saml2/sso/" + e.getRegistrationId(),
                "/saml2/service-provider-metadata/" + e.getRegistrationId(),
                "/saml2/authenticate/" + e.getRegistrationId(),
                e.getAttributeMappings(),
                e.getRoleMappings(),
                e.getDefaultRole(),
                e.isJitProvisioning(),
                e.isAllowIdpInitiated(),
                e.isEnabled(),
                e.getLastAuthError(),
                e.getCreatedAt(),
                e.getUpdatedAt()
        );
    }
}
