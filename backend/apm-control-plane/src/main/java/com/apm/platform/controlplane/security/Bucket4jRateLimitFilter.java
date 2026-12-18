package com.apm.platform.controlplane.security;

import com.apm.platform.shared.api.ApiErrorResponse;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.Ticker;
import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;
import io.github.bucket4j.ConsumptionProbe;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * Layer B (Post-Authentication) per-API-key rate limiter.
 * Executes strictly after ApiKeyAuthenticationFilter and keys bounded Caffeine buckets
 * by authenticated principal.apiKeyId() — never by client-supplied key prefixes.
 */
public class Bucket4jRateLimitFilter extends OncePerRequestFilter {

    private final long requestsPerMinute;
    private final ObjectMapper objectMapper;
    private final Cache<UUID, Bucket> buckets;

    public Bucket4jRateLimitFilter(long requestsPerMinute, ObjectMapper objectMapper) {
        this(requestsPerMinute, 50_000L, Duration.ofMinutes(15), objectMapper, Ticker.systemTicker());
    }

    public Bucket4jRateLimitFilter(
            long requestsPerMinute,
            long maxEntries,
            Duration ttl,
            ObjectMapper objectMapper,
            Ticker ticker
    ) {
        this.requestsPerMinute = Math.max(1L, requestsPerMinute);
        this.objectMapper = objectMapper;
        this.buckets = Caffeine.newBuilder()
                .maximumSize(Math.max(100L, maxEntries))
                .expireAfterAccess(ttl != null ? ttl : Duration.ofMinutes(15))
                .ticker(ticker)
                .build();
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !(auth.getPrincipal() instanceof ApiKeyPrincipal principal)) {
            filterChain.doFilter(request, response);
            return;
        }

        UUID bucketKey = principal.keyId();
        Bucket bucket = buckets.get(bucketKey, k -> Bucket.builder()
                .addLimit(Bandwidth.builder()
                        .capacity(requestsPerMinute)
                        .refillGreedy(requestsPerMinute, Duration.ofMinutes(1))
                        .build())
                .build());

        ConsumptionProbe probe = bucket.tryConsumeAndReturnRemaining(1);
        if (probe.isConsumed()) {
            response.setHeader("X-Rate-Limit-Remaining", String.valueOf(probe.getRemainingTokens()));
            filterChain.doFilter(request, response);
            return;
        }

        long retryAfterSec = Math.max(1L, TimeUnit.NANOSECONDS.toSeconds(probe.getNanosToWaitForRefill()));
        response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
        response.setHeader("Retry-After", String.valueOf(retryAfterSec));
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        ApiErrorResponse body = new ApiErrorResponse(
                Instant.now(),
                HttpStatus.TOO_MANY_REQUESTS.value(),
                HttpStatus.TOO_MANY_REQUESTS.getReasonPhrase(),
                "RATE_LIMIT_EXCEEDED",
                "Agent request rate limit exceeded",
                request.getRequestURI(),
                List.of()
        );
        objectMapper.writeValue(response.getOutputStream(), body);
    }

    public long estimatedSize() {
        buckets.cleanUp();
        return buckets.estimatedSize();
    }

    public void clearBucketsForTest() {
        buckets.invalidateAll();
        buckets.cleanUp();
    }
}
