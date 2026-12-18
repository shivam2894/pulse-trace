package com.apm.platform.controlplane.security;

import com.apm.platform.shared.api.ApiErrorResponse;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.List;
import java.util.function.Supplier;

/**
 * Constant-time shared-secret authentication filter for internal service-to-service endpoints.
 * Fails closed whenever the configured secret is missing/blank or the supplied credential does not match.
 */
public class InternalSharedSecretFilter extends OncePerRequestFilter {

    private final String headerName;
    private final boolean allowBearerAuthorization;
    private final Supplier<String> expectedSecretSupplier;
    private final String principalName;
    private final String roleName;
    private final ObjectMapper objectMapper;

    public InternalSharedSecretFilter(
            String headerName,
            boolean allowBearerAuthorization,
            Supplier<String> expectedSecretSupplier,
            String principalName,
            String roleName,
            ObjectMapper objectMapper
    ) {
        this.headerName = headerName;
        this.allowBearerAuthorization = allowBearerAuthorization;
        this.expectedSecretSupplier = expectedSecretSupplier;
        this.principalName = principalName;
        this.roleName = roleName;
        this.objectMapper = objectMapper;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        String expected = expectedSecretSupplier.get();
        if (expected == null || expected.isBlank()) {
            reject(request, response, "INTERNAL_AUTH_NOT_CONFIGURED", "Internal service authentication is not configured");
            return;
        }

        String supplied = extractCredential(request);
        if (supplied == null || supplied.isBlank() || !constantTimeEquals(expected, supplied)) {
            reject(request, response, "INVALID_INTERNAL_CREDENTIALS", "Invalid or missing internal service credentials");
            return;
        }

        UsernamePasswordAuthenticationToken auth = new UsernamePasswordAuthenticationToken(
                principalName,
                null,
                List.of(new SimpleGrantedAuthority(roleName))
        );
        org.springframework.security.core.context.SecurityContext previous = SecurityContextHolder.getContext();
        org.springframework.security.core.context.SecurityContext ctx = SecurityContextHolder.createEmptyContext();
        ctx.setAuthentication(auth);
        SecurityContextHolder.setContext(ctx);
        try {
            filterChain.doFilter(request, response);
        } finally {
            SecurityContextHolder.setContext(previous);
        }
    }

    private String extractCredential(HttpServletRequest request) {
        String headerVal = request.getHeader(headerName);
        if (headerVal != null && !headerVal.isBlank()) {
            return headerVal.trim();
        }
        if (allowBearerAuthorization) {
            String authHeader = request.getHeader("Authorization");
            if (authHeader != null && authHeader.regionMatches(true, 0, "Bearer ", 0, 7)) {
                String token = authHeader.substring(7).trim();
                if (!token.isEmpty()) {
                    return token;
                }
            }
        }
        return null;
    }

    private static boolean constantTimeEquals(String expected, String supplied) {
        return MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                supplied.getBytes(StandardCharsets.UTF_8)
        );
    }

    private void reject(HttpServletRequest request, HttpServletResponse response, String code, String message)
            throws IOException {
        SecurityContextHolder.clearContext();
        response.setStatus(HttpStatus.UNAUTHORIZED.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        objectMapper.writeValue(response.getOutputStream(), new ApiErrorResponse(
                Instant.now(),
                HttpStatus.UNAUTHORIZED.value(),
                HttpStatus.UNAUTHORIZED.getReasonPhrase(),
                code,
                message,
                request.getRequestURI(),
                List.of()
        ));
    }
}
