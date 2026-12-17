package com.hsmibot.auth.config;

import com.hsmibot.common.api.ApiError;
import com.nimbusds.jose.jwk.source.ImmutableSecret;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.*;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.core.*;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.cors.*;
import org.springframework.web.filter.CorsFilter;
import org.springframework.http.server.ServerHttpResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import tools.jackson.databind.json.JsonMapper;
import javax.crypto.spec.SecretKeySpec;
import java.time.*;
import java.util.*;

@Configuration
@EnableConfigurationProperties({AuthProperties.class, IdentityProperties.class})
public class SecurityConfig {
    @Bean Clock clock() { return Clock.systemUTC(); }
    @Bean PasswordEncoder passwordEncoder() { return new BCryptPasswordEncoder(12); }

    private SecretKeySpec key(AuthProperties properties) {
        String encodedSecret = properties.jwtSecret();
        if (encodedSecret == null || encodedSecret.isBlank() || encodedSecret.contains("${")) {
            throw new IllegalArgumentException("JWT_SECRET must be set to a base64-encoded secret; do not use an unresolved ${...} placeholder.");
        }
        final byte[] key;
        try {
            key = Base64.getDecoder().decode(encodedSecret);
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("JWT_SECRET must contain only valid Base64 characters and must not include quotes, '$', or a placeholder.", ex);
        }
        if (key.length < 32) throw new IllegalArgumentException("JWT_SECRET must contain at least 32 random bytes (base64).");
        if (properties.accessTtl() == null || properties.accessTtl().isNegative() || properties.accessTtl().isZero()
            || properties.refreshTtl() == null || properties.refreshTtl().compareTo(properties.accessTtl()) <= 0)
            throw new IllegalArgumentException("Invalid token lifetimes.");
        if (!Set.of("Lax", "Strict", "None").contains(properties.cookieSameSite())
            || ("None".equals(properties.cookieSameSite()) && !properties.cookieSecure()))
            throw new IllegalArgumentException("Invalid SameSite/secure cookie configuration.");
        return new SecretKeySpec(key, "HmacSHA256");
    }
    @Bean JwtEncoder jwtEncoder(AuthProperties properties) {
        return new NimbusJwtEncoder(new ImmutableSecret<>(key(properties)));
    }
    @Bean JwtDecoder jwtDecoder(AuthProperties properties) {
        var decoder = NimbusJwtDecoder.withSecretKey(key(properties)).macAlgorithm(MacAlgorithm.HS256).build();
        OAuth2TokenValidator<Jwt> claims = token -> {
            boolean valid;
            try {
                valid = Long.parseLong(token.getSubject()) > 0 && token.getExpiresAt() != null
                    && token.getIssuedAt() != null && "access".equals(token.getClaimAsString("token_use"));
            } catch (RuntimeException e) { valid = false; }
            return valid ? OAuth2TokenValidatorResult.success()
                : OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token"));
        };
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
            new JwtTimestampValidator(Duration.ZERO), new JwtIssuerValidator(properties.issuer()), claims));
        return decoder;
    }
    @Bean CorsConfigurationSource cors(AuthProperties properties) {
        var cors = new CorsConfiguration();
        cors.setAllowedOrigins(properties.allowedOrigins());
        cors.setAllowedMethods(List.of("GET", "POST", "PUT", "DELETE", "OPTIONS"));
        cors.setAllowedHeaders(List.of("Authorization", "Content-Type", "X-Client-Type", "X-Robot-Gateway-Key", "X-Gateway-Ack-Type", "If-None-Match", "Range", "If-Range"));
        cors.setExposedHeaders(List.of("ETag", "Accept-Ranges", "Content-Range"));
        cors.setAllowCredentials(true);
        cors.setMaxAge(3600L);
        var source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/api/**", cors);
        return source;
    }
    @Bean @org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication(type=org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication.Type.SERVLET)
    SecurityFilterChain security(HttpSecurity http, AuthProperties properties, JsonMapper json,
        com.hsmibot.account.repository.AccountRepository accounts) throws Exception {
        var converter = new JwtAuthenticationConverter();
        // System role is checked against the database. Never turn JWT claims into House authorities.
        converter.setJwtGrantedAuthoritiesConverter(jwt -> List.of());
        http.cors(cors -> {}).csrf(csrf -> csrf.disable())
            .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .requestCache(cache -> cache.disable())
            .authorizeHttpRequests(auth -> auth
                .requestMatchers(HttpMethod.GET, "/actuator/health/readiness").permitAll()
                .requestMatchers("/ws", "/ws/**").permitAll()
                .requestMatchers(HttpMethod.GET, "/swagger-ui.html", "/swagger-ui/**",
                    "/v3/api-docs", "/v3/api-docs/**", "/v3/api-docs.yaml").permitAll()
                .requestMatchers(HttpMethod.POST, "/api/auth/register", "/api/auth/login",
                    "/api/auth/refresh", "/api/auth/logout", "/api/auth/google", "/api/auth/email/otp/request", "/api/auth/email/verify",
                "/api/auth/email/password/request", "/api/auth/email/password/reset").permitAll()
                .requestMatchers("/api/gateway/**").permitAll()
                .requestMatchers(HttpMethod.GET, "/api/accounts/avatars/*").permitAll()
                .requestMatchers("/api/accounts/me", "/api/accounts/me/avatar", "/api/accounts/me/password", "/api/auth/logout-all", "/api/accounts/me/identities/google").authenticated()
                .requestMatchers("/api/alerts", "/api/alerts/**", "/api/notifications", "/api/media/**", "/api/mission-events/**").authenticated()
                .requestMatchers("/api/admin/**", "/api/auth/reauthenticate", "/api/workflow-library", "/api/workflow-library/**").authenticated()
                .requestMatchers("/api/houses", "/api/houses/**").authenticated()
                // live-recognition + visitors are under /api/houses/** (JWT); gateway worker uses /api/gateway/**
                .requestMatchers("/api/workflows/*/runs", "/api/workflow-runs/**").authenticated()
                .requestMatchers("/api/maps/**").authenticated()
                .requestMatchers("/api/missions/**").authenticated()
                .requestMatchers(HttpMethod.GET, "/api/step-types", "/api/step-types/**").authenticated()
                .requestMatchers(HttpMethod.GET, "/api/workflow-capabilities").authenticated()
                .requestMatchers(HttpMethod.GET, "/api/robots/*/status", "/api/robots/*/camera/stream", "/api/robots/*/camera/status").authenticated()
                .anyRequest().denyAll())
            .oauth2ResourceServer(resource -> resource.jwt(jwt -> jwt.jwtAuthenticationConverter(converter))
                .authenticationEntryPoint((request, response, e) -> {
                    response.setStatus(401);
                    response.setHeader("WWW-Authenticate", "Bearer");
                    response.setContentType("application/json;charset=UTF-8");
                    response.getWriter().write(json.writeValueAsString(new ApiError("UNAUTHORIZED", "Vui lòng đăng nhập lại.")));
                }))
            .exceptionHandling(errors -> errors
                .authenticationEntryPoint((request, response, e) -> {
                    response.setStatus(401);
                    response.setContentType("application/json;charset=UTF-8");
                    response.getWriter().write(json.writeValueAsString(new ApiError("UNAUTHORIZED", "Vui lòng đăng nhập lại.")));
                })
                .accessDeniedHandler((request, response, e) -> {
                    response.setStatus(403);
                    response.setContentType("application/json;charset=UTF-8");
                    response.getWriter().write(json.writeValueAsString(new ApiError("FORBIDDEN", "Bạn không có quyền truy cập.")));
                }))
            .addFilterBefore(new BrowserAuthFilter(properties, json), BearerTokenAuthenticationFilter.class)
            .addFilterAfter(new AccountEligibilityFilter(accounts, json), BearerTokenAuthenticationFilter.class)
            .headers(headers -> headers.cacheControl(cache -> {})
                .withObjectPostProcessor(new org.springframework.security.config.ObjectPostProcessor<org.springframework.security.web.header.HeaderWriterFilter>() {
                    @Override
                    public <O extends org.springframework.security.web.header.HeaderWriterFilter> O postProcess(O filter) {
                        // Write security headers on the servlet request thread before async StreamingResponseBody touches Tomcat MimeHeaders.
                        filter.setShouldWriteHeadersEagerly(true);
                        return filter;
                    }
                }));
        return http.build();
    }

    @Bean CorsFilter corsFilter(@org.springframework.beans.factory.annotation.Qualifier("cors") CorsConfigurationSource source, JsonMapper json) {
        var filter = new CorsFilter(source);
        filter.setCorsProcessor(new DefaultCorsProcessor() {
            @Override
            protected void rejectRequest(ServerHttpResponse response) throws IOException {
                response.setStatusCode(org.springframework.http.HttpStatus.FORBIDDEN);
                response.getHeaders().setContentType(org.springframework.http.MediaType.APPLICATION_JSON);
                response.getBody().write(json.writeValueAsString(
                    new ApiError("ORIGIN_REJECTED", "Nguồn yêu cầu không được phép.")).getBytes(StandardCharsets.UTF_8));
                response.flush();
            }
        });
        return filter;
    }

    // Use the same CorsFilter inside Spring Security only, not as a second servlet filter.
    @Bean org.springframework.boot.web.servlet.FilterRegistrationBean<CorsFilter> corsRegistration(CorsFilter filter) {
        var registration = new org.springframework.boot.web.servlet.FilterRegistrationBean<>(filter);
        registration.setEnabled(false);
        return registration;
    }
}
