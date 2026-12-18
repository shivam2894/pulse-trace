package com.apm.platform.controlplane.api;

import com.apm.platform.controlplane.repository.SamlIdentityProviderRepository;
import com.apm.platform.controlplane.security.AuthorizationService;
import com.apm.platform.controlplane.security.OidcProperties;
import com.apm.platform.controlplane.security.PulseTraceUserPrincipal;
import com.apm.platform.controlplane.security.TenantContext;
import com.apm.platform.controlplane.service.AuditService;
import com.apm.platform.shared.api.ApiErrorResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.DisabledException;
import org.springframework.security.authentication.LockedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.*;

@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {

    public record LoginRequest(@NotBlank String username, @NotBlank String password) {}
    public record OidcProviderInfo(String id, String name, String loginUrl) {}
    public record SamlProviderInfo(String id, String name, String loginUrl) {}
    public record AuthProvidersResponse(
            boolean localLoginEnabled,
            List<OidcProviderInfo> oidcProviders,
            List<SamlProviderInfo> samlProviders) {}
    public record AdminSessionResponse(
            String username,
            String displayName,
            boolean authenticated,
            UUID tenantId,
            String authProvider,
            Set<String> roles,
            Set<String> permissions
    ) {}

    private final AuthenticationManager authenticationManager;
    private final AuditService auditService;
    private final AuthorizationService authorizationService;
    private final OidcProperties oidcProperties;
    private final ObjectProvider<ClientRegistrationRepository> clientRegistrations;
    private final SamlIdentityProviderRepository samlIdpRepository;
    private final HttpSessionSecurityContextRepository securityContextRepository = new HttpSessionSecurityContextRepository();

    public AuthController(
            AuthenticationManager authenticationManager,
            AuditService auditService,
            AuthorizationService authorizationService,
            OidcProperties oidcProperties,
            ObjectProvider<ClientRegistrationRepository> clientRegistrations,
            SamlIdentityProviderRepository samlIdpRepository
    ) {
        this.authenticationManager = authenticationManager;
        this.auditService = auditService;
        this.authorizationService = authorizationService;
        this.oidcProperties = oidcProperties;
        this.clientRegistrations = clientRegistrations;
        this.samlIdpRepository = samlIdpRepository;
    }

    @GetMapping("/providers")
    public AuthProvidersResponse providers() {
        List<OidcProviderInfo> oidc = new ArrayList<>();
        ClientRegistrationRepository repo = clientRegistrations.getIfAvailable();
        if (repo instanceof Iterable<?> iterable) {
            for (Object item : iterable) {
                if (item instanceof ClientRegistration reg) {
                    oidc.add(new OidcProviderInfo(
                            reg.getRegistrationId(),
                            reg.getClientName() != null ? reg.getClientName() : reg.getRegistrationId(),
                            "/oauth2/authorization/" + reg.getRegistrationId()
                    ));
                }
            }
        }
        List<SamlProviderInfo> saml = samlIdpRepository.findAllByEnabledTrue().stream()
                .map(p -> new SamlProviderInfo(
                        p.getRegistrationId(),
                        p.getDisplayName(),
                        "/saml2/authenticate/" + p.getRegistrationId()
                ))
                .toList();
        return new AuthProvidersResponse(oidcProperties.isLocalLoginEnabled(), oidc, saml);
    }

    @PostMapping("/login")
    public ResponseEntity<?> login(
            @Valid @RequestBody LoginRequest req,
            HttpServletRequest request,
            HttpServletResponse response) {
        if (!oidcProperties.isLocalLoginEnabled()) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(new ApiErrorResponse(
                    Instant.now(),
                    HttpStatus.FORBIDDEN.value(),
                    HttpStatus.FORBIDDEN.getReasonPhrase(),
                    "LOCAL_LOGIN_DISABLED",
                    "Local password authentication is disabled; use configured OIDC SSO provider",
                    request.getRequestURI(),
                    List.of()
            ));
        }
        try {
            Authentication auth = authenticationManager.authenticate(
                    new UsernamePasswordAuthenticationToken(req.username(), req.password()));
            SecurityContext context = SecurityContextHolder.createEmptyContext();
            context.setAuthentication(auth);
            SecurityContextHolder.setContext(context);
            securityContextRepository.saveContext(context, request, response);

            UUID tenantId = auth.getPrincipal() instanceof PulseTraceUserPrincipal p
                    ? p.getTenantId()
                    : AuditService.DEFAULT_TENANT_ID;
            auditService.record(
                    tenantId,
                    "AUTH_LOGIN_SUCCESS",
                    "SESSION",
                    null,
                    auth.getName(),
                    AuditService.OUTCOME_SUCCESS,
                    Map.of("method", "password")
            );
            return ResponseEntity.ok(buildSessionResponse(auth, tenantId));
        } catch (BadCredentialsException | DisabledException | LockedException ex) {
            auditService.recordIsolated(
                    AuditService.DEFAULT_TENANT_ID,
                    "AUTH_LOGIN_FAILURE",
                    "SESSION",
                    null,
                    req.username(),
                    AuditService.OUTCOME_FAILURE,
                    Map.of("reason", ex instanceof BadCredentialsException ? "BAD_CREDENTIALS" : "ACCOUNT_DISABLED")
            );
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(new ApiErrorResponse(
                    Instant.now(),
                    HttpStatus.UNAUTHORIZED.value(),
                    HttpStatus.UNAUTHORIZED.getReasonPhrase(),
                    "INVALID_CREDENTIALS",
                    "Invalid username or password, or account is disabled",
                    request.getRequestURI(),
                    List.of()
            ));
        }
    }

    @PostMapping("/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void logout(HttpServletRequest request, Authentication authentication) {
        String actor = authentication != null && authentication.getName() != null
                ? authentication.getName()
                : AuditService.currentActor();
        UUID tenantId = authentication != null && authentication.getPrincipal() instanceof PulseTraceUserPrincipal p
                ? p.getTenantId()
                : AuditService.DEFAULT_TENANT_ID;
        HttpSession session = request.getSession(false);
        if (session != null) {
            session.invalidate();
        }
        SecurityContextHolder.clearContext();
        TenantContext.clear();
        auditService.record(
                tenantId,
                "AUTH_LOGOUT",
                "SESSION",
                null,
                actor,
                AuditService.OUTCOME_SUCCESS,
                Map.of()
        );
    }

    @GetMapping("/me")
    public AdminSessionResponse me(Authentication authentication) {
        UUID tenantId = TenantContext.getTenantIdOrNull() != null
                ? TenantContext.getTenantIdOrNull()
                : AuditService.DEFAULT_TENANT_ID;
        return buildSessionResponse(authentication, tenantId);
    }

    private AdminSessionResponse buildSessionResponse(Authentication auth, UUID tenantId) {
        String displayName = auth.getName();
        String provider = "LOCAL";
        if (auth.getPrincipal() instanceof PulseTraceUserPrincipal p) {
            displayName = p.getDisplayName();
            provider = p.getAuthProvider();
            tenantId = p.getTenantId();
        }
        return new AdminSessionResponse(
                auth.getName(),
                displayName,
                true,
                tenantId,
                provider,
                authorizationService.currentRoles(),
                authorizationService.currentPermissions()
        );
    }
}
