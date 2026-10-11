package com.hsmibot.auth.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import java.time.Duration;
import java.util.List;

@ConfigurationProperties("app.identity")
public record IdentityProperties(List<String> googleClientIds, String otpSecret, Duration otpTtl,
    Duration resendCooldown, String mailFrom) {}
