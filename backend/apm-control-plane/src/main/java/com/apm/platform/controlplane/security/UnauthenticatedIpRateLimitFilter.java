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
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.InetAddress;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * Layer A (Pre-Auth) bounded IP rate limiter.
 * Protects authentication endpoints against brute-force or random-header floods
 * without ever allocating buckets from client-supplied API-key headers.
 */
public class UnauthenticatedIpRateLimitFilter extends OncePerRequestFilter {

    private static final Pattern SAFE_IP_LITERAL = Pattern.compile("^[0-9a-fA-F.:]{2,45}$");

    private final long requestsPerMinute;
    private final ObjectMapper objectMapper;
    private final Set<String> trustedProxies;
    private final Cache<String, Bucket> ipBuckets;

    public UnauthenticatedIpRateLimitFilter(
            long requestsPerMinute,
            long maxEntries,
            Duration ttl,
            Set<String> trustedProxies,
            ObjectMapper objectMapper
    ) {
        this(requestsPerMinute, maxEntries, ttl, trustedProxies, objectMapper, Ticker.systemTicker());
    }

    public UnauthenticatedIpRateLimitFilter(
            long requestsPerMinute,
            long maxEntries,
            Duration ttl,
            Set<String> trustedProxies,
            ObjectMapper objectMapper,
            Ticker ticker
    ) {
        this.requestsPerMinute = Math.max(1L, requestsPerMinute);
        this.trustedProxies = trustedProxies == null ? Set.of() : Set.copyOf(trustedProxies);
        this.objectMapper = objectMapper;
        this.ipBuckets = Caffeine.newBuilder()
                .maximumSize(Math.max(100L, maxEntries))
                .expireAfterAccess(ttl != null ? ttl : Duration.ofMinutes(10))
                .ticker(ticker)
                .build();
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        String clientIp = resolveClientIp(request);
        Bucket bucket = ipBuckets.get(clientIp, k -> Bucket.builder()
                .addLimit(Bandwidth.builder()
                        .capacity(requestsPerMinute)
                        .refillGreedy(requestsPerMinute, Duration.ofMinutes(1))
                        .build())
                .build());

        ConsumptionProbe probe = bucket.tryConsumeAndReturnRemaining(1);
        if (probe.isConsumed()) {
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
                "IP_RATE_LIMIT_EXCEEDED",
                "Too many requests from client IP",
                request.getRequestURI(),
                List.of()
        );
        objectMapper.writeValue(response.getOutputStream(), body);
    }

    public String resolveClientIp(HttpServletRequest request) {
        String remote = normalizeIp(request.getRemoteAddr());
        if (remote != null && trustedProxies.contains(remote)) {
            String xff = request.getHeader("X-Forwarded-For");
            if (xff != null && !xff.isBlank()) {
                String first = xff.split(",")[0].trim();
                String parsed = normalizeIp(first);
                if (parsed != null) {
                    return parsed;
                }
            }
        }
        return remote != null ? remote : "unknown";
    }

    private static String normalizeIp(String candidate) {
        if (candidate == null) {
            return null;
        }
        String trimmed = candidate.trim();
        if (trimmed.isEmpty() || !SAFE_IP_LITERAL.matcher(trimmed).matches()) {
            return null;
        }
        try {
            return InetAddress.getByName(trimmed).getHostAddress();
        } catch (Exception e) {
            return null;
        }
    }

    public long estimatedSize() {
        ipBuckets.cleanUp();
        return ipBuckets.estimatedSize();
    }

    public void clearBucketsForTest() {
        ipBuckets.invalidateAll();
        ipBuckets.cleanUp();
    }
}
