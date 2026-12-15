package com.hsmibot.functional;

import com.hsmibot.account.entity.Account;
import com.hsmibot.account.entity.AccountStatus;
import com.hsmibot.account.entity.SystemRole;
import com.hsmibot.auth.controller.AuthController;
import com.hsmibot.auth.service.GoogleTokenVerifier;
import com.hsmibot.common.api.ApiException;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class Fr32AuthFunctionalTest extends BaseFunctionalTest {

    private String uniqueEmail() {
        return "fr32-" + UUID.randomUUID() + "@example.com";
    }

    private void registerAccount(String email, String password, String fullName) throws Exception {
        postMobile("/api/auth/register", Map.of("email", email, "password", password, "fullName", fullName))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.status").value("PENDING_VERIFICATION"))
                .andExpect(jsonPath("$.data.emailVerified").value(false))
                .andExpect(jsonPath("$.data.passwordHash").doesNotExist());
    }

    private void verifyAccount(String email) throws Exception {
        postMobile("/api/auth/email/verify", Map.of("email", email, "otp", deliveredOtps.get(email)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.accessToken").doesNotExist());
    }

    private String loginMobileAccess(String email, String password) throws Exception {
        var res = postMobile("/api/auth/login", Map.of("email", email, "password", password))
                .andExpect(status().isOk());
        return dataNode(res).path("accessToken").asText();
    }

    @Test
    @DisplayName("TC_3_2_01 | Register Local Account | Register a new homeowner account in pending state with six-digit OTP")
    void tc_3_2_01_registerNewHomeowner() throws Exception {
        String email = uniqueEmail();
        registerAccount(email, "Password123!", "Nguyen Van An");
        assertThat(deliveredOtps.get(email)).matches("[0-9]{6}");
        var saved = accounts.findByEmail(email).orElseThrow();
        assertThat(saved.getStatus()).isEqualTo(AccountStatus.PENDING_VERIFICATION);
        assertThat(saved.getEmailVerifiedAt()).isNull();
    }

    @Test
    @DisplayName("TC_3_2_02 | Register Local Account | Reject duplicate email and enforce 8-char to 72-byte password limits")
    void tc_3_2_02_rejectDuplicateEmailAndPasswordBounds() throws Exception {
        String existing = uniqueEmail();
        registerAccount(existing, "Password123!", "Existing User");

        postMobile("/api/auth/register", Map.of("email", existing, "password", "Password123!", "fullName", "Dup"))
                .andExpect(status().isConflict());

        postMobile("/api/auth/register", Map.of("email", uniqueEmail(), "password", "short7", "fullName", "Short"))
                .andExpect(status().isBadRequest());

        String bytes73 = "a".repeat(70) + "ế"; // 70 + 3 = 73 UTF-8 bytes
        assertThat(bytes73.getBytes(StandardCharsets.UTF_8)).hasSize(73);
        postMobile("/api/auth/register", Map.of("email", uniqueEmail(), "password", bytes73, "fullName", "Long73"))
                .andExpect(status().isBadRequest());

        String bytes72 = "a".repeat(72);
        postMobile("/api/auth/register", Map.of("email", uniqueEmail(), "password", bytes72, "fullName", "Exact72"))
                .andExpect(status().isCreated());
    }

    @Test
    @DisplayName("TC_3_2_03 | Register Local Account | Normalize email casing and outer spaces when checking uniqueness")
    void tc_3_2_03_normalizeEmailOnRegister() throws Exception {
        String email = uniqueEmail();
        registerAccount(email, "Password123!", "Case Test");
        postMobile("/api/auth/register", Map.of("email", "  " + email.toUpperCase() + "  ", "password", "Password123!", "fullName", "Dup"))
                .andExpect(status().isConflict());
    }

    @Test
    @DisplayName("TC_3_2_04 | Register Local Account | Accept exact 8-character password and validate optional phone field")
    void tc_3_2_04_exactEightCharPasswordAndOptionalPhone() throws Exception {
        postMobile("/api/auth/register", Map.of("email", uniqueEmail(), "password", "12345678", "fullName", "MinPass", "phone", "0901234567"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.phone").value("0901234567"));

        postMobile("/api/auth/register", Map.of("email", uniqueEmail(), "password", "12345678", "fullName", "OverPhone", "phone", "9".repeat(31)))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("TC_3_2_05 | Register Local Account | Reject blank full name or malformed email address")
    void tc_3_2_05_rejectBlankNameAndMalformedEmail() throws Exception {
        postMobile("/api/auth/register", Map.of("email", uniqueEmail(), "password", "Password123!", "fullName", "   "))
                .andExpect(status().isBadRequest());
        postMobile("/api/auth/register", Map.of("email", "invalid-email-format", "password", "Password123!", "fullName", "Valid Name"))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("TC_3_2_06 | Register Local Account | Preserve pending account on temporary SMTP outage for resend")
    void tc_3_2_06_preservePendingAccountOnSmtpOutage() throws Exception {
        String email = uniqueEmail();
        doThrow(new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "EMAIL_SERVICE_UNAVAILABLE", "Mail unavailable"))
                .when(mail).sendOtp(eq(email), anyString());

        postMobile("/api/auth/register", Map.of("email", email, "password", "Password123!", "fullName", "Smtp Outage"))
                .andExpect(status().isServiceUnavailable());

        var account = accounts.findByEmail(email).orElseThrow();
        var challenge = verifications.findById(account.getAccountId()).orElseThrow();
        challenge.setLastSentAt(Instant.now().minusSeconds(61));
        verifications.saveAndFlush(challenge);

        doAnswer(inv -> { deliveredOtps.put(inv.getArgument(0), inv.getArgument(1)); return null; })
                .when(mail).sendOtp(eq(email), anyString());
        postMobile("/api/auth/email/otp/request", Map.of("email", email)).andExpect(status().isAccepted());
        verifyAccount(email);
    }

    @Test
    @DisplayName("TC_3_2_07 | Verify Email Address with Six-Digit Code | Activate account with six-digit code and block code reuse")
    void tc_3_2_07_verifyEmailAndBlockReuse() throws Exception {
        String email = uniqueEmail();
        registerAccount(email, "Password123!", "Verify User");
        String code = deliveredOtps.get(email);

        postMobile("/api/auth/email/verify", Map.of("email", email, "otp", code))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.accessToken").doesNotExist());

        var active = accounts.findByEmail(email).orElseThrow();
        assertThat(active.getStatus()).isEqualTo(AccountStatus.ACTIVE);
        assertThat(active.getEmailVerifiedAt()).isNotNull();

        postMobile("/api/auth/email/verify", Map.of("email", email, "otp", code))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("TC_3_2_08 | Verify Email Address with Six-Digit Code | Enforce 60s resend cooldown and 5 wrong attempt lockout")
    void tc_3_2_08_enforceResendCooldownAndFiveAttemptLockout() throws Exception {
        String email = uniqueEmail();
        registerAccount(email, "Password123!", "Lockout User");

        postMobile("/api/auth/email/otp/request", Map.of("email", email)).andExpect(status().isAccepted());
        verify(mail, times(1)).sendOtp(eq(email), anyString());

        String wrong = "000000".equals(deliveredOtps.get(email)) ? "000001" : "000000";
        for (int i = 0; i < 5; i++) {
            postMobile("/api/auth/email/verify", Map.of("email", email, "otp", wrong))
                    .andExpect(status().isBadRequest());
        }
        postMobile("/api/auth/email/verify", Map.of("email", email, "otp", deliveredOtps.get(email)))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("TC_3_2_09 | Verify Email Address with Six-Digit Code | Reject expired code after 10m and invalidate old code on resend")
    void tc_3_2_09_expiredCodeAndResendReplacement() throws Exception {
        String email = uniqueEmail();
        registerAccount(email, "Password123!", "Expiry User");
        Long id = accounts.findByEmail(email).orElseThrow().getAccountId();
        var challenge = verifications.findById(id).orElseThrow();
        String oldCode = deliveredOtps.get(email);
        challenge.setExpiresAt(Instant.now().minusSeconds(1));
        challenge.setLastSentAt(Instant.now().minusSeconds(61));
        verifications.saveAndFlush(challenge);

        postMobile("/api/auth/email/verify", Map.of("email", email, "otp", oldCode))
                .andExpect(status().isBadRequest());

        postMobile("/api/auth/email/otp/request", Map.of("email", email)).andExpect(status().isAccepted());
        assertThat(deliveredOtps.get(email)).isNotBlank();
        postMobile("/api/auth/email/verify", Map.of("email", email, "otp", oldCode))
                .andExpect(status().isBadRequest());
        verifyAccount(email);
    }

    @Test
    @DisplayName("TC_3_2_10 | Verify Email Address with Six-Digit Code | Enforce hourly resend (5/email) and verify (10/email) rate limits")
    void tc_3_2_10_enforceHourlyOtpRateLimits() throws Exception {
        String email = uniqueEmail();
        registerAccount(email, "Password123!", "Rate User");

        for (int i = 0; i < 4; i++) {
            postMobile("/api/auth/email/otp/request", Map.of("email", email)).andExpect(status().isAccepted());
        }
        postMobile("/api/auth/email/otp/request", Map.of("email", email))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("OTP_RATE_LIMITED"));

        for (int i = 0; i < 10; i++) {
            postMobile("/api/auth/email/verify", Map.of("email", email, "otp", "999999")).andExpect(status().isBadRequest());
        }
        postMobile("/api/auth/email/verify", Map.of("email", email, "otp", "999999"))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("OTP_RATE_LIMITED"));
    }

    @Test
    @DisplayName("TC_3_2_11 | Verify Email Address with Six-Digit Code | Return uniform 202 acknowledgement without leaking account state")
    void tc_3_2_11_uniformResendAckWithoutLeakingState() throws Exception {
        Account active = createActiveUser("Active");
        Account inactive = createActiveUser("Inactive");
        inactive.deactivate();
        accounts.saveAndFlush(inactive);

        String missing = uniqueEmail();
        for (String target : new String[]{missing, active.getEmail(), inactive.getEmail()}) {
            postMobile("/api/auth/email/otp/request", Map.of("email", target))
                    .andExpect(status().isAccepted())
                    .andExpect(jsonPath("$.data.message").isNotEmpty());
        }
        verify(mail, never()).sendOtp(anyString(), anyString());
    }

    @Test
    @DisplayName("TC_3_2_12 | Verify Email Address with Six-Digit Code | Reject non-numeric or wrong-length verification code input")
    void tc_3_2_12_rejectMalformedOtpFormat() throws Exception {
        String email = uniqueEmail();
        registerAccount(email, "Password123!", "Format User");
        for (String badOtp : new String[]{"12345", "1234567", "abc123"}) {
            postMobile("/api/auth/email/verify", Map.of("email", email, "otp", badOtp))
                    .andExpect(status().isBadRequest());
        }
    }

    @Test
    @DisplayName("TC_3_2_13 | Sign In and Link Google Identity | Sign in with verified account and block unverified or inactive accounts")
    void tc_3_2_13_signInVerifiedAndBlockUnverifiedOrInactive() throws Exception {
        String pendingEmail = uniqueEmail();
        registerAccount(pendingEmail, "Password123!", "Pending");
        postMobile("/api/auth/login", Map.of("email", pendingEmail, "password", "Password123!"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("EMAIL_NOT_VERIFIED"));

        verifyAccount(pendingEmail);
        assertThat(loginMobileAccess(pendingEmail, "Password123!")).isNotBlank();

        Account inactive = createActiveUser("Deactivated");
        inactive.deactivate();
        accounts.saveAndFlush(inactive);
        postMobile("/api/auth/login", Map.of("email", inactive.getEmail(), "password", "Password123!"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ACCOUNT_INACTIVE"));
    }

    @Test
    @DisplayName("TC_3_2_14 | Sign In and Link Google Identity | Issue HttpOnly cookie on Web sign-in vs JSON token on Mobile")
    void tc_3_2_14_webCookieVsMobileJsonTransport() throws Exception {
        Account owner = createActiveUser("Owner");
        createHouse(owner, "Web Owner House");

        MvcResult webRes = postWeb("/api/auth/login", Map.of("email", owner.getEmail(), "password", "Password123!"))
                .andExpect(status().isOk())
                .andExpect(cookie().exists(AuthController.COOKIE))
                .andExpect(cookie().httpOnly(AuthController.COOKIE, true))
                .andExpect(jsonPath("$.data.refreshToken").doesNotExist())
                .andReturn();
        assertThat(webRes.getResponse().getCookie(AuthController.COOKIE)).isNotNull();

        postMobile("/api/auth/login", Map.of("email", owner.getEmail(), "password", "Password123!"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.refreshToken").isNotEmpty())
                .andExpect(header().doesNotExist("Set-Cookie"));
    }

    @Test
    @DisplayName("TC_3_2_15 | Sign In and Link Google Identity | Enforce role-based client separation (ADMIN_WEB_ONLY and MEMBER_MOBILE_ONLY)")
    void tc_3_2_15_enforceClientTypeRoleRestrictions() throws Exception {
        Account admin = createActiveAccount("Platform Admin", "Password123!", SystemRole.ADMIN);
        postMobile("/api/auth/login", Map.of("email", admin.getEmail(), "password", "Password123!"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ADMIN_WEB_ONLY"));
        postWeb("/api/auth/login", Map.of("email", admin.getEmail(), "password", "Password123!"))
                .andExpect(status().isOk());

        Account owner = createActiveUser("House Owner");
        var house = createHouse(owner, "Restricted House");
        Account member = createActiveUser("House Member");
        joinMember(house, member, "Member Only");

        postWeb("/api/auth/login", Map.of("email", member.getEmail(), "password", "Password123!"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("MEMBER_MOBILE_ONLY"));
        postMobile("/api/auth/login", Map.of("email", member.getEmail(), "password", "Password123!"))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("TC_3_2_16 | Sign In and Link Google Identity | Create active passwordless account on first verified Google sign-in without OTP")
    void tc_3_2_16_newGoogleAccountActiveWithoutOtp() throws Exception {
        String email = uniqueEmail();
        String subject = "sub-" + UUID.randomUUID();
        when(google.verify("valid-google-token"))
                .thenReturn(new GoogleTokenVerifier.Identity(subject, email, "Google User", null));

        postMobile("/api/auth/google", Map.of("idToken", "valid-google-token"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.refreshToken").isNotEmpty())
                .andExpect(jsonPath("$.data.account.status").value("ACTIVE"))
                .andExpect(jsonPath("$.data.account.emailVerified").value(true))
                .andExpect(jsonPath("$.data.account.hasPassword").value(false));

        verify(mail, never()).sendOtp(anyString(), anyString());
        assertThat(identities.findByProviderAndProviderSubject("GOOGLE", subject)).isPresent();
    }

    @Test
    @DisplayName("TC_3_2_17 | Sign In and Link Google Identity | Require password confirmation before linking matching Google email cleanly")
    void tc_3_2_17_linkGoogleWithPasswordCheckAndIdempotency() throws Exception {
        Account user = createActiveUser("Link User");
        String subject = "sub-" + UUID.randomUUID();
        when(google.verify("link-token"))
                .thenReturn(new GoogleTokenVerifier.Identity(subject, user.getEmail(), "Link User", null));

        postMobile("/api/auth/google", Map.of("idToken", "link-token"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("GOOGLE_LINK_REQUIRED"));

        String access = loginMobileAccess(user.getEmail(), "Password123!");
        postJsonAs(user.getAccountId(), "/api/accounts/me/identities/google",
                Map.of("idToken", "link-token", "currentPassword", "WrongPass!"))
                .andExpect(status().isUnauthorized());

        postJsonAs(user.getAccountId(), "/api/accounts/me/identities/google",
                Map.of("idToken", "link-token", "currentPassword", "Password123!"))
                .andExpect(status().isOk());
        postJsonAs(user.getAccountId(), "/api/accounts/me/identities/google",
                Map.of("idToken", "link-token", "currentPassword", "Password123!"))
                .andExpect(status().isOk());

        assertThat(access).isNotBlank();
        postMobile("/api/auth/google", Map.of("idToken", "link-token")).andExpect(status().isOk());
    }

    @Test
    @DisplayName("TC_3_2_18 | Sign In and Link Google Identity | Reject untrusted or expired Google ID token cleanly")
    void tc_3_2_18_rejectInvalidGoogleToken() throws Exception {
        when(google.verify("bad-google-token"))
                .thenThrow(new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_GOOGLE_TOKEN", "Invalid Google token."));

        postMobile("/api/auth/google", Map.of("idToken", "bad-google-token"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_GOOGLE_TOKEN"));
    }

    @Test
    @DisplayName("TC_3_2_19 | Sign In and Link Google Identity | Reject mismatched email or duplicate Google identity binding")
    void tc_3_2_19_rejectMismatchedOrDuplicateGoogleLink() throws Exception {
        Account userA = createActiveUser("User A");
        Account userB = createActiveUser("User B");
        String subB = "subB-" + UUID.randomUUID();

        when(google.verify("mismatch-token"))
                .thenReturn(new GoogleTokenVerifier.Identity("sub-mismatch", "other-" + uniqueEmail(), "Other", null));
        postJsonAs(userA.getAccountId(), "/api/accounts/me/identities/google",
                Map.of("idToken", "mismatch-token", "currentPassword", "Password123!"))
                .andExpect(status().isConflict());

        when(google.verify("subB-token"))
                .thenReturn(new GoogleTokenVerifier.Identity(subB, userB.getEmail(), "User B", null));
        postJsonAs(userB.getAccountId(), "/api/accounts/me/identities/google",
                Map.of("idToken", "subB-token", "currentPassword", "Password123!"))
                .andExpect(status().isOk());

        when(google.verify("stolen-subB"))
                .thenReturn(new GoogleTokenVerifier.Identity(subB, userA.getEmail(), "User A", null));
        postJsonAs(userA.getAccountId(), "/api/accounts/me/identities/google",
                Map.of("idToken", "stolen-subB", "currentPassword", "Password123!"))
                .andExpect(status().isConflict());
    }

    @Test
    @DisplayName("TC_3_2_20 | Renew Session and Sign Out | Rotate Web cookie and Mobile JSON refresh tokens smoothly")
    void tc_3_2_20_rotateWebAndMobileRefreshTokens() throws Exception {
        Account owner = createActiveUser("Rotate Owner");
        createHouse(owner, "Rotate House");

        MvcResult webLogin = postWeb("/api/auth/login", Map.of("email", owner.getEmail(), "password", "Password123!"))
                .andExpect(status().isOk()).andReturn();
        Cookie webCookie1 = webLogin.getResponse().getCookie(AuthController.COOKIE);
        assertThat(webCookie1).isNotNull();

        MvcResult webRef = postWeb("/api/auth/refresh", Map.of(), webCookie1)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.accessToken").isNotEmpty())
                .andReturn();
        assertThat(webRef.getResponse().getCookie(AuthController.COOKIE).getValue()).isNotEqualTo(webCookie1.getValue());

        var mobLogin = postMobile("/api/auth/login", Map.of("email", owner.getEmail(), "password", "Password123!"))
                .andExpect(status().isOk());
        String mobRefresh1 = dataNode(mobLogin).path("refreshToken").asText();
        var mobRef = postMobile("/api/auth/refresh", Map.of("refreshToken", mobRefresh1))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.accessToken").isNotEmpty());
        assertThat(dataNode(mobRef).path("refreshToken").asText()).isNotEqualTo(mobRefresh1);
    }

    @Test
    @DisplayName("TC_3_2_21 | Renew Session and Sign Out | Reject Web refresh without cookie and reject cross-client token use")
    void tc_3_2_21_enforceRefreshClientChannelIsolation() throws Exception {
        Account user = createActiveUser("Channel User");
        createHouse(user, "Channel House");

        var mobLogin = postMobile("/api/auth/login", Map.of("email", user.getEmail(), "password", "Password123!"))
                .andExpect(status().isOk());
        String mobRefresh = dataNode(mobLogin).path("refreshToken").asText();

        postWeb("/api/auth/refresh", Map.of()).andExpect(status().isUnauthorized());

        MvcResult webLogin = postWeb("/api/auth/login", Map.of("email", user.getEmail(), "password", "Password123!"))
                .andExpect(status().isOk()).andReturn();
        Cookie webCookie = webLogin.getResponse().getCookie(AuthController.COOKIE);
        postMobile("/api/auth/refresh", Map.of("refreshToken", webCookie.getValue()))
                .andExpect(status().isUnauthorized());
        postWeb("/api/auth/refresh", Map.of("refreshToken", mobRefresh))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("TC_3_2_22 | Renew Session and Sign Out | Revoke entire session family when rotated refresh token is replayed")
    void tc_3_2_22_revokeSessionFamilyOnRefreshReplay() throws Exception {
        Account user = createActiveUser("Reuse User");
        var login = postMobile("/api/auth/login", Map.of("email", user.getEmail(), "password", "Password123!"))
                .andExpect(status().isOk());
        String r1 = dataNode(login).path("refreshToken").asText();

        var rotated = postMobile("/api/auth/refresh", Map.of("refreshToken", r1)).andExpect(status().isOk());
        String r2 = dataNode(rotated).path("refreshToken").asText();

        postMobile("/api/auth/refresh", Map.of("refreshToken", r1)).andExpect(status().isUnauthorized());
        postMobile("/api/auth/refresh", Map.of("refreshToken", r2)).andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("TC_3_2_23 | Renew Session and Sign Out | Keep Mobile session alive when signing out only from Web")
    void tc_3_2_23_webSignOutKeepsMobileSessionAlive() throws Exception {
        Account owner = createActiveUser("Multi Device");
        createHouse(owner, "Device House");

        MvcResult webLogin = postWeb("/api/auth/login", Map.of("email", owner.getEmail(), "password", "Password123!"))
                .andExpect(status().isOk()).andReturn();
        Cookie webCookie = webLogin.getResponse().getCookie(AuthController.COOKIE);
        var mobLogin = postMobile("/api/auth/login", Map.of("email", owner.getEmail(), "password", "Password123!"))
                .andExpect(status().isOk());
        String mobRefresh = dataNode(mobLogin).path("refreshToken").asText();

        postWeb("/api/auth/logout", Map.of(), webCookie)
                .andExpect(status().isOk())
                .andExpect(cookie().maxAge(AuthController.COOKIE, 0));

        postWeb("/api/auth/refresh", Map.of(), webCookie).andExpect(status().isUnauthorized());
        postMobile("/api/auth/refresh", Map.of("refreshToken", mobRefresh)).andExpect(status().isOk());
    }

    @Test
    @DisplayName("TC_3_2_24 | Renew Session and Sign Out | Revoke every active Web and Mobile session on Sign Out All Devices")
    void tc_3_2_24_logoutAllRevokesEverySession() throws Exception {
        Account owner = createActiveUser("LogoutAll");
        createHouse(owner, "LogoutAll House");

        MvcResult webLogin = postWeb("/api/auth/login", Map.of("email", owner.getEmail(), "password", "Password123!"))
                .andExpect(status().isOk()).andReturn();
        Cookie webCookie = webLogin.getResponse().getCookie(AuthController.COOKIE);
        var mobLogin = postMobile("/api/auth/login", Map.of("email", owner.getEmail(), "password", "Password123!"))
                .andExpect(status().isOk());
        String access = dataNode(mobLogin).path("accessToken").asText();
        String mobRefresh = dataNode(mobLogin).path("refreshToken").asText();

        mvc.perform(post("/api/auth/logout-all")
                .header("Authorization", "Bearer " + access)
                .with(req -> { req.setRemoteAddr(clientIp); return req; }))
                .andExpect(status().isOk());

        postWeb("/api/auth/refresh", Map.of(), webCookie).andExpect(status().isUnauthorized());
        postMobile("/api/auth/refresh", Map.of("refreshToken", mobRefresh)).andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("TC_3_2_25 | Renew Session and Sign Out | Block refresh and protected endpoints immediately when account is deactivated")
    void tc_3_2_25_blockDeactivatedAccountRefreshAndAccess() throws Exception {
        Account user = createActiveUser("Disable User");
        var mobLogin = postMobile("/api/auth/login", Map.of("email", user.getEmail(), "password", "Password123!"))
                .andExpect(status().isOk());
        String access = dataNode(mobLogin).path("accessToken").asText();
        String refresh = dataNode(mobLogin).path("refreshToken").asText();

        user.deactivate();
        accounts.saveAndFlush(user);

        mvc.perform(get("/api/accounts/me").header("Authorization", "Bearer " + access))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ACCOUNT_INACTIVE"));
        postMobile("/api/auth/refresh", Map.of("refreshToken", refresh))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ACCOUNT_INACTIVE"));
    }

    @Test
    @DisplayName("TC_3_2_26 | Manage Personal Profile, Password and Step-Up Confirmation | Read, update, and clear optional profile details keeping email locked")
    void tc_3_2_26_updateAndClearProfileKeepingEmailLocked() throws Exception {
        Account user = createActiveUser("Original Name");
        performAs(user.getAccountId(), get("/api/accounts/me"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.email").value(user.getEmail()))
                .andExpect(jsonPath("$.data.fullName").value("Original Name"));

        putJsonAs(user.getAccountId(), "/api/accounts/me", Map.of(
                "fullName", "  Nguyen Bao Khang  ",
                "phone", "0912345678",
                "avatarUrl", "https://example.com/avatar.png"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.fullName").value("Nguyen Bao Khang"))
                .andExpect(jsonPath("$.data.phone").value("0912345678"))
                .andExpect(jsonPath("$.data.email").value(user.getEmail()));

        putJsonAs(user.getAccountId(), "/api/accounts/me", Map.of("fullName", "Nguyen Bao Khang"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.phone").doesNotExist());
    }

    @Test
    @DisplayName("TC_3_2_27 | Manage Personal Profile, Password and Step-Up Confirmation | Reject blank full name or unsafe avatar URL on profile update")
    void tc_3_2_27_rejectInvalidProfileUpdateFields() throws Exception {
        Account user = createActiveUser("Valid User");
        putJsonAs(user.getAccountId(), "/api/accounts/me", Map.of("fullName", "   "))
                .andExpect(status().isBadRequest());
        putJsonAs(user.getAccountId(), "/api/accounts/me", Map.of("fullName", "Valid User", "avatarUrl", "javascript:alert(1)"))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("TC_3_2_28 | Manage Personal Profile, Password and Step-Up Confirmation | Upload valid PNG avatar multipart and reject invalid image bytes")
    void tc_3_2_28_uploadAvatarMultipartAndRejectInvalidImage() throws Exception {
        Account user = createActiveUser("Avatar User");
        MockMultipartFile validPng = new MockMultipartFile("file", "avatar.png", "image/png", samplePngBytes(32, 0x112233));
        var res = performAs(user.getAccountId(), multipart("/api/accounts/me/avatar").file(validPng))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.avatarUrl").isNotEmpty());
        String avatarUrl = dataNode(res).path("avatarUrl").asText();
        assertThat(avatarUrl).startsWith("/api/accounts/avatars/");

        mvc.perform(get(avatarUrl)).andExpect(status().isOk());

        MockMultipartFile badFile = new MockMultipartFile("file", "evil.png", "image/png", "not-a-png".getBytes(StandardCharsets.UTF_8));
        performAs(user.getAccountId(), multipart("/api/accounts/me/avatar").file(badFile))
                .andExpect(status().isUnsupportedMediaType());
    }

    @Test
    @DisplayName("TC_3_2_29 | Manage Personal Profile, Password and Step-Up Confirmation | Change password with current password check and revoke older sessions")
    void tc_3_2_29_changePasswordRevokesOtherSessions() throws Exception {
        Account user = createActiveUser("Pwd User");
        var mobLogin = postMobile("/api/auth/login", Map.of("email", user.getEmail(), "password", "Password123!"))
                .andExpect(status().isOk());
        String oldRefresh = dataNode(mobLogin).path("refreshToken").asText();

        putJsonAs(user.getAccountId(), "/api/accounts/me/password",
                Map.of("currentPassword", "WrongCurrent!", "newPassword", "NewPassword456!"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("CURRENT_PASSWORD_INCORRECT"));

        putJsonAs(user.getAccountId(), "/api/accounts/me/password",
                Map.of("currentPassword", "Password123!", "newPassword", "NewPassword456!"))
                .andExpect(status().isOk());

        postMobile("/api/auth/refresh", Map.of("refreshToken", oldRefresh))
                .andExpect(status().isUnauthorized());
        postMobile("/api/auth/login", Map.of("email", user.getEmail(), "password", "NewPassword456!"))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("TC_3_2_30 | Manage Personal Profile, Password and Step-Up Confirmation | Enforce password bounds on change and return PASSWORD_NOT_SET for Google-only users")
    void tc_3_2_30_changePasswordBoundsAndGoogleOnlyError() throws Exception {
        Account pwUser = createActiveUser("Bound User");
        putJsonAs(pwUser.getAccountId(), "/api/accounts/me/password",
                Map.of("currentPassword", "Password123!", "newPassword", "short"))
                .andExpect(status().isBadRequest());

        Account googleOnly = createActiveAccount("Google Only", null, SystemRole.USER);
        putJsonAs(googleOnly.getAccountId(), "/api/accounts/me/password",
                Map.of("currentPassword", "Password123!", "newPassword", "NewPassword456!"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("PASSWORD_NOT_SET"));
    }

    @Test
    @DisplayName("TC_3_2_31 | Manage Personal Profile, Password and Step-Up Confirmation | Require Bearer authentication on profile and password actions")
    void tc_3_2_31_requireAuthForProfileAndPassword() throws Exception {
        mvc.perform(get("/api/accounts/me")).andExpect(status().isUnauthorized());
        mvc.perform(put("/api/accounts/me").contentType("application/json").content("{\"fullName\":\"Anon\"}"))
                .andExpect(status().isUnauthorized());
        mvc.perform(put("/api/accounts/me/password").contentType("application/json")
                .content("{\"currentPassword\":\"Password123!\",\"newPassword\":\"NewPassword456!\"}"))
                .andExpect(status().isUnauthorized());
    }
}
