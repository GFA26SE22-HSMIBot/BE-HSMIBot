package com.hsmibot.auth.service;

import com.hsmibot.account.entity.Account;
import com.hsmibot.account.entity.AccountStatus;
import com.hsmibot.account.repository.AccountRepository;
import com.hsmibot.auth.entity.AccountIdentity;
import com.hsmibot.auth.repository.AccountIdentityRepository;
import com.hsmibot.common.api.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.nio.charset.StandardCharsets;
import java.time.*;

@Service
public class GoogleAuthService {
    private final AccountRepository accounts;
    private final AccountIdentityRepository identities;
    private final AuthService auth;
    private final PasswordEncoder passwords;
    private final Clock clock;
    public GoogleAuthService(AccountRepository accounts, AccountIdentityRepository identities,
        AuthService auth, PasswordEncoder passwords, Clock clock) {
        this.accounts = accounts; this.identities = identities; this.auth = auth;
        this.passwords = passwords; this.clock = clock;
    }

    @Transactional
    public AuthService.Tokens login(GoogleTokenVerifier.Identity google, String client) {
        var identity = identities.findByProviderAndProviderSubject("GOOGLE", google.subject()).orElse(null);
        if (identity != null) {
            return auth.googleSession(identity.getAccount().getAccountId(), client);
        }
        // Never link an existing account based only on matching email.
        if (accounts.existsByEmail(google.email()))
            throw new ApiException(HttpStatus.CONFLICT, "GOOGLE_LINK_REQUIRED", "Vui lòng đăng nhập tài khoản hiện có và xác thực lại để liên kết Google.");
        var account = new Account();
        account.setEmail(google.email()); account.setFullName(google.fullName()); account.setAvatarUrl(google.avatarUrl());
        // Identity is returned only after backend verification of Google's signed email_verified claim.
        account.setStatus(AccountStatus.ACTIVE);
        account.setEmailVerifiedAt(clock.instant());
        var now = LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
        account.setCreatedAt(now); account.setUpdatedAt(now);
        accounts.saveAndFlush(account);
        identities.saveAndFlush(identity(account, google));
        return auth.googleSession(account.getAccountId(), client);
    }

    @Transactional
    public void link(Long id, GoogleTokenVerifier.Identity google, String password) {
        var account = accounts.lockById(id).orElseThrow(() -> new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Vui lòng đăng nhập lại."));
        AuthService.requireEligible(account);
        AuthService.requireMutableCredentials(account);
        if (account.getPasswordHash() == null)
            throw new ApiException(HttpStatus.BAD_REQUEST, "PASSWORD_NOT_SET", "Tài khoản chưa có mật khẩu; chưa hỗ trợ đặt mật khẩu lần đầu.");
        if (password.getBytes(StandardCharsets.UTF_8).length > 72 || !passwords.matches(password, account.getPasswordHash()))
            throw new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_CREDENTIALS", "Mật khẩu hiện tại không đúng.");
        if (!account.getEmail().equals(google.email()))
            throw new ApiException(HttpStatus.CONFLICT, "GOOGLE_EMAIL_MISMATCH", "Email Google phải trùng email tài khoản.");
        var existing = identities.findByProviderAndProviderSubject("GOOGLE", google.subject()).orElse(null);
        if (existing != null && !existing.getAccount().getAccountId().equals(id)) throw alreadyLinked();
        var own = identities.findByAccountAccountIdAndProvider(id, "GOOGLE").orElse(null);
        if (own != null && !own.getProviderSubject().equals(google.subject())) throw alreadyLinked();
        if (existing == null) identities.saveAndFlush(identity(account, google));
    }

    private AccountIdentity identity(Account account, GoogleTokenVerifier.Identity google) {
        var identity = new AccountIdentity(); identity.setAccount(account); identity.setProvider("GOOGLE");
        identity.setProviderSubject(google.subject()); identity.setProviderEmail(google.email());
        identity.setCreatedAt(clock.instant()); return identity;
    }
    private static ApiException alreadyLinked() {
        return new ApiException(HttpStatus.CONFLICT, "GOOGLE_IDENTITY_ALREADY_LINKED", "Tài khoản hoặc danh tính Google đã có liên kết khác.");
    }
}
