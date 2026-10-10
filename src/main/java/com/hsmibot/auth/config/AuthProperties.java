package com.hsmibot.auth.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import java.time.Duration;
import java.util.List;

@ConfigurationProperties("app.auth")
public record AuthProperties(String jwtSecret, String issuer, Duration accessTtl, Duration refreshTtl,
    boolean cookieSecure, String cookieSameSite, List<String> allowedOrigins) {}
