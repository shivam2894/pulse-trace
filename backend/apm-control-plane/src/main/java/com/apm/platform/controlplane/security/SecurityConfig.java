package com.apm.platform.controlplane.security;

import com.apm.platform.controlplane.repository.UserRepository;
import com.apm.platform.controlplane.service.ApiKeyService;
import com.apm.platform.controlplane.service.ScimTokenService;
import com.apm.platform.shared.api.ApiErrorResponse;
import tools.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.ProviderManager;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.authentication.configuration.AuthenticationConfiguration;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.web.DefaultOAuth2AuthorizationRequestResolver;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestCustomizers;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfTokenRequestAttributeHandler;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

@Configuration
@EnableMethodSecurity
@EnableConfigurationProperties({AdminAuthProperties.class, InternalServiceAuthProperties.class, OidcProperties.class})
public class SecurityConfig {

    public static final String INTERNAL_OTLP_SECRET_HEADER = "X-PulseTrace-Internal-Secret";
    public static final String ALERTMANAGER_SECRET_HEADER = "X-PulseTrace-Alertmanager-Secret";
    public static final String METRICS_SCRAPE_SECRET_HEADER = "X-PulseTrace-Metrics-Secret";

    private static final Logger log = LoggerFactory.getLogger(SecurityConfig.class);

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    public AuthenticationManager authenticationManager(AuthenticationConfiguration config) throws Exception {
        return config.getAuthenticationManager();
    }

    @Bean
    public org.springframework.boot.web.servlet.FilterRegistrationBean<UnauthenticatedIpRateLimitFilter> disableGlobalIpRateLimit(
            UnauthenticatedIpRateLimitFilter filter) {
        var reg = new org.springframework.boot.web.servlet.FilterRegistrationBean<>(filter);
        reg.setEnabled(false);
        return reg;
    }

    @Bean
    public org.springframework.boot.web.servlet.FilterRegistrationBean<Bucket4jRateLimitFilter> disableGlobalBucket4jRateLimit(
            Bucket4jRateLimitFilter filter) {
        var reg = new org.springframework.boot.web.servlet.FilterRegistrationBean<>(filter);
        reg.setEnabled(false);
        return reg;
    }

