package com.hsmibot.auth;

import com.hsmibot.account.repository.AccountRepository;
import com.hsmibot.auth.controller.AuthController;
import com.hsmibot.auth.repository.RefreshTokenRepository;
import com.hsmibot.auth.service.AuthService;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.*;
import tools.jackson.databind.json.JsonMapper;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class AuthIntegrationTest {
    @org.springframework.test.context.bean.override.mockito.MockitoBean com.hsmibot.auth.service.EmailService mail;
    @Autowired MockMvc mvc;
    @Autowired JsonMapper json;
    @Autowired AccountRepository accounts;
    @Autowired RefreshTokenRepository tokens;
    @Autowired PasswordEncoder passwords;
    @Autowired JwtEncoder encoder;
    @Autowired AuthService service;
    private static final String PASSWORD = "password123";
    private String email;

    @BeforeEach void prepare() { email = UUID.randomUUID() + "@example.com"; }

    private ResultActions nativePost(String path, Object body) throws Exception {
        return mvc.perform(post(path).header("X-Client-Type", "mobile")
            .with(request -> { request.setRemoteAddr("198.51.100." + Math.floorMod(email.hashCode(), 250)); return request; })
            .contentType("application/json").content(json.writeValueAsString(body)));
    }
    private void register() throws Exception {
        nativePost("/api/auth/register", Map.of("email", email, "password", PASSWORD, "fullName", "Nguyễn An"))
            .andExpect(status().isCreated()).andExpect(jsonPath("$.data.passwordHash").doesNotExist())
            .andExpect(jsonPath("$.data.role").doesNotExist());
        // Existing session tests use verified fixtures; OTP flow has its own integration suite.
        var account = accounts.findByEmail(email).orElseThrow();
        account.setEmailVerifiedAt(Instant.now()); account.setStatus(com.hsmibot.account.entity.AccountStatus.ACTIVE); accounts.saveAndFlush(account);
    }
    private Map<String, Object> login() throws Exception {
        var result = nativePost("/api/auth/login", Map.of("email", email, "password", PASSWORD))
            .andExpect(status().isOk()).andReturn();
        return json.readValue(result.getResponse().getContentAsString(), Map.class).get("data") instanceof Map<?, ?> map
            ? (Map<String, Object>) map : Map.of();
    }
    private ResultActions refresh(String token) throws Exception {
        return nativePost("/api/auth/refresh", Map.of("refreshToken", token));
    }

    @Test void invalidClientTypeReturnsDocumentedBadRequest() throws Exception {
        mvc.perform(post("/api/auth/login").header("X-Client-Type", "invalid")
            .header("Origin", "http://localhost:3000").contentType("application/json")
            .content(json.writeValueAsString(Map.of("email", email, "password", PASSWORD))))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_CLIENT_TYPE"))
            .andExpect(jsonPath("$.fieldErrors").isEmpty());
    }

    @Test void registerNormalizesAndHashesAndRejectsDuplicate() throws Exception {
        nativePost("/api/auth/register", Map.of("email", "  " + email.toUpperCase(Locale.ROOT) + "  ",
            "password", PASSWORD, "fullName", " An ")).andExpect(status().isCreated())
            .andExpect(jsonPath("$.data.email").value(email)).andExpect(jsonPath("$.data.fullName").value("An"));
        var account = accounts.findByEmail(email).orElseThrow();
        assertThat(passwords.matches(PASSWORD, account.getPasswordHash())).isTrue();
        assertThat(account.getPasswordHash()).isNotEqualTo(PASSWORD);
        nativePost("/api/auth/register", Map.of("email", email, "password", PASSWORD, "fullName", "An"))
            .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("EMAIL_ALREADY_EXISTS"));
    }

    @Test void validationIncludesUnicodeByteLimitAndMalformedJson() throws Exception {
        nativePost("/api/auth/register", Map.of("email", "invalid", "password", "short", "fullName", ""))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.fieldErrors.email").exists())
            .andExpect(jsonPath("$.fieldErrors.password").exists());
        nativePost("/api/auth/register", Map.of("email", email, "password", "😀".repeat(19), "fullName", "An"))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.fieldErrors.password").exists());
        mvc.perform(post("/api/auth/login").header("X-Client-Type", "mobile")
            .contentType("application/json").content("{")).andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
    }

    @Test void loginAndCurrentUserRequireValidJwt() throws Exception {
        register();
        nativePost("/api/auth/login", Map.of("email", email, "password", "incorrect"))
            .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"));
        mvc.perform(get("/api/accounts/me")).andExpect(status().isUnauthorized());
        var session = login();
        String access = (String) session.get("accessToken");
        mvc.perform(get("/api/accounts/me").header("Authorization", "Bearer " + access))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.email").value(email))
            .andExpect(jsonPath("$.data.passwordHash").doesNotExist());
        mvc.perform(get("/api/accounts/me").header("Authorization", "Bearer " + access + "tampered"))
            .andExpect(status().isUnauthorized());
    }

    @Test void reuseRevokesEntireFamilyButNotOtherDevice() throws Exception {
        register();
        var first = login();
        var otherDevice = login();
        String raw = (String) first.get("refreshToken");
        var result = refresh(raw).andExpect(status().isOk()).andReturn();
        var data = (Map<String, Object>) json.readValue(result.getResponse().getContentAsString(), Map.class).get("data");
        String rotated = (String) data.get("refreshToken");
        assertThat(rotated).isNotEqualTo(raw);
        assertThat(tokens.findByTokenHash(AuthService.hash(raw)).orElseThrow().getRevokedAt()).isNotNull();
        refresh(raw).andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("REFRESH_TOKEN_REUSED"));
        refresh(rotated).andExpect(status().isUnauthorized());
        refresh((String) otherDevice.get("refreshToken")).andExpect(status().isOk());
    }

    @Test void logoutAllAndPasswordChangeRevokeEverySession() throws Exception {
        register();
        var first = login();
        var second = login();
        mvc.perform(post("/api/auth/logout-all").header("Authorization", "Bearer " + first.get("accessToken")))
            .andExpect(status().isOk());
        refresh((String) first.get("refreshToken")).andExpect(status().isUnauthorized());
        refresh((String) second.get("refreshToken")).andExpect(status().isUnauthorized());
        first = login(); second = login();
        mvc.perform(put("/api/accounts/me/password").header("Authorization", "Bearer " + first.get("accessToken"))
            .contentType("application/json").content(json.writeValueAsString(Map.of(
                "currentPassword", PASSWORD, "newPassword", "newpassword123")))).andExpect(status().isOk());
        refresh((String) first.get("refreshToken")).andExpect(status().isUnauthorized());
        refresh((String) second.get("refreshToken")).andExpect(status().isUnauthorized());
        nativePost("/api/auth/login", Map.of("email", email, "password", PASSWORD)).andExpect(status().isUnauthorized());
        nativePost("/api/auth/login", Map.of("email", email, "password", "newpassword123")).andExpect(status().isOk());
        // Access tokens remain usable until expiry, as explicitly agreed.
        mvc.perform(get("/api/accounts/me").header("Authorization", "Bearer " + first.get("accessToken")))
            .andExpect(status().isOk());
    }

    @Test void logoutIsDeviceScopedAndProfileCannotChangeEmailOrRole() throws Exception {
        register();
        var first = login(); var second = login();
        nativePost("/api/auth/logout", Map.of("refreshToken", first.get("refreshToken"))).andExpect(status().isOk());
        refresh((String) first.get("refreshToken")).andExpect(status().isUnauthorized());
        refresh((String) second.get("refreshToken")).andExpect(status().isOk());
        mvc.perform(put("/api/accounts/me").header("Authorization", "Bearer " + second.get("accessToken"))
            .contentType("application/json").content(json.writeValueAsString(Map.of(
                "fullName", "Updated", "email", "attacker@example.com", "role", "OWNER", "avatarUrl", "https://example.com/a.png"))))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.email").value(email))
            .andExpect(jsonPath("$.data.fullName").value("Updated")).andExpect(jsonPath("$.data.role").doesNotExist());
    }

    @Test void browserCookieIsHttpOnlyAndOriginCheckedAndClientBound() throws Exception {
        register();
        mvc.perform(post("/api/auth/login").header("Origin", "https://evil.example")
            .contentType("application/json").content(json.writeValueAsString(Map.of("email", email, "password", PASSWORD))))
            .andExpect(status().isForbidden());
        mvc.perform(post("/api/auth/login").contentType("application/json")
            .content(json.writeValueAsString(Map.of("email", email, "password", PASSWORD))))
            .andExpect(status().isForbidden());
        var result = mvc.perform(post("/api/auth/login").header("Origin", "http://localhost:3000")
            .contentType("application/json").content(json.writeValueAsString(Map.of("email", email, "password", PASSWORD))))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.refreshToken").isEmpty())
            .andExpect(header().string("Cache-Control", "no-store")).andReturn();
        var cookie = result.getResponse().getCookie(AuthController.COOKIE);
        assertThat(cookie).isNotNull();
        assertThat(cookie.isHttpOnly()).isTrue();
        assertThat(cookie.getPath()).isEqualTo("/api/auth");
        refresh(cookie.getValue()).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/auth/refresh").header("Origin", "http://localhost:3000").cookie(cookie))
            .andExpect(status().isOk());
        mvc.perform(post("/api/auth/refresh").cookie(cookie)).andExpect(status().isForbidden());
        mvc.perform(post("/api/auth/refresh").header("X-Client-Type", "mobile").cookie(cookie)
            .contentType("application/json").content(json.writeValueAsString(Map.of("refreshToken", cookie.getValue()))))
            .andExpect(status().isForbidden());
    }

    @Test void expiredRefreshAndSuspendedAccountAreRejected() throws Exception {
        register();
        var session = login();
        var token = tokens.findByTokenHash(AuthService.hash((String) session.get("refreshToken"))).orElseThrow();
        token.setCreatedAt(Instant.now().minusSeconds(120));
        token.setExpiresAt(Instant.now().minusSeconds(60)); tokens.saveAndFlush(token);
        refresh((String) session.get("refreshToken")).andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value("INVALID_REFRESH_TOKEN"));
        var account = accounts.findByEmail(email).orElseThrow();
        account.setStatus(com.hsmibot.account.entity.AccountStatus.INACTIVE); accounts.saveAndFlush(account);
        nativePost("/api/auth/login", Map.of("email", email, "password", PASSWORD)).andExpect(status().isForbidden());
        mvc.perform(get("/api/accounts/me").header("Authorization", "Bearer " + session.get("accessToken")))
            .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("ACCOUNT_INACTIVE"));
    }

    @Test void expiredAndWrongIssuerJwtAreRejectedAndClaimsNeverGrantHouseRole() throws Exception {
        register();
        Long id = accounts.findByEmail(email).orElseThrow().getAccountId();
        for (String issuer : List.of("hsmibot", "wrong-issuer")) {
            var now = Instant.now();
            var claims = JwtClaimsSet.builder().subject(id.toString()).issuer(issuer)
                .issuedAt(now.minusSeconds(120)).expiresAt(
                    "hsmibot".equals(issuer) ? now.minusSeconds(60) : now.plusSeconds(60))
                .claim("token_use", "access").build();
            String token = encoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims)).getTokenValue();
            mvc.perform(get("/api/accounts/me").header("Authorization", "Bearer " + token)).andExpect(status().isUnauthorized());
        }
        mvc.perform(post("/api/auth/logout-all")).andExpect(status().isUnauthorized());
    }

    @Test void simultaneousRefreshCannotCreateTwoUsableSuccessors() throws Exception {
        register();
        String raw = (String) login().get("refreshToken");
        var gate = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            Callable<Object> task = () -> {
                gate.await();
                try { return service.refresh(raw, "MOBILE"); }
                catch (com.hsmibot.auth.service.TokenReuseException e) { return e; }
            };
            var first = executor.submit(task);
            var second = executor.submit(task);
            gate.countDown();
            var results = List.of(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS));
            assertThat(results.stream().filter(AuthService.Tokens.class::isInstance).count()).isEqualTo(1);
            assertThat(results.stream().filter(com.hsmibot.auth.service.TokenReuseException.class::isInstance).count()).isEqualTo(1);
            var winner = (AuthService.Tokens) results.stream().filter(AuthService.Tokens.class::isInstance).findFirst().orElseThrow();
            refresh(winner.refreshToken()).andExpect(status().isUnauthorized());
        }
    }
}
