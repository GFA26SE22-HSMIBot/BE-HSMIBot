package com.hsmibot.auth.service;

import com.hsmibot.auth.config.IdentityProperties;
import com.hsmibot.common.api.ApiException;
import com.nimbusds.jose.*;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.*;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.*;
import org.junit.jupiter.api.*;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;
import java.time.*;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class GoogleTokenVerifierTest {
    private static RSAKey key;
    private static final Instant NOW = Instant.parse("2026-10-10T00:00:00Z");
    private GoogleTokenVerifier verifier;
    private MockRestServiceServer server;
    @BeforeAll static void key() throws Exception { key = new RSAKeyGenerator(2048).keyID("test-key").generate(); }
    @BeforeEach void setup() {
        var rest = new RestTemplate(); server = MockRestServiceServer.bindTo(rest).build();
        server.expect(requestTo("https://www.googleapis.com/oauth2/v3/certs"))
            .andRespond(withSuccess(new JWKSet(key.toPublicJWK()).toString(), MediaType.APPLICATION_JSON));
        verifier = new GoogleTokenVerifier(new IdentityProperties(List.of("web-client", "mobile-client"), "", Duration.ofMinutes(10), Duration.ofSeconds(60), ""),
            Clock.fixed(NOW, ZoneOffset.UTC), rest);
    }
    private String token(String audience, String issuer, Instant expiry, boolean verified, RSAKey signingKey) throws Exception {
        var claims = new JWTClaimsSet.Builder().subject("google-sub").issuer(issuer).audience(audience)
            .issueTime(Date.from(NOW.minusSeconds(10))).expirationTime(Date.from(expiry))
            .claim("email", "User@Example.com").claim("email_verified", verified)
            .claim("name", "Google Name").claim("picture", "https://example.com/photo.png").build();
        var jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID("test-key").build(), claims);
        jwt.sign(new RSASSASigner(signingKey)); return jwt.serialize();
    }
    @Test void verifiesSignatureAndSupportsConfiguredWebAndMobileAudiences() throws Exception {
        for (String audience : List.of("web-client", "mobile-client")) {
            var identity = verifier.verify(token(audience, "https://accounts.google.com", NOW.plusSeconds(300), true, key));
            assertThat(identity.subject()).isEqualTo("google-sub");
            assertThat(identity.email()).isEqualTo("user@example.com");
        }
        server.verify();
    }
    @Test void rejectsWrongAudienceWrongIssuerExpiryAndUnverifiedEmail() throws Exception {
        for (String invalid : List.of(
            token("attacker-client", "https://accounts.google.com", NOW.plusSeconds(300), true, key),
            token("web-client", "https://evil.example", NOW.plusSeconds(300), true, key),
            token("web-client", "https://accounts.google.com", NOW.minusSeconds(60), true, key),
            token("web-client", "https://accounts.google.com", NOW.plusSeconds(300), false, key))) {
            assertThatThrownBy(() -> verifier.verify(invalid)).isInstanceOfSatisfying(ApiException.class,
                error -> assertThat(error.code()).isEqualTo("INVALID_GOOGLE_TOKEN"));
        }
    }
    @Test void rejectsForgedSignature() throws Exception {
        String forged = token("web-client", "https://accounts.google.com", NOW.plusSeconds(300), true,
            new RSAKeyGenerator(2048).keyID("test-key").generate());
        assertThatThrownBy(() -> verifier.verify(forged)).isInstanceOfSatisfying(ApiException.class,
            error -> assertThat(error.code()).isEqualTo("INVALID_GOOGLE_TOKEN"));
    }
    @Test void providerNetworkFailureIsServiceUnavailable() throws Exception {
        server.reset();
        server.expect(requestTo("https://www.googleapis.com/oauth2/v3/certs"))
            .andRespond(withException(new java.io.IOException("Simulated transport failure")));
        String valid = token("web-client", "https://accounts.google.com", NOW.plusSeconds(300), true, key);
        assertThatThrownBy(() -> verifier.verify(valid)).isInstanceOfSatisfying(ApiException.class,
            error -> assertThat(error.code()).isEqualTo("GOOGLE_SERVICE_UNAVAILABLE"));
    }
    @Test void malformedTokenIsRejectedWithoutNetwork() {
        server.reset();
        assertThatThrownBy(() -> verifier.verify("not-a-jwt")).isInstanceOfSatisfying(ApiException.class,
            error -> assertThat(error.code()).isEqualTo("INVALID_GOOGLE_TOKEN"));
    }
}
