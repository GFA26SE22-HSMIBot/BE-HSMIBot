package com.hsmibot.auth.service;

import com.hsmibot.account.repository.AccountRepository;
import com.hsmibot.account.entity.AccountStatus;
import com.hsmibot.auth.config.IdentityProperties;
import com.hsmibot.auth.entity.EmailVerification;
import com.hsmibot.auth.repository.EmailVerificationRepository;
import com.hsmibot.common.api.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.time.*;
import java.util.*;

@Service
public class EmailVerificationService {
    private final AccountRepository accounts;
    private final EmailVerificationRepository repository;
    private final IdentityProperties properties;
    private final RateLimitService limits;
    private final EmailService mail;
    private final Clock clock;
    private final TransactionTemplate transaction;
    private final AuthService auth;
    private final SecureRandom random = new SecureRandom();
    public EmailVerificationService(AccountRepository accounts, EmailVerificationRepository repository,
        IdentityProperties properties, RateLimitService limits, EmailService mail,
        Clock clock, PlatformTransactionManager manager, AuthService auth) {
        this.auth = auth;
        this.accounts = accounts; this.repository = repository; this.properties = properties;
        this.limits = limits; this.mail = mail; this.clock = clock;
        transaction = new TransactionTemplate(manager);
    }

    public void request(String email, String ip) {
        request(email, ip, false);
    }

    public void requestReset(String email, String ip) {
        request(email, ip, true);
    }

    private boolean eligible(com.hsmibot.account.entity.Account account, boolean reset) {
        if (account == null) return false;
        if (!reset) return account.getStatus() == AccountStatus.PENDING_VERIFICATION && account.getEmailVerifiedAt() == null;
        return account.getStatus() == AccountStatus.ACTIVE && account.getEmailVerifiedAt() != null
            && account.getSystemRole() == com.hsmibot.account.entity.SystemRole.USER && account.getPasswordHash() != null;
    }

    private void request(String email, String ip, boolean reset) {
        requireConfiguration();
        limits.consume("otp-send-ip", ip, 30, Duration.ofHours(1), "OTP_RATE_LIMITED");
        limits.consume("otp-send-email", email, 5, Duration.ofHours(1), "OTP_RATE_LIMITED");
        String otp = transaction.execute(status -> {
            var account = accounts.lockByEmail(email).orElse(null);
            if (!eligible(account, reset)) return null;
            var now = clock.instant();
            var verification = repository.findById(account.getAccountId()).orElseGet(EmailVerification::new);
            // Silently accept cooldown requests to avoid an account-existence oracle.
            if ((!reset || verification.getConsumedAt() == null) && verification.getLastSentAt() != null
                && verification.getLastSentAt().plus(properties.resendCooldown()).isAfter(now)) return null;
            String code;
            do { code = String.format(Locale.ROOT, "%06d", random.nextInt(1_000_000)); }
            while (hash(email, code, reset ? account.getPasswordHash() : null).equals(verification.getOtpHash()));
            verification.setAccountId(account.getAccountId());
            verification.setOtpHash(hash(email, code, reset ? account.getPasswordHash() : null)); verification.setExpiresAt(now.plus(properties.otpTtl()));
            verification.setConsumedAt(null); verification.setFailedAttempts(0); verification.setLastSentAt(now);
            repository.saveAndFlush(verification);
            return code;
        });
        // Never hold a database transaction open while contacting SMTP.
        if (otp == null) return;
        if (!reset) mail.sendOtp(email, otp);
        else mail.sendResetCode(email, otp);
    }

    public void verify(String email, String otp, String ip) {
        verify(email, otp, ip, null);
    }

    public void resetPassword(String email, String otp, String ip, String password) {
        verify(email, otp, ip, Objects.requireNonNull(password));
    }

    private void verify(String email, String otp, String ip, String password) {
        boolean reset = password != null;
        requireConfiguration();
        limits.consume("otp-verify-ip", ip, 50, Duration.ofHours(1), "OTP_RATE_LIMITED");
        limits.consume("otp-verify-email", email, 10, Duration.ofHours(1), "OTP_RATE_LIMITED");
        boolean valid = Boolean.TRUE.equals(transaction.execute(status -> {
            var account = accounts.lockByEmail(email).orElse(null);
            if (!eligible(account, reset)) return false;
            var verification = repository.findById(account.getAccountId()).orElse(null);
            var now = clock.instant();
            if (verification == null || verification.getConsumedAt() != null
                || !verification.getExpiresAt().isAfter(now) || verification.getFailedAttempts() >= 5) return false;
            boolean matches = MessageDigest.isEqual(verification.getOtpHash().getBytes(StandardCharsets.US_ASCII),
                hash(email, otp, reset ? account.getPasswordHash() : null).getBytes(StandardCharsets.US_ASCII));
            if (!matches) {
                verification.setFailedAttempts(verification.getFailedAttempts() + 1);
                repository.save(verification);
                return false;
            }
            verification.setConsumedAt(now); repository.save(verification);
            if (reset) {
                auth.resetVerifiedPassword(account, password);
                return true;
            }
            account.setEmailVerifiedAt(now);
            account.setStatus(AccountStatus.ACTIVE);
            account.setUpdatedAt(LocalDateTime.ofInstant(now, ZoneOffset.UTC)); accounts.save(account);
            return true;
        }));
        // Throw AFTER the transaction commits, retaining failed-attempt counters.
        if (!valid) throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_OR_EXPIRED_OTP", "Mã xác minh không hợp lệ hoặc đã hết hạn.");
    }

    private String hash(String email, String otp, String credential) {
        // Verified accounts cannot enter registration. Bind recovery codes to
        // their own purpose and invalidate them on any other password change.
        if (credential != null) email = "reset\0" + credential + "\0" + email;
        try {
            var mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(Base64.getDecoder().decode(properties.otpSecret()), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal((email + "\0" + otp).getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException failure) { throw new IllegalStateException(failure); }
    }
    private void requireConfiguration() {
        try {
            if (Base64.getDecoder().decode(properties.otpSecret()).length < 32
                || properties.otpTtl().isNegative() || properties.otpTtl().isZero()
                || properties.resendCooldown().isNegative() || properties.resendCooldown().isZero()) throw new IllegalArgumentException();
        } catch (RuntimeException invalid) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "EMAIL_SERVICE_UNAVAILABLE", "Chưa cấu hình dịch vụ xác minh email.");
        }
    }
}
