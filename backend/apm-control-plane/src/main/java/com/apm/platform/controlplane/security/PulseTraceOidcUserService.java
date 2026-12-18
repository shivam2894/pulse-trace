package com.apm.platform.controlplane.security;

import com.apm.platform.controlplane.domain.RoleEntity;
import com.apm.platform.controlplane.domain.UserEntity;
import com.apm.platform.controlplane.repository.RoleRepository;
import com.apm.platform.controlplane.repository.UserRepository;
import com.apm.platform.controlplane.service.AuditService;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.client.oidc.userinfo.OidcUserRequest;
import org.springframework.security.oauth2.client.oidc.userinfo.OidcUserService;
import org.springframework.security.oauth2.client.userinfo.OAuth2UserService;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.OidcUserInfo;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;
import java.util.stream.Collectors;

/**
 * Maps validated OIDC identities (iss + sub) to persistent PulseTrace users.
 * Never merges accounts solely by email and never auto-grants ORG_ADMIN via JIT.
 */
@Service
public class PulseTraceOidcUserService implements OAuth2UserService<OidcUserRequest, OidcUser> {

    private final OidcUserService delegate = new OidcUserService();
    private final UserRepository userRepository;
    private final RoleRepository roleRepository;
    private final OidcProperties oidcProperties;
    private final AuditService auditService;

    public PulseTraceOidcUserService(
            UserRepository userRepository,
            RoleRepository roleRepository,
            OidcProperties oidcProperties,
            AuditService auditService
    ) {
        this.userRepository = userRepository;
        this.roleRepository = roleRepository;
        this.oidcProperties = oidcProperties;
        this.auditService = auditService;
    }

    @Override
    @Transactional
    public OidcUser loadUser(OidcUserRequest userRequest) throws OAuth2AuthenticationException {
        OidcUser oidcUser = delegate.loadUser(userRequest);
        return mapOidcUser(oidcUser);
    }

    public OidcUser mapOidcUser(OidcUser oidcUser) {
        String issuer = oidcUser.getIssuer() != null ? oidcUser.getIssuer().toString() : null;
        String subject = oidcUser.getSubject();
        if (issuer == null || issuer.isBlank() || subject == null || subject.isBlank()) {
            throw new OAuth2AuthenticationException(new OAuth2Error("invalid_oidc_identity",
                    "OIDC token missing required issuer or subject claim", null));
        }

        Optional<UserEntity> existing = userRepository.findByExternalIssuerAndExternalSubject(issuer, subject);
        UserEntity user;
        if (existing.isPresent()) {
            user = existing.get();
            if (!"ACTIVE".equalsIgnoreCase(user.getStatus())) {
                throw new OAuth2AuthenticationException(new OAuth2Error("user_disabled",
                        "PulseTrace account is disabled", null));
            }
        } else {
            if (!oidcProperties.isJitProvisioning()) {
                auditService.recordIsolated(
                        AuditService.DEFAULT_TENANT_ID,
                        "OIDC_LOGIN_REJECTED",
                        "SESSION",
                        null,
                        subject,
                        AuditService.OUTCOME_FAILURE,
                        Map.of("reason", "USER_NOT_PROVISIONED", "issuer", issuer)
                );
                throw new OAuth2AuthenticationException(new OAuth2Error("user_not_provisioned",
                        "No PulseTrace user is linked to this OIDC identity", null));
            }
            user = provisionJitUser(issuer, subject, oidcUser);
        }

        Set<String> roles = user.getRoles().stream()
                .map(RoleEntity::getName)
                .collect(Collectors.toSet());

        auditService.record(
                user.getTenantId(),
                "OIDC_LOGIN_SUCCESS",
                "SESSION",
                user.getId(),
                user.getUsername(),
                AuditService.OUTCOME_SUCCESS,
                Map.of("issuer", issuer)
        );

        return new PulseTraceOidcPrincipal(
                user.getId(),
                user.getTenantId(),
                user.getUsername(),
                user.getDisplayName(),
                user.getAuthProvider(),
                "ACTIVE".equalsIgnoreCase(user.getStatus()),
                user.getAuthVersion(),
                roles,
                oidcUser
        );
    }

    private UserEntity provisionJitUser(String issuer, String subject, OidcUser oidcUser) {
        String roleName = oidcProperties.getDefaultRole() != null
                ? oidcProperties.getDefaultRole().trim().toUpperCase(Locale.ROOT)
                : "VIEWER";
        if ("ORG_ADMIN".equals(roleName) || "ADMIN".equals(roleName)) {
            roleName = "VIEWER";
        }
        RoleEntity role = roleRepository.findByName(roleName)
                .orElseGet(() -> roleRepository.findByName("VIEWER")
                        .orElseThrow(() -> new IllegalStateException("VIEWER role missing")));

        String preferred = oidcUser.getPreferredUsername();
        String baseUsername = (preferred != null && !preferred.isBlank())
                ? preferred.trim()
                : "oidc-" + Integer.toHexString((issuer + ":" + subject).hashCode());
        String username = baseUsername;
        int suffix = 1;
        while (userRepository.findByTenantIdAndUsername(AuditService.DEFAULT_TENANT_ID, username).isPresent()) {
            username = baseUsername + "-" + (suffix++);
        }

        UserEntity entity = new UserEntity();
        entity.setTenantId(AuditService.DEFAULT_TENANT_ID);
        entity.setUsername(username);
        entity.setEmail(oidcUser.getEmail());
        entity.setDisplayName(oidcUser.getFullName() != null && !oidcUser.getFullName().isBlank()
                ? oidcUser.getFullName() : username);
        entity.setAuthProvider("OIDC");
        entity.setExternalIssuer(issuer);
        entity.setExternalSubject(subject);
        entity.setStatus("ACTIVE");
        entity.setRoles(Set.of(role));
        UserEntity saved = userRepository.save(entity);

        auditService.record(
                saved.getTenantId(),
                "OIDC_USER_PROVISIONED",
                "USER",
                saved.getId(),
                saved.getUsername(),
                AuditService.OUTCOME_SUCCESS,
                Map.of("issuer", issuer, "role", role.getName())
        );
        return saved;
    }

    public static class PulseTraceOidcPrincipal extends PulseTraceUserPrincipal implements OidcUser {
        private final OidcUser delegate;

        public PulseTraceOidcPrincipal(
                UUID userId,
                UUID tenantId,
                String username,
                String displayName,
                String authProvider,
                boolean active,
                long authVersion,
                Set<String> roles,
                OidcUser delegate
        ) {
            super(userId, tenantId, username, displayName, null, authProvider, active, authVersion, roles);
            this.delegate = delegate;
        }

        @Override
        public Map<String, Object> getClaims() { return delegate.getClaims(); }

        @Override
        public OidcUserInfo getUserInfo() { return delegate.getUserInfo(); }

        @Override
        public OidcIdToken getIdToken() { return delegate.getIdToken(); }

        @Override
        public Map<String, Object> getAttributes() { return delegate.getAttributes(); }

        @Override
        public String getName() { return getUsername(); }

        @Override
        public Collection<? extends GrantedAuthority> getAuthorities() { return super.getAuthorities(); }
    }
}
