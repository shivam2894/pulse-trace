package com.apm.platform.controlplane.security;

import com.apm.platform.controlplane.domain.SamlIdentityProviderEntity;
import com.apm.platform.controlplane.repository.SamlIdentityProviderRepository;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.springframework.security.saml2.core.Saml2X509Credential;
import org.springframework.security.saml2.provider.service.registration.RelyingPartyRegistration;
import org.springframework.security.saml2.provider.service.registration.RelyingPartyRegistrationRepository;
import org.springframework.security.saml2.provider.service.registration.Saml2MessageBinding;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * Persistent, tenant-aware RelyingPartyRegistrationRepository backed by PostgreSQL.
 * Evicts cached registrations immediately on IdP update, disable, or certificate rotation.
 */
@Component
public class PulseTraceRelyingPartyRegistrationRepository implements RelyingPartyRegistrationRepository {

    private final SamlIdentityProviderRepository idpRepo;
    private final Cache<String, RelyingPartyRegistration> cache = Caffeine.newBuilder()
            .maximumSize(500)
            .expireAfterWrite(Duration.ofMinutes(2))
            .build();

    public PulseTraceRelyingPartyRegistrationRepository(SamlIdentityProviderRepository idpRepo) {
        this.idpRepo = idpRepo;
    }

    @Override
    public RelyingPartyRegistration findByRegistrationId(String registrationId) {
        if (registrationId == null || registrationId.isBlank()) {
            return null;
        }
        RelyingPartyRegistration cached = cache.getIfPresent(registrationId);
        if (cached != null) {
            return cached;
        }
        return idpRepo.findByRegistrationId(registrationId)
                .filter(SamlIdentityProviderEntity::isEnabled)
                .map(entity -> {
                    RelyingPartyRegistration reg = toRegistration(entity);
                    cache.put(registrationId, reg);
                    return reg;
                })
                .orElse(null);
    }

    public void evict(String registrationId) {
        if (registrationId != null) {
            cache.invalidate(registrationId);
        }
    }

    public static X509Certificate parseCertificate(String pem) {
        if (pem == null || pem.isBlank()) {
            throw new IllegalArgumentException("X.509 certificate PEM must not be blank");
        }
        String normalized = pem.trim();
        if (!normalized.contains("BEGIN CERTIFICATE")) {
            normalized = "-----BEGIN CERTIFICATE-----\n" + normalized + "\n-----END CERTIFICATE-----";
        }
        try {
            CertificateFactory cf = CertificateFactory.getInstance("X.509");
            return (X509Certificate) cf.generateCertificate(
                    new ByteArrayInputStream(normalized.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalArgumentException("Invalid X.509 certificate PEM: " + e.getMessage(), e);
        }
    }

    private static RelyingPartyRegistration toRegistration(SamlIdentityProviderEntity entity) {
        List<Saml2X509Credential> verificationCreds = new ArrayList<>();
        verificationCreds.add(Saml2X509Credential.verification(parseCertificate(entity.getIdpSigningCertPem())));
        if (entity.getIdpSecondaryCertPem() != null && !entity.getIdpSecondaryCertPem().isBlank()) {
            verificationCreds.add(Saml2X509Credential.verification(parseCertificate(entity.getIdpSecondaryCertPem())));
        }

        String spEntityId = (entity.getSpEntityId() != null && !entity.getSpEntityId().isBlank())
                ? entity.getSpEntityId()
                : "{baseUrl}/saml2/service-provider-metadata/{registrationId}";

        return RelyingPartyRegistration.withRegistrationId(entity.getRegistrationId())
                .entityId(spEntityId)
                .assertionConsumerServiceLocation("{baseUrl}/login/saml2/sso/{registrationId}")
                .assertionConsumerServiceBinding(Saml2MessageBinding.POST)
                .assertingPartyMetadata(party -> party
                        .entityId(entity.getIdpEntityId())
                        .singleSignOnServiceLocation(entity.getIdpSsoUrl())
                        .singleSignOnServiceBinding(Saml2MessageBinding.REDIRECT)
                        .wantAuthnRequestsSigned(false)
                        .verificationX509Credentials(c -> c.addAll(verificationCreds)))
                .build();
    }
}
