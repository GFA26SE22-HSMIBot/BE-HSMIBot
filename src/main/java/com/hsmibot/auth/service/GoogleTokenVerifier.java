package com.hsmibot.auth.service;

import com.hsmibot.auth.config.IdentityProperties;
import com.hsmibot.common.api.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.core.*;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import java.time.*;
import java.util.*;

@Component
public class GoogleTokenVerifier {
    public record Identity(String subject, String email, String fullName, String avatarUrl) {}
    private final IdentityProperties properties;
    private final JwtDecoder decoder;

    @org.springframework.beans.factory.annotation.Autowired
    public GoogleTokenVerifier(IdentityProperties properties, Clock clock) {
        this(properties, clock, restOperations());
    }

    private static RestTemplate restOperations() {
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(5000); factory.setReadTimeout(5000);
        return new RestTemplate(factory);
    }

    GoogleTokenVerifier(IdentityProperties properties, Clock clock, org.springframework.web.client.RestOperations rest) {
        this.properties = properties;
        var google = NimbusJwtDecoder.withJwkSetUri("https://www.googleapis.com/oauth2/v3/certs")
            .restOperations(rest).build();
        var timestamp = new JwtTimestampValidator(Duration.ofSeconds(30));
        timestamp.setClock(clock);
        google.setJwtValidator(new DelegatingOAuth2TokenValidator<>(timestamp, jwt -> {
            boolean valid = Set.of("accounts.google.com", "https://accounts.google.com").contains(jwt.getIssuer() == null ? "" : jwt.getIssuer().toString())
                && jwt.getAudience().stream().anyMatch(properties.googleClientIds()::contains)
                && jwt.getExpiresAt() != null && jwt.getIssuedAt() != null
                && !jwt.getIssuedAt().isAfter(clock.instant().plusSeconds(30));
            return valid ? OAuth2TokenValidatorResult.success()
                : OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token"));
        }));
        decoder = google;
    }

    public Identity verify(String token) {
        if (properties.googleClientIds() == null || properties.googleClientIds().stream().noneMatch(id -> !id.isBlank()))
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "GOOGLE_SERVICE_UNAVAILABLE", "Chưa cấu hình Google Client ID.");
        Jwt jwt;
        try { jwt = decoder.decode(token); }
        catch (JwtException failure) {
            // Key retrieval failures are infrastructure errors, not bad client credentials.
            Throwable cause = failure;
            while (cause != null) {
                if (cause instanceof java.io.IOException || cause instanceof org.springframework.web.client.RestClientException)
                    throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "GOOGLE_SERVICE_UNAVAILABLE", "Chưa thể kết nối dịch vụ Google.");
                cause = cause.getCause();
            }
            throw invalid();
        }
        String email = jwt.getClaimAsString("email");
        if (jwt.getSubject() == null || jwt.getSubject().isBlank() || jwt.getSubject().length() > 255
            || email == null || email.length() > 255 || !email.matches("[^\\s@]+@[^\\s@]+\\.[^\\s@]+")
            || !Boolean.TRUE.equals(jwt.getClaimAsBoolean("email_verified"))) throw invalid();
        email = email.strip().toLowerCase(Locale.ROOT);
        String name = jwt.getClaimAsString("name");
        if (name == null || name.isBlank()) name = email.substring(0, email.indexOf('@'));
        name = name.strip();
        if (name.length() > 255) name = name.substring(0, 255);
        String picture = jwt.getClaimAsString("picture");
        if (picture != null && (picture.length() > 255 || !picture.matches("https?://[^\\s]+"))) picture = null;
        return new Identity(jwt.getSubject(), email, name, picture);
    }

    private static ApiException invalid() {
        return new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_GOOGLE_TOKEN", "Thông tin đăng nhập Google không hợp lệ hoặc đã hết hạn.");
    }
}
