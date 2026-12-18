package com.apm.platform.controlplane.security;

import com.apm.platform.controlplane.domain.RoleEntity;
import com.apm.platform.controlplane.domain.SamlIdentityProviderEntity;
import com.apm.platform.controlplane.domain.UserEntity;
import com.apm.platform.controlplane.repository.RoleRepository;
import com.apm.platform.controlplane.repository.SamlIdentityProviderRepository;
import com.apm.platform.controlplane.repository.UserRepository;
import com.apm.platform.controlplane.service.AuditService;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.opensaml.saml.saml2.core.Assertion;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.core.Authentication;
import org.springframework.security.saml2.core.Saml2Error;
import org.springframework.security.saml2.provider.service.authentication.OpenSaml5AuthenticationProvider;
import org.springframework.security.saml2.provider.service.authentication.Saml2Authentication;
import org.springframework.security.saml2.provider.service.authentication.Saml2AuthenticationException;
import org.springframework.security.saml2.provider.service.authentication.Saml2AuthenticatedPrincipal;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;

/**
 * SAML 2.0 authentication service wrapping OpenSaml5AuthenticationProvider with:
 * - Assertion replay protection
 * - Unsolicited IdP-initiated SSO policy enforcement
 * - Strict tenant-scoped issuer + subject identity mapping
 * - Controlled JIT provisioning and explicit group-to-role mapping
 */
@Service
public class PulseTraceSamlAuthenticationService {

    private static final Set<String> ALLOWED_ROLES = Set.of("ORG_ADMIN", "OPERATOR", "DEVELOPER", "VIEWER");

    private final SamlIdentityProviderRepository idpRepo;
    private final UserRepository userRepo;
    private final RoleRepository roleRepo;
    private final AuditService auditService;
    private final Cache<String, Instant> seenAssertions = Caffeine.newBuilder()
            .maximumSize(50_000)
            .expireAfterWrite(Duration.ofMinutes(15))
            .build();

    public PulseTraceSamlAuthenticationService(
            SamlIdentityProviderRepository idpRepo,
            UserRepository userRepo,
            RoleRepository roleRepo,
            AuditService auditService
    ) {
        this.idpRepo = idpRepo;
        this.userRepo = userRepo;
        this.roleRepo = roleRepo;
        this.auditService = auditService;
    }

    public AuthenticationProvider buildAuthenticationProvider() {
        OpenSaml5AuthenticationProvider provider = new OpenSaml5AuthenticationProvider();
        var defaultConverter = OpenSaml5AuthenticationProvider.createDefaultResponseAuthenticationConverter();
        provider.setResponseAuthenticationConverter(responseToken -> {
            Saml2Authentication defaultAuth = defaultConverter.convert(responseToken);
            return mapAndValidate(responseToken, defaultAuth);
        });
        return provider;
    }

