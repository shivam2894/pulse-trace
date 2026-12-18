package com.apm.platform.controlplane.security;

import com.apm.platform.controlplane.service.ScimTokenService;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.util.List;
import java.util.Map;

/**
 * Stateless Bearer token authentication filter for /scim/v2/** endpoints.
 * Binds authoritative TenantContext from the validated SCIM token and always clears it in finally.
 */
public class ScimTokenAuthenticationFilter extends OncePerRequestFilter {

    private final ScimTokenService scimTokenService;
    private final ObjectMapper objectMapper;

    public ScimTokenAuthenticationFilter(ScimTokenService scimTokenService, ObjectMapper objectMapper) {
        this.scimTokenService = scimTokenService;
        this.objectMapper = objectMapper;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        String authHeader = request.getHeader("Authorization");
        String bearer = null;
        if (authHeader != null && authHeader.regionMatches(true, 0, "Bearer ", 0, 7)) {
            bearer = authHeader.substring(7).trim();
        }
        var authOpt = scimTokenService.authenticateBearerToken(bearer);
        if (authOpt.isEmpty()) {
            response.setStatus(HttpStatus.UNAUTHORIZED.value());
            response.setContentType("application/scim+json");
            objectMapper.writeValue(response.getOutputStream(), Map.of(
                    "schemas", List.of("urn:ietf:params:scim:api:messages:2.0:Error"),
                    "status", "401",
                    "detail", "Invalid, expired, or missing SCIM bearer token"
            ));
            return;
        }

        var token = authOpt.get();
        SecurityContext prev = SecurityContextHolder.getContext();
        SecurityContext ctx = SecurityContextHolder.createEmptyContext();
        ctx.setAuthentication(new UsernamePasswordAuthenticationToken(
                "scim:" + token.tokenName(),
                null,
                List.of(new SimpleGrantedAuthority("ROLE_SCIM_PROVISIONER"))
        ));
        SecurityContextHolder.setContext(ctx);
        TenantContext.setTenantId(token.tenantId());
        try {
            filterChain.doFilter(request, response);
        } finally {
            TenantContext.clear();
            SecurityContextHolder.setContext(prev);
        }
    }
}
