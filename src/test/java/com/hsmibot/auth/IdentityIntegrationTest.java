package com.hsmibot.auth;

import com.hsmibot.account.repository.AccountRepository;
import com.hsmibot.account.entity.AccountStatus;
import com.hsmibot.auth.repository.*;
import com.hsmibot.auth.service.*;
import com.hsmibot.common.api.ApiException;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.*;
import tools.jackson.databind.json.JsonMapper;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest @AutoConfigureMockMvc @ActiveProfiles("test")
class IdentityIntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired JsonMapper json;
    @Autowired AccountRepository accounts;
    @Autowired EmailVerificationRepository verifications;
    @Autowired AccountIdentityRepository identities;
    @Autowired AuthService auth;
    @Autowired JwtService jwt;
    @Autowired EmailVerificationService verification;
    @MockitoBean EmailService mail;
    @MockitoBean GoogleTokenVerifier google;
    private final Map<String, String> delivered = new ConcurrentHashMap<>();
    private static final AtomicInteger ips = new AtomicInteger();
    private String email;
    private String ip;
    private String subject;

    @BeforeEach void setup() {
        email = UUID.randomUUID() + "@example.com"; subject = UUID.randomUUID().toString();
        ip = "203.0.113." + ips.incrementAndGet();
        doAnswer(call -> { delivered.put(call.getArgument(0), call.getArgument(1)); return null; })
            .when(mail).sendOtp(anyString(), anyString());
        when(google.verify("google-token")).thenReturn(new GoogleTokenVerifier.Identity(subject, email, "Google User", null));
    }
    private ResultActions postNative(String path, Object body) throws Exception {
        return mvc.perform(post(path).header("X-Client-Type", "mobile")
            .with(request -> { request.setRemoteAddr(ip); return request; })
            .contentType("application/json").content(json.writeValueAsString(body)));
    }
    private void register() throws Exception {
        postNative("/api/auth/register", Map.of("email", email, "password", "password123", "fullName", "An"))
            .andExpect(status().isCreated()).andExpect(jsonPath("$.data.emailVerified").value(false))
            .andExpect(jsonPath("$.data.status").value("PENDING_VERIFICATION"));
    }
    private void verifyEmail() throws Exception {
        postNative("/api/auth/email/verify", Map.of("email", email, "otp", delivered.get(email)))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.accessToken").doesNotExist());
    }
    private String access() throws Exception {
        var response = postNative("/api/auth/login", Map.of("email", email, "password", "password123"))
            .andExpect(status().isOk()).andReturn().getResponse();
        return json.readTree(response.getContentAsString()).path("data").path("accessToken").asText();
    }
    private ResultActions link(String access, String password) throws Exception {
        return mvc.perform(post("/api/accounts/me/identities/google").header("X-Client-Type", "mobile")
            .header("Authorization", "Bearer " + access).with(request -> { request.setRemoteAddr(ip); return request; })
            .contentType("application/json").content(json.writeValueAsString(Map.of("idToken", "google-token", "currentPassword", password))));
    }

    @Test void emailMustBeVerifiedBeforeLoginAndLegacyJwtCannotBypass() throws Exception {
        register();
        var account = accounts.findByEmail(email).orElseThrow();
        assertThat(account.getEmailVerifiedAt()).isNull();
        assertThat(account.getStatus()).isEqualTo(AccountStatus.PENDING_VERIFICATION);
        var stored = verifications.findById(account.getAccountId()).orElseThrow();
        assertThat(delivered.get(email)).matches("[0-9]{6}");
        assertThat(stored.getOtpHash()).hasSize(64).isNotEqualTo(delivered.get(email));
        postNative("/api/auth/login", Map.of("email", email, "password", "wrongpass"))
            .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"));
        postNative("/api/auth/login", Map.of("email", email, "password", "password123"))
            .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("EMAIL_NOT_VERIFIED"));
        mvc.perform(get("/api/accounts/me").header("Authorization", "Bearer " + jwt.issue(account.getAccountId())))
            .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("EMAIL_NOT_VERIFIED"));
        verifyEmail();
        assertThat(accounts.findByEmail(email).orElseThrow().getStatus()).isEqualTo(AccountStatus.ACTIVE);
        assertThat(access()).isNotBlank();
        postNative("/api/auth/email/verify", Map.of("email", email, "otp", delivered.get(email)))
            .andExpect(status().isBadRequest());
    }

    @Test void failedAttemptsCommitAndResendCannotResetHourlyBudget() throws Exception {
        register();
        String wrong = "000000".equals(delivered.get(email)) ? "000001" : "000000";
        for (int i = 0; i < 5; i++) postNative("/api/auth/email/verify", Map.of("email", email, "otp", wrong)).andExpect(status().isBadRequest());
        Long id = accounts.findByEmail(email).orElseThrow().getAccountId();
        assertThat(verifications.findById(id).orElseThrow().getFailedAttempts()).isEqualTo(5);
        postNative("/api/auth/email/verify", Map.of("email", email, "otp", delivered.get(email))).andExpect(status().isBadRequest());
        var stored = verifications.findById(id).orElseThrow(); stored.setLastSentAt(Instant.now().minusSeconds(61)); verifications.saveAndFlush(stored);
        postNative("/api/auth/email/otp/request", Map.of("email", email)).andExpect(status().isAccepted());
        wrong = "000000".equals(delivered.get(email)) ? "000001" : "000000";
        for (int i = 0; i < 4; i++) postNative("/api/auth/email/verify", Map.of("email", email, "otp", wrong)).andExpect(status().isBadRequest());
        postNative("/api/auth/email/verify", Map.of("email", email, "otp", delivered.get(email)))
            .andExpect(status().isTooManyRequests()).andExpect(jsonPath("$.code").value("OTP_RATE_LIMITED"));
    }

    @Test void expiredOtpAndReplacementInvalidateOldCode() throws Exception {
        register();
        Long id = accounts.findByEmail(email).orElseThrow().getAccountId();
        var stored = verifications.findById(id).orElseThrow(); stored.setExpiresAt(Instant.now().minusSeconds(1));
        stored.setLastSentAt(Instant.now().minusSeconds(61)); verifications.saveAndFlush(stored);
        postNative("/api/auth/email/verify", Map.of("email", email, "otp", delivered.get(email))).andExpect(status().isBadRequest());
        String previousOtp = delivered.get(email);
        postNative("/api/auth/email/otp/request", Map.of("email", email)).andExpect(status().isAccepted());
        // Fresh expiry/counter, one active challenge per Account.
        assertThat(verifications.findById(id).orElseThrow().getExpiresAt()).isAfter(Instant.now());
        assertThat(verifications.findById(id).orElseThrow().getFailedAttempts()).isZero();
        postNative("/api/auth/email/verify", Map.of("email", email, "otp", previousOtp)).andExpect(status().isBadRequest());
        verifyEmail();
    }

    @Test void requestsAreGenericCooldownDoesNotSendAndLimitPersists() throws Exception {
        register();
        for (int i = 0; i < 4; i++) postNative("/api/auth/email/otp/request", Map.of("email", email)).andExpect(status().isAccepted());
        verify(mail, times(1)).sendOtp(eq(email), anyString());
        postNative("/api/auth/email/otp/request", Map.of("email", email)).andExpect(status().isTooManyRequests());
        postNative("/api/auth/email/otp/request", Map.of("email", "missing-" + email))
            .andExpect(status().isAccepted()).andExpect(jsonPath("$.data.message").value("Nếu tài khoản đủ điều kiện, mã xác minh sẽ được gửi đến email."));
        assertThat(accounts.findByEmail("missing-" + email)).isEmpty();
    }

    @Test void smtpFailureKeepsPendingAccountAndAllowsResend() throws Exception {
        doThrow(new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "EMAIL_SERVICE_UNAVAILABLE", "Chưa thể gửi email."))
            .when(mail).sendOtp(eq(email), anyString());
        postNative("/api/auth/register", Map.of("email", email, "password", "password123", "fullName", "An"))
            .andExpect(status().isServiceUnavailable());
        var account = accounts.findByEmail(email).orElseThrow(); assertThat(account.getEmailVerifiedAt()).isNull();
        assertThat(verifications.findById(account.getAccountId())).isPresent();
        var stored = verifications.findById(account.getAccountId()).orElseThrow();
        stored.setLastSentAt(Instant.now().minusSeconds(61)); verifications.saveAndFlush(stored);
        doAnswer(call -> { delivered.put(call.getArgument(0), call.getArgument(1)); return null; }).when(mail).sendOtp(eq(email), anyString());
        postNative("/api/auth/email/otp/request", Map.of("email", email)).andExpect(status().isAccepted());
        verifyEmail();
    }

    @Test void newGoogleAccountIsActiveWithoutOtpHasNoPasswordAndUsesNativeTokens() throws Exception {
        var result = postNative("/api/auth/google", Map.of("idToken", "google-token"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.refreshToken").isNotEmpty())
            .andExpect(jsonPath("$.data.account.status").value("ACTIVE"))
            .andExpect(jsonPath("$.data.account.emailVerified").value(true))
            .andExpect(jsonPath("$.data.account.hasPassword").value(false)).andExpect(header().doesNotExist("Set-Cookie")).andReturn();
        var account = accounts.findByEmail(email).orElseThrow(); assertThat(account.getPasswordHash()).isNull();
        assertThat(account.getEmailVerifiedAt()).isNotNull();
        assertThat(verifications.findById(account.getAccountId())).isEmpty();
        verify(mail, never()).sendOtp(anyString(), anyString());
        assertThat(identities.findByProviderAndProviderSubject("GOOGLE", subject)).isPresent();
        postNative("/api/auth/google", Map.of("idToken", "google-token")).andExpect(status().isOk());
        String access = json.readTree(result.getResponse().getContentAsString()).path("data").path("accessToken").asText();
        postNative("/api/auth/login", Map.of("email", email, "password", "password123")).andExpect(status().isUnauthorized());
        mvc.perform(put("/api/accounts/me/password").header("Authorization", "Bearer " + access)
            .contentType("application/json").content("{\"currentPassword\":\"password123\",\"newPassword\":\"newpassword123\"}"))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("PASSWORD_NOT_SET"));
    }

    @Test void matchingEmailNeverAutoLinksAndLinkRequiresReauthentication() throws Exception {
        register(); verifyEmail();
        postNative("/api/auth/google", Map.of("idToken", "google-token"))
            .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("GOOGLE_LINK_REQUIRED"));
        assertThat(identities.findByProviderAndProviderSubject("GOOGLE", subject)).isEmpty();
        String access = access();
        link(access, "incorrect").andExpect(status().isUnauthorized());
        link(access, "password123").andExpect(status().isOk());
        link(access, "password123").andExpect(status().isOk());
        postNative("/api/auth/google", Map.of("idToken", "google-token")).andExpect(status().isOk());
        when(google.verify("google-token")).thenReturn(new GoogleTokenVerifier.Identity("different-sub", email, "Name", null));
        link(access, "password123").andExpect(status().isConflict());
    }

    @Test void mismatchingEmailAndRepeatedWrongPasswordsAreRejected() throws Exception {
        register(); verifyEmail(); String access = access();
        when(google.verify("google-token")).thenReturn(new GoogleTokenVerifier.Identity(subject, "other-" + email, "Name", null));
        link(access, "password123").andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("GOOGLE_EMAIL_MISMATCH"));
        for (int i = 0; i < 4; i++) link(access, "incorrect").andExpect(status().isUnauthorized());
        link(access, "password123").andExpect(status().isTooManyRequests());
    }

    @Test void browserGoogleUsesCookieAndRejectsUntrustedClient() throws Exception {
        mvc.perform(post("/api/auth/google").header("Origin", "http://localhost:3000")
            .contentType("application/json").content("{\"idToken\":\"google-token\"}"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.refreshToken").isEmpty())
            .andExpect(cookie().httpOnly("hsmibot_refresh", true));
        mvc.perform(post("/api/auth/google").contentType("application/json").content("{\"idToken\":\"google-token\"}"))
            .andExpect(status().isForbidden());
        mvc.perform(post("/api/auth/email/verify").header("Origin", "https://evil.example")
            .contentType("application/json").content("{}"))
            .andExpect(status().isForbidden());
    }

    @Test void googleErrorsCreateNoAccountAndMalformedOtpIsValidationFailure() throws Exception {
        when(google.verify("google-token")).thenThrow(new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_GOOGLE_TOKEN", "Token không hợp lệ."));
        postNative("/api/auth/google", Map.of("idToken", "google-token")).andExpect(status().isUnauthorized());
        assertThat(accounts.findByEmail(email)).isEmpty();
        postNative("/api/auth/email/verify", Map.of("email", email, "otp", "12345"))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.fieldErrors.otp").exists());
    }

    @Test void parallelVerificationConsumesOtpExactlyOnce() throws Exception {
        register(); String otp = delivered.get(email);
        var gate = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            Callable<Boolean> task = () -> { gate.await(); try { verification.verify(email, otp, ip); return true; }
                catch (ApiException failure) { return false; } };
            var first = executor.submit(task); var second = executor.submit(task); gate.countDown();
            assertThat(List.of(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS)))
                .containsExactlyInAnyOrder(true, false);
        }
    }

    @Test void verificationIsEnforcedForExistingRefreshSessionsAndVerifiedResendIsGeneric() throws Exception {
        register(); verifyEmail();
        var account = accounts.findByEmail(email).orElseThrow();
        var session = auth.googleSession(account.getAccountId(), "MOBILE");
        postNative("/api/auth/email/otp/request", Map.of("email", email)).andExpect(status().isAccepted());
        verify(mail, times(1)).sendOtp(eq(email), anyString());
        account.setEmailVerifiedAt(null); account.setStatus(AccountStatus.PENDING_VERIFICATION); accounts.saveAndFlush(account);
        postNative("/api/auth/refresh", Map.of("refreshToken", session.refreshToken()))
            .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("EMAIL_NOT_VERIFIED"));
        mvc.perform(post("/api/auth/logout-all").header("Authorization", "Bearer " + session.accessToken()))
            .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("EMAIL_NOT_VERIFIED"));
        postNative("/api/auth/logout", Map.of("refreshToken", session.refreshToken())).andExpect(status().isOk());
    }

    @Test void googleDoesNotActivateOrLinkExistingPendingAccount() throws Exception {
        register();
        postNative("/api/auth/google", Map.of("idToken", "google-token"))
            .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("GOOGLE_LINK_REQUIRED"));
        var account = accounts.findByEmail(email).orElseThrow();
        assertThat(account.getStatus()).isEqualTo(AccountStatus.PENDING_VERIFICATION);
        assertThat(account.getEmailVerifiedAt()).isNull();
        assertThat(identities.findByProviderAndProviderSubject("GOOGLE", subject)).isEmpty();
    }

    @Test void inactiveAccountCannotVerifyOrResendAndReactivationPreservesVerification() throws Exception {
        register();
        var account = accounts.findByEmail(email).orElseThrow();
        account.deactivate(); accounts.saveAndFlush(account);
        postNative("/api/auth/email/otp/request", Map.of("email", email)).andExpect(status().isAccepted());
        verify(mail, times(1)).sendOtp(eq(email), anyString());
        postNative("/api/auth/email/verify", Map.of("email", email, "otp", delivered.get(email)))
            .andExpect(status().isBadRequest());
        postNative("/api/auth/login", Map.of("email", email, "password", "password123"))
            .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("ACCOUNT_INACTIVE"));
        account.reactivate(); accounts.saveAndFlush(account);
        assertThat(account.getStatus()).isEqualTo(AccountStatus.PENDING_VERIFICATION);
        verifyEmail();
        account = accounts.findByEmail(email).orElseThrow();
        var verifiedAt = account.getEmailVerifiedAt();
        account.deactivate(); accounts.saveAndFlush(account);
        assertThat(account.getEmailVerifiedAt()).isEqualTo(verifiedAt);
        account.reactivate(); accounts.saveAndFlush(account);
        assertThat(account.getStatus()).isEqualTo(AccountStatus.ACTIVE);
        assertThat(account.getEmailVerifiedAt()).isEqualTo(verifiedAt);
        assertThat(access()).isNotBlank();
    }

    @Test void inactiveGoogleAccountBlocksLoginRefreshAndExistingJwt() throws Exception {
        var result = postNative("/api/auth/google", Map.of("idToken", "google-token"))
            .andExpect(status().isOk()).andReturn();
        var data = json.readTree(result.getResponse().getContentAsString()).path("data");
        var account = accounts.findByEmail(email).orElseThrow();
        account.deactivate(); accounts.saveAndFlush(account);
        postNative("/api/auth/google", Map.of("idToken", "google-token"))
            .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("ACCOUNT_INACTIVE"));
        postNative("/api/auth/refresh", Map.of("refreshToken", data.path("refreshToken").asText()))
            .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("ACCOUNT_INACTIVE"));
        mvc.perform(get("/api/accounts/me").header("Authorization", "Bearer " + data.path("accessToken").asText()))
            .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("ACCOUNT_INACTIVE"));
        postNative("/api/auth/email/otp/request", Map.of("email", email)).andExpect(status().isAccepted());
        verify(mail, never()).sendOtp(anyString(), anyString());
    }

    @Test void previouslyLinkedPendingGoogleAccountStillNeedsOtpAndCannotAutoActivate() throws Exception {
        postNative("/api/auth/google", Map.of("idToken", "google-token")).andExpect(status().isOk());
        var account = accounts.findByEmail(email).orElseThrow();
        // Represents a migrated Google-only Account from the previous OTP-based implementation.
        account.setEmailVerifiedAt(null); account.setStatus(AccountStatus.PENDING_VERIFICATION);
        accounts.saveAndFlush(account);
        postNative("/api/auth/google", Map.of("idToken", "google-token"))
            .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("EMAIL_NOT_VERIFIED"));
        assertThat(accounts.findByEmail(email).orElseThrow().getStatus()).isEqualTo(AccountStatus.PENDING_VERIFICATION);
        postNative("/api/auth/email/otp/request", Map.of("email", email)).andExpect(status().isAccepted());
        verifyEmail();
        postNative("/api/auth/google", Map.of("idToken", "google-token")).andExpect(status().isOk());
    }

    @Test void recoveryRequiresVerifiedLocalAccountAndConsumesCodeOnce() throws Exception {
        var request = "/api/auth/email/password/request";
        var reset = "/api/auth/email/password/reset";
        register();
        postNative(request, Map.of("email",email)).andExpect(status().isAccepted());
        verify(mail, never()).sendResetCode(anyString(),anyString());
        verifyEmail();
        var login = postNative("/api/auth/login", Map.of("email",email,"password","password123"))
            .andExpect(status().isOk()).andReturn().getResponse();
        var refresh = json.readTree(login.getContentAsString()).path("data").path("refreshToken").asText();
        doAnswer(call -> { delivered.put(email, call.getArgument(1)); return null; })
            .when(mail).sendResetCode(anyString(),anyString());
        postNative(request, Map.of("email",email)).andExpect(status().isAccepted());
        postNative(request, Map.of("email",email)).andExpect(status().isAccepted());
        verify(mail,times(1)).sendResetCode(eq(email),anyString());
        var code = delivered.get(email);
        var wrong = code.equals("000000") ? "111111" : "000000";
        postNative(reset,Map.of("email",email,"otp",wrong,"newPassword","update1234")).andExpect(status().isBadRequest());
        var body = Map.of("email",email,"otp",code,"newPassword","update1234");
        postNative(reset,body).andExpect(status().isOk());
        postNative(reset,body).andExpect(status().isBadRequest());
        postNative("/api/auth/refresh",Map.of("refreshToken",refresh)).andExpect(status().isUnauthorized());
        postNative("/api/auth/login",Map.of("email",email,"password","update1234")).andExpect(status().isOk());
    }
}