    @Bean
    public UnauthenticatedIpRateLimitFilter unauthenticatedIpRateLimitFilter(
            @Value("${apm.ratelimit.unauthenticated-ip-rpm:240}") long ipRpm,
            @Value("${apm.ratelimit.unauthenticated-max-entries:10000}") long maxEntries,
            @Value("${apm.ratelimit.unauthenticated-ttl-minutes:10}") long ttlMinutes,
            @Value("${apm.ratelimit.trusted-proxies:}") String trustedProxiesRaw,
            ObjectMapper objectMapper) {
        Set<String> trusted = Arrays.stream((trustedProxiesRaw == null ? "" : trustedProxiesRaw).split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .collect(Collectors.toSet());
        return new UnauthenticatedIpRateLimitFilter(
                ipRpm, maxEntries, Duration.ofMinutes(ttlMinutes), trusted, objectMapper);
    }

    @Bean
    public Bucket4jRateLimitFilter bucket4jRateLimitFilter(
            @Value("${apm.ratelimit.agent-requests-per-minute:120}") long rpm,
            ObjectMapper objectMapper) {
        return new Bucket4jRateLimitFilter(rpm, objectMapper);
    }

    @Bean
    public CorsConfigurationSource rumCorsConfigurationSource(
            @Value("${apm.cors.allowed-origins:}") String allowedOriginsRaw) {
        List<String> origins = Arrays.stream((allowedOriginsRaw == null ? "" : allowedOriginsRaw).split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty() && !"*".equals(s))
                .toList();
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        if (!origins.isEmpty()) {
            CorsConfiguration cfg = new CorsConfiguration();
            cfg.setAllowedOrigins(origins);
            cfg.setAllowedMethods(List.of("POST", "OPTIONS"));
            cfg.setAllowedHeaders(List.of("Content-Type", "X-APM-API-Key", "traceparent", "tracestate"));
            cfg.setAllowCredentials(false);
            cfg.setMaxAge(3600L);
            source.registerCorsConfiguration("/api/v1/rum/ingest", cfg);
        }
        return source;
    }

    @Bean
    @Order(0)
    public SecurityFilterChain internalOtlpAuthFilterChain(
            HttpSecurity http,
            InternalServiceAuthProperties internalAuthProps,
            @Value("${apm.ratelimit.internal-auth-rpm:6000}") long internalRpm,
            @Value("${apm.ratelimit.unauthenticated-max-entries:10000}") long maxEntries,
            @Value("${apm.ratelimit.unauthenticated-ttl-minutes:10}") long ttlMinutes,
            @Value("${apm.ratelimit.trusted-proxies:}") String trustedProxiesRaw,
            ObjectMapper objectMapper) throws Exception {
        Set<String> trusted = parseTrustedProxies(trustedProxiesRaw);
        UnauthenticatedIpRateLimitFilter internalIpLimiter = new UnauthenticatedIpRateLimitFilter(
                internalRpm, maxEntries, Duration.ofMinutes(ttlMinutes), trusted, objectMapper);
        InternalSharedSecretFilter secretFilter = new InternalSharedSecretFilter(
                INTERNAL_OTLP_SECRET_HEADER,
                false,
                internalAuthProps::getOtlpAuthSecret,
                "envoy-internal",
                "ROLE_INTERNAL_ENVOY",
                objectMapper
        );
        return http
                .securityMatcher("/api/v1/internal/auth/otlp", "/api/v1/internal/auth/otlp/**")
                .csrf(csrf -> csrf.disable())
                .sessionManagement(sm -> sm.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth.anyRequest().hasRole("INTERNAL_ENVOY"))
                .addFilterBefore(internalIpLimiter, UsernamePasswordAuthenticationFilter.class)
                .addFilterAfter(secretFilter, UnauthenticatedIpRateLimitFilter.class)
                .build();
    }

    @Bean
    @Order(0)
    public SecurityFilterChain internalOpampAuthFilterChain(
            HttpSecurity http,
            InternalServiceAuthProperties internalAuthProps,
            @Value("${apm.ratelimit.internal-auth-rpm:6000}") long internalRpm,
            @Value("${apm.ratelimit.unauthenticated-max-entries:10000}") long maxEntries,
            @Value("${apm.ratelimit.unauthenticated-ttl-minutes:10}") long ttlMinutes,
            @Value("${apm.ratelimit.trusted-proxies:}") String trustedProxiesRaw,
            ObjectMapper objectMapper) throws Exception {
        Set<String> trusted = parseTrustedProxies(trustedProxiesRaw);
        UnauthenticatedIpRateLimitFilter internalIpLimiter = new UnauthenticatedIpRateLimitFilter(
                internalRpm, maxEntries, Duration.ofMinutes(ttlMinutes), trusted, objectMapper);
        InternalSharedSecretFilter secretFilter = new InternalSharedSecretFilter(
                INTERNAL_OTLP_SECRET_HEADER,
                false,
                internalAuthProps::getOtlpAuthSecret,
                "opamp-server-internal",
                "ROLE_INTERNAL_OPAMP",
                objectMapper
        );
        return http
                .securityMatcher("/api/v1/internal/opamp/**")
                .csrf(csrf -> csrf.disable())
                .sessionManagement(sm -> sm.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth.anyRequest().hasRole("INTERNAL_OPAMP"))
                .addFilterBefore(internalIpLimiter, UsernamePasswordAuthenticationFilter.class)
                .addFilterAfter(secretFilter, UnauthenticatedIpRateLimitFilter.class)
                .build();
    }

    @Bean
    @Order(1)
    public SecurityFilterChain alertmanagerSinkFilterChain(
            HttpSecurity http,
            InternalServiceAuthProperties internalAuthProps,
            @Value("${apm.ratelimit.alertmanager-rpm:300}") long alertmanagerRpm,
            @Value("${apm.ratelimit.unauthenticated-max-entries:10000}") long maxEntries,
            @Value("${apm.ratelimit.unauthenticated-ttl-minutes:10}") long ttlMinutes,
            @Value("${apm.ratelimit.trusted-proxies:}") String trustedProxiesRaw,
            ObjectMapper objectMapper) throws Exception {
        Set<String> trusted = parseTrustedProxies(trustedProxiesRaw);
        UnauthenticatedIpRateLimitFilter amIpLimiter = new UnauthenticatedIpRateLimitFilter(
                alertmanagerRpm, maxEntries, Duration.ofMinutes(ttlMinutes), trusted, objectMapper);
        InternalSharedSecretFilter secretFilter = new InternalSharedSecretFilter(
                ALERTMANAGER_SECRET_HEADER,
                true,
                internalAuthProps::getAlertmanagerSinkSecret,
                "alertmanager-internal",
                "ROLE_INTERNAL_ALERTMANAGER",
                objectMapper
        );
        return http
                .securityMatcher("/api/v1/alerts/internal/alertmanager-sink")
                .csrf(csrf -> csrf.disable())
                .sessionManagement(sm -> sm.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth.anyRequest().hasRole("INTERNAL_ALERTMANAGER"))
                .addFilterBefore(amIpLimiter, UsernamePasswordAuthenticationFilter.class)
                .addFilterAfter(secretFilter, UnauthenticatedIpRateLimitFilter.class)
                .build();
    }

    @Bean
    @Order(2)
    public SecurityFilterChain agentSecurityFilterChain(
            HttpSecurity http,
            ApiKeyService apiKeyService,
            UnauthenticatedIpRateLimitFilter ipRateLimitFilter,
            Bucket4jRateLimitFilter rateLimitFilter,
            CorsConfigurationSource rumCorsConfigurationSource,
            ObjectMapper objectMapper) throws Exception {
        return http
                .securityMatcher("/api/v1/agents/**", "/api/v1/rum/ingest")
                .cors(cors -> cors.configurationSource(rumCorsConfigurationSource))
                .csrf(csrf -> csrf.disable())
                .sessionManagement(sm -> sm.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth.anyRequest().hasRole("AGENT"))
                .addFilterBefore(ipRateLimitFilter, UsernamePasswordAuthenticationFilter.class)
                .addFilterAfter(new ApiKeyAuthenticationFilter(apiKeyService, objectMapper), UnauthenticatedIpRateLimitFilter.class)
                .addFilterAfter(rateLimitFilter, ApiKeyAuthenticationFilter.class)
                .build();
    }

    @Bean
    @Order(2)
    public SecurityFilterChain scimSecurityFilterChain(
            HttpSecurity http,
            ScimTokenService scimTokenService,
            @Value("${apm.ratelimit.scim-rpm:300}") long scimRpm,
            @Value("${apm.ratelimit.unauthenticated-max-entries:10000}") long maxEntries,
            @Value("${apm.ratelimit.unauthenticated-ttl-minutes:10}") long ttlMinutes,
            @Value("${apm.ratelimit.trusted-proxies:}") String trustedProxiesRaw,
            ObjectMapper objectMapper) throws Exception {
        Set<String> trusted = parseTrustedProxies(trustedProxiesRaw);
        UnauthenticatedIpRateLimitFilter scimIpLimiter = new UnauthenticatedIpRateLimitFilter(
                scimRpm, maxEntries, Duration.ofMinutes(ttlMinutes), trusted, objectMapper);
        return http
                .securityMatcher("/scim/v2/**")
                .csrf(csrf -> csrf.disable())
                .sessionManagement(sm -> sm.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth.anyRequest().hasRole("SCIM_PROVISIONER"))
                .addFilterBefore(scimIpLimiter, UsernamePasswordAuthenticationFilter.class)
                .addFilterAfter(new ScimTokenAuthenticationFilter(scimTokenService, objectMapper), UnauthenticatedIpRateLimitFilter.class)
                .build();
    }

    @Bean
    @Order(3)
    public SecurityFilterChain adminSecurityFilterChain(
            HttpSecurity http,
            InternalServiceAuthProperties internalAuthProps,
            UserRepository userRepository,
            OidcProperties oidcProperties,
            PulseTraceOidcUserService oidcUserService,
            PulseTraceRelyingPartyRegistrationRepository samlRegistrationRepo,
            PulseTraceSamlAuthenticationService samlAuthService,
            ObjectProvider<ClientRegistrationRepository> clientRegistrationRepoProvider,
            ObjectMapper objectMapper) throws Exception {
        CsrfTokenRequestAttributeHandler requestHandler = new CsrfTokenRequestAttributeHandler();
        requestHandler.setCsrfRequestAttributeName(null);

        jakarta.servlet.Filter metricsScraperFilter = (req, res, chain) -> {
            jakarta.servlet.http.HttpServletRequest httpReq = (jakarta.servlet.http.HttpServletRequest) req;
            if ("/actuator/prometheus".equals(httpReq.getRequestURI())) {
                String expected = internalAuthProps.getMetricsScrapeSecret();
                String supplied = httpReq.getHeader(METRICS_SCRAPE_SECRET_HEADER);
                if ((supplied == null || supplied.isBlank())) {
                    String authHeader = httpReq.getHeader("Authorization");
                    if (authHeader != null && authHeader.regionMatches(true, 0, "Bearer ", 0, 7)) {
                        supplied = authHeader.substring(7).trim();
                    }
                }
                if (expected != null && !expected.isBlank() && supplied != null && !supplied.isBlank()
                        && java.security.MessageDigest.isEqual(
                                expected.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                                supplied.trim().getBytes(java.nio.charset.StandardCharsets.UTF_8))) {
                    var ctx = org.springframework.security.core.context.SecurityContextHolder.createEmptyContext();
                    ctx.setAuthentication(new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(
                            "metrics-scraper", null,
                            List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_METRICS_SCRAPER"))));
                    org.springframework.security.core.context.SecurityContextHolder.setContext(ctx);
                }
            }
            chain.doFilter(req, res);
        };

        SessionAndTenantFilter sessionAndTenantFilter = new SessionAndTenantFilter(userRepository, objectMapper);

        http
                .securityMatcher("/api/v1/**", "/actuator/**", "/oauth2/**", "/login/oauth2/**", "/saml2/**", "/login/saml2/**")
                .csrf(csrf -> csrf
                        .csrfTokenRepository(CookieCsrfTokenRepository.withHttpOnlyFalse())
                        .csrfTokenRequestHandler(requestHandler)
                        .ignoringRequestMatchers("/api/v1/auth/login", "/login/saml2/**"))
                .sessionManagement(sm -> sm.sessionCreationPolicy(SessionCreationPolicy.IF_REQUIRED))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(
                                "/api/v1/auth/login",
                                "/api/v1/auth/logout",
                                "/api/v1/auth/providers",
                                "/actuator/health",
                                "/oauth2/**",
                                "/login/oauth2/**",
                                "/saml2/**",
                                "/login/saml2/**"
                        ).permitAll()
                        .requestMatchers("/actuator/prometheus").hasAnyRole("ORG_ADMIN", "ADMIN", "METRICS_SCRAPER")
                        .anyRequest().hasAnyRole("ORG_ADMIN", "OPERATOR", "DEVELOPER", "VIEWER", "ADMIN"))
                .addFilterBefore(metricsScraperFilter, UsernamePasswordAuthenticationFilter.class)
                .addFilterAfter(sessionAndTenantFilter, UsernamePasswordAuthenticationFilter.class)
                .exceptionHandling(eh -> eh.authenticationEntryPoint((req, res, ex) -> {
                    res.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
                    res.setContentType(MediaType.APPLICATION_JSON_VALUE);
                    objectMapper.writeValue(res.getOutputStream(), new ApiErrorResponse(
                            Instant.now(),
                            HttpStatus.UNAUTHORIZED.value(),
                            HttpStatus.UNAUTHORIZED.getReasonPhrase(),
                            "UNAUTHORIZED",
                            "Authentication required",
                            req.getRequestURI(),
                            List.of()
                    ));
                }));

        ClientRegistrationRepository clientRegistrations = clientRegistrationRepoProvider.getIfAvailable();
        if (clientRegistrations != null) {
            DefaultOAuth2AuthorizationRequestResolver pkceResolver =
                    new DefaultOAuth2AuthorizationRequestResolver(clientRegistrations, "/oauth2/authorization");
            pkceResolver.setAuthorizationRequestCustomizer(OAuth2AuthorizationRequestCustomizers.withPkce());
            http.oauth2Login(oauth2 -> oauth2
                    .authorizationEndpoint(ae -> ae.authorizationRequestResolver(pkceResolver))
                    .userInfoEndpoint(ui -> ui.oidcUserService(oidcUserService))
                    .defaultSuccessUrl(oidcProperties.getFrontendRedirectUrl(), true)
                    .failureHandler((req, res, ex) -> {
                        String target = oidcProperties.getFrontendRedirectUrl();
                        String sep = target.contains("?") ? "&" : "?";
                        res.sendRedirect(target + sep + "authError=oidc_failed");
                    }));
        }

        http.saml2Login(saml2 -> saml2
                .relyingPartyRegistrationRepository(samlRegistrationRepo)
                .authenticationManager(new ProviderManager(samlAuthService.buildAuthenticationProvider()))
                .defaultSuccessUrl(oidcProperties.getFrontendRedirectUrl(), true)
                .failureHandler((req, res, ex) -> {
                    String target = oidcProperties.getFrontendRedirectUrl();
                    String sep = target.contains("?") ? "&" : "?";
                    res.sendRedirect(target + sep + "authError=saml_failed");
                }));
        http.saml2Metadata(Customizer.withDefaults());

        return http.build();
    }

    private static Set<String> parseTrustedProxies(String raw) {
        return Arrays.stream((raw == null ? "" : raw).split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .collect(Collectors.toSet());
    }
}
