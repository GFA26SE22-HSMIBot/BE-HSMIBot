package com.hsmibot.auth.service;

import com.hsmibot.auth.config.AuthProperties;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.stereotype.Service;
import java.time.Clock;
import java.util.UUID;

@Service
public class JwtService {
    private final JwtEncoder encoder;
    private final AuthProperties properties;
    private final Clock clock;
    public JwtService(JwtEncoder encoder, AuthProperties properties, Clock clock) {
        this.encoder = encoder; this.properties = properties; this.clock = clock;
    }
    public String issue(Long accountId) {
        var now = clock.instant();
        var claims = JwtClaimsSet.builder().issuer(properties.issuer()).subject(accountId.toString())
            .issuedAt(now).expiresAt(now.plus(properties.accessTtl()))
            .id(UUID.randomUUID().toString()).claim("token_use", "access").build();
        return encoder.encode(JwtEncoderParameters.from(
            JwsHeader.with(MacAlgorithm.HS256).type("JWT").build(), claims)).getTokenValue();
    }
}