    @Transactional
    public Saml2Authentication mapAndValidate(
            OpenSaml5AuthenticationProvider.ResponseToken responseToken,
            Saml2Authentication defaultAuth) {
        String regId = responseToken.getToken().getRelyingPartyRegistration().getRegistrationId();
        SamlIdentityProviderEntity idp = idpRepo.findByRegistrationId(regId)
                .filter(SamlIdentityProviderEntity::isEnabled)
                .orElseThrow(() -> new Saml2AuthenticationException(
                        new Saml2Error("idp_disabled", "SAML Identity Provider is disabled or unknown")));

        // 1. Replay protection + IdP-initiated SSO guard
        var samlResponse = responseToken.getResponse();
        if (samlResponse.getInResponseTo() == null && !idp.isAllowIdpInitiated()) {
            recordRejected(idp, "unknown", "IDP_INITIATED_SSO_DISABLED");
            throw new Saml2AuthenticationException(new Saml2Error("idp_initiated_sso_disabled",
                    "Unsolicited IdP-initiated SAML assertions are disabled for this tenant"));
        }

        List<Assertion> assertions = samlResponse.getAssertions();
        if (assertions == null || assertions.isEmpty()) {
            recordRejected(idp, "unknown", "MISSING_ASSERTION");
            throw new Saml2AuthenticationException(new Saml2Error("missing_assertion", "SAML response contains no assertions"));
        }
        Assertion primaryAssertion = assertions.get(0);
        String assertionId = primaryAssertion.getID();
        if (assertionId == null || assertionId.isBlank()) {
            recordRejected(idp, "unknown", "MISSING_ASSERTION_ID");
            throw new Saml2AuthenticationException(new Saml2Error("missing_assertion_id", "SAML assertion missing ID"));
        }
        String replayKey = regId + ":" + assertionId;
        if (seenAssertions.asMap().putIfAbsent(replayKey, Instant.now()) != null) {
            recordRejected(idp, "unknown", "ASSERTION_REPLAY_DETECTED");
            throw new Saml2AuthenticationException(new Saml2Error("assertion_replay",
                    "SAML assertion has already been consumed"));
        }

        // 2. Issuer & Subject extraction
        Saml2AuthenticatedPrincipal samlPrincipal = (Saml2AuthenticatedPrincipal) defaultAuth.getPrincipal();
        String issuer = primaryAssertion.getIssuer() != null ? primaryAssertion.getIssuer().getValue() : null;
        if (issuer == null || !issuer.equals(idp.getIdpEntityId())) {
            recordRejected(idp, samlPrincipal.getName(), "ISSUER_MISMATCH");
            throw new Saml2AuthenticationException(new Saml2Error("invalid_issuer",
                    "SAML assertion issuer does not match configured IdP entityId"));
        }

        String subject = samlPrincipal.getName();
        if (subject == null || subject.isBlank()) {
            recordRejected(idp, "unknown", "MISSING_SUBJECT");
            throw new Saml2AuthenticationException(new Saml2Error("missing_subject", "SAML assertion missing NameID subject"));
        }

        // 3. Tenant-safe externalIssuer + externalSubject lookup (never merge by email)
        Optional<UserEntity> existingOpt = userRepo.findByExternalIssuerAndExternalSubject(issuer, subject);
        UserEntity user;
        if (existingOpt.isPresent()) {
            user = existingOpt.get();
            if (!user.getTenantId().equals(idp.getTenantId())) {
                recordRejected(idp, subject, "CROSS_TENANT_IDENTITY_CONFLICT");
                throw new Saml2AuthenticationException(new Saml2Error("tenant_mismatch",
                        "SAML identity belongs to a different tenant"));
            }
            if (!"ACTIVE".equalsIgnoreCase(user.getStatus())) {
                recordRejected(idp, user.getUsername(), "USER_DISABLED");
                throw new Saml2AuthenticationException(new Saml2Error("user_disabled",
                        "PulseTrace account is disabled"));
            }
        } else {
            if (!idp.isJitProvisioning()) {
                recordRejected(idp, subject, "JIT_DISABLED_USER_NOT_PROVISIONED");
                throw new Saml2AuthenticationException(new Saml2Error("user_not_provisioned",
                        "No PulseTrace user is linked to this SAML identity and JIT provisioning is disabled"));
            }
            user = provisionJitUser(idp, issuer, subject, samlPrincipal);
        }

        Set<String> roleNames = user.getRoles().stream()
                .map(RoleEntity::getName)
                .collect(Collectors.toSet());

        idp.setLastAuthError(null);
        idpRepo.save(idp);

        auditService.record(
                idp.getTenantId(),
                "SAML_LOGIN_SUCCESS",
                "SESSION",
                user.getId(),
                user.getUsername(),
                AuditService.OUTCOME_SUCCESS,
                Map.of("registrationId", regId, "issuer", issuer)
        );

        PulseTraceSamlPrincipal principal = new PulseTraceSamlPrincipal(
                user.getId(),
                user.getTenantId(),
                user.getUsername(),
                user.getDisplayName(),
                user.getAuthProvider(),
                true,
                user.getAuthVersion(),
                roleNames,
                regId
        );
        return new Saml2Authentication(principal, defaultAuth.getSaml2Response(), principal.getAuthorities());
    }

