package com.apm.platform.controlplane.security;

import com.apm.platform.controlplane.domain.UserEntity;
import com.apm.platform.controlplane.repository.UserRepository;
import com.apm.platform.controlplane.service.AuditService;
import com.apm.platform.shared.api.ApiErrorResponse;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Verifies session freshness (account status + authVersion) for persistent users
 * and binds/clears the trusted TenantContext for the duration of the request.
 */
public class SessionAndTenantFilter extends OncePerRequestFilter {

    private final UserRepository userRepository;
    private final ObjectMapper objectMapper;

    public SessionAndTenantFilter(UserRepository userRepository, ObjectMapper objectMapper) {
        this.userRepository = userRepository;
        this.objectMapper = objectMapper;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        try {
            Authentication auth = SecurityContextHolder.getContext().getAuthentication();
            if (auth != null && auth.isAuthenticated()) {
                Object principalObj = auth.getPrincipal();
                if (principalObj instanceof PulseTraceUserPrincipal principal) {
                    Optional<UserEntity> latest = userRepository.findById(principal.getUserId());
                    if (latest.isEmpty()
                            || !"ACTIVE".equalsIgnoreCase(latest.get().getStatus())
                            || latest.get().getAuthVersion() != principal.getAuthVersion()) {
                        HttpSession session = request.getSession(false);
                        if (session != null) {
                            session.invalidate();
                        }
                        SecurityContextHolder.clearContext();
                        response.setStatus(HttpStatus.UNAUTHORIZED.value());
                        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
                        objectMapper.writeValue(response.getOutputStream(), new ApiErrorResponse(
                                Instant.now(),
                                HttpStatus.UNAUTHORIZED.value(),
                                HttpStatus.UNAUTHORIZED.getReasonPhrase(),
                                "SESSION_INVALIDATED",
                                "User session is no longer valid; please sign in again",
                                request.getRequestURI(),
                                List.of()
                        ));
                        return;
                    }
                    TenantContext.setTenantId(latest.get().getTenantId());
                } else {
                    // Test @WithMockUser or internal metrics scraper
                    TenantContext.setTenantId(AuditService.DEFAULT_TENANT_ID);
                }
            }
            filterChain.doFilter(request, response);
        } finally {
            TenantContext.clear();
        }
    }
}