    private UserEntity provisionJitUser(
            SamlIdentityProviderEntity idp,
            String issuer,
            String subject,
            Saml2AuthenticatedPrincipal samlPrincipal) {
        Map<String, String> attrMap = idp.getAttributeMappings() != null ? idp.getAttributeMappings() : Map.of();
        String emailAttr = attrMap.getOrDefault("email", "email");
        String displayAttr = attrMap.getOrDefault("displayName", "displayName");
        String usernameAttr = attrMap.getOrDefault("username", "username");
        String groupsAttr = attrMap.getOrDefault("groups", "groups");

        String email = firstStringAttr(samlPrincipal, emailAttr);
        String displayName = firstStringAttr(samlPrincipal, displayAttr);
        String preferredUsername = firstStringAttr(samlPrincipal, usernameAttr);

        String baseUsername = (preferredUsername != null && !preferredUsername.isBlank())
                ? preferredUsername.trim()
                : (email != null && !email.isBlank() ? email.trim() : "saml-" + Integer.toHexString((issuer + ":" + subject).hashCode()));
        String username = baseUsername;
        int suffix = 1;
        while (userRepo.findByTenantIdAndUsername(idp.getTenantId(), username).isPresent()) {
            username = baseUsername + "-" + (suffix++);
        }

        Set<RoleEntity> assignedRoles = resolveMappedRoles(idp, samlPrincipal, groupsAttr);

        UserEntity user = new UserEntity();
        user.setTenantId(idp.getTenantId());
        user.setUsername(username);
        user.setEmail(email);
        user.setDisplayName(displayName != null && !displayName.isBlank() ? displayName : username);
        user.setAuthProvider("SAML2");
        user.setProvisioningSource("SAML2");
        user.setExternalIssuer(issuer);
        user.setExternalSubject(subject);
        user.setStatus("ACTIVE");
        user.setLastSyncedAt(Instant.now());
        user.setRoles(assignedRoles);
        UserEntity saved = userRepo.save(user);

        auditService.record(
                idp.getTenantId(),
                "SAML_JIT_USER_CREATED",
                "USER",
                saved.getId(),
                saved.getUsername(),
                AuditService.OUTCOME_SUCCESS,
                Map.of("registrationId", idp.getRegistrationId(), "issuer", issuer,
                        "roles", assignedRoles.stream().map(RoleEntity::getName).sorted().toList())
        );
        return saved;
    }

    private Set<RoleEntity> resolveMappedRoles(
            SamlIdentityProviderEntity idp,
            Saml2AuthenticatedPrincipal samlPrincipal,
            String groupsAttr) {
        Map<String, String> mappings = idp.getRoleMappings() != null ? idp.getRoleMappings() : Map.of();
        List<Object> rawGroups = samlPrincipal.getAttribute(groupsAttr);
        Set<RoleEntity> resolved = new LinkedHashSet<>();
        if (rawGroups != null) {
            for (Object g : rawGroups) {
                if (g == null) continue;
                String claim = g.toString().trim();
                String targetRole = mappings.get(claim);
                if (targetRole != null) {
                    String norm = targetRole.trim().toUpperCase(Locale.ROOT);
                    if (ALLOWED_ROLES.contains(norm)) {
                        roleRepo.findByName(norm).ifPresent(resolved::add);
                    } else {
                        auditService.recordIsolated(
                                idp.getTenantId(),
                                "SAML_ROLE_MAPPING_REJECTED",
                                "SAML_IDP",
                                idp.getId(),
                                claim,
                                AuditService.OUTCOME_FAILURE,
                                Map.of("invalidRole", targetRole)
                        );
                    }
                }
            }
        }
        if (resolved.isEmpty()) {
            String fallback = idp.getDefaultRole() != null ? idp.getDefaultRole().trim().toUpperCase(Locale.ROOT) : "VIEWER";
            if ("ORG_ADMIN".equals(fallback) || "ADMIN".equals(fallback) || !ALLOWED_ROLES.contains(fallback)) {
                fallback = "VIEWER";
            }
            String finalFallback = fallback;
            roleRepo.findByName(finalFallback)
                    .or(() -> roleRepo.findByName("VIEWER"))
                    .ifPresent(resolved::add);
        }
        return resolved;
    }

    private void recordRejected(SamlIdentityProviderEntity idp, String actor, String reason) {
        idp.setLastAuthError(reason);
        idpRepo.save(idp);
        auditService.recordIsolated(
                idp.getTenantId(),
                "SAML_LOGIN_REJECTED",
                "SESSION",
                idp.getId(),
                actor,
                AuditService.OUTCOME_FAILURE,
                Map.of("registrationId", idp.getRegistrationId(), "reason", reason)
        );
    }

    private static String firstStringAttr(Saml2AuthenticatedPrincipal p, String attr) {
        if (attr == null || attr.isBlank()) return null;
        List<Object> vals = p.getAttribute(attr);
        if (vals == null || vals.isEmpty() || vals.get(0) == null) return null;
        return vals.get(0).toString();
    }
}
