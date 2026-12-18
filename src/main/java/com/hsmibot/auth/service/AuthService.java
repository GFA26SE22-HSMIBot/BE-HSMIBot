package com.hsmibot.auth.service;

import com.hsmibot.account.dto.AccountDto;
import com.hsmibot.account.entity.Account;
import com.hsmibot.account.entity.AccountStatus;
import com.hsmibot.account.repository.AccountRepository;
import com.hsmibot.account.service.AccountAvatarStorage;
import com.hsmibot.auth.config.AuthProperties;
import com.hsmibot.auth.dto.AuthRequests;
import com.hsmibot.auth.entity.RefreshToken;
import com.hsmibot.auth.repository.RefreshTokenRepository;
import com.hsmibot.common.api.ApiException;
import com.hsmibot.house.entity.MemberRole;
import com.hsmibot.house.entity.MemberStatus;
import com.hsmibot.house.repository.HouseMemberRepository;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.time.*;
import java.util.*;

@Service
public class AuthService {
    @io.swagger.v3.oas.annotations.media.Schema(name = "AuthTokens", description = "JWT cho Web/Mobile; Web refreshToken=null và token thật nằm trong cookie HttpOnly.")
    public record Tokens(
        @io.swagger.v3.oas.annotations.media.Schema(description = "Access JWT có sub=accountId, không có role. Gửi qua Authorization: Bearer.", example = "<access-jwt>", requiredMode = io.swagger.v3.oas.annotations.media.Schema.RequiredMode.REQUIRED) String accessToken,
        @io.swagger.v3.oas.annotations.media.Schema(description = "Loại token.", example = "Bearer", allowableValues = "Bearer", requiredMode = io.swagger.v3.oas.annotations.media.Schema.RequiredMode.REQUIRED) String tokenType,
        @io.swagger.v3.oas.annotations.media.Schema(description = "Thời gian sống access JWT, đơn vị giây.", example = "900", requiredMode = io.swagger.v3.oas.annotations.media.Schema.RequiredMode.REQUIRED) long expiresIn,
        @io.swagger.v3.oas.annotations.media.Schema(description = "Web: null, token thật trong cookie. Mobile: opaque token cần lưu trong OS secure storage và thay sau mỗi refresh.", example = "<opaque-refresh-token>", nullable = true) String refreshToken,
        @io.swagger.v3.oas.annotations.media.Schema(description = "Account đang đăng nhập.", requiredMode = io.swagger.v3.oas.annotations.media.Schema.RequiredMode.REQUIRED) AccountDto.Profile account) {}

    private final AccountRepository accounts;
    private final RefreshTokenRepository refreshTokens;
    private final HouseMemberRepository houseMembers;
    private final AccountAvatarStorage avatarStorage;
    private final PasswordEncoder passwords;
    private final JwtService jwt;
    private final AuthProperties properties;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();
    private final String dummyHash;

    public AuthService(AccountRepository accounts, RefreshTokenRepository refreshTokens,
        PasswordEncoder passwords, JwtService jwt, AuthProperties properties, Clock clock) {
        this(accounts, refreshTokens, null, null, passwords, jwt, properties, clock);
    }

    public AuthService(AccountRepository accounts, RefreshTokenRepository refreshTokens,
        HouseMemberRepository houseMembers, PasswordEncoder passwords, JwtService jwt,
        AuthProperties properties, Clock clock) {
        this(accounts, refreshTokens, houseMembers, null, passwords, jwt, properties, clock);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public AuthService(AccountRepository accounts, RefreshTokenRepository refreshTokens,
        HouseMemberRepository houseMembers, AccountAvatarStorage avatarStorage, PasswordEncoder passwords, JwtService jwt,
        AuthProperties properties, Clock clock) {
        this.accounts = accounts; this.refreshTokens = refreshTokens; this.houseMembers = houseMembers;
        this.avatarStorage = avatarStorage; this.passwords = passwords; this.jwt = jwt; this.properties = properties; this.clock = clock;
        this.dummyHash = passwords.encode(UUID.randomUUID().toString());
    }

    @Transactional
    public AccountDto.Profile register(AuthRequests.Register request) {
        if (accounts.existsByEmail(request.email())) {
            throw new ApiException(HttpStatus.CONFLICT, "EMAIL_ALREADY_EXISTS", "Email đã được sử dụng.");
        }
        var account = new Account();
        account.setEmail(request.email());
        account.setPasswordHash(passwords.encode(request.password()));
        account.setFullName(request.fullName());
        account.setPhone(request.phone());
        account.setStatus(AccountStatus.PENDING_VERIFICATION);
        var now = LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
        account.setCreatedAt(now); account.setUpdatedAt(now);
        return AccountDto.Profile.from(accounts.saveAndFlush(account));
    }

    @Transactional
    public Tokens login(AuthRequests.Login request, String client) {
        var account = accounts.lockByEmail(request.email()).orElse(null);
        boolean matches = passwordMatches(request.password(), account == null ? dummyHash : account.getPasswordHash());
        if (account == null || !matches) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_CREDENTIALS", "Email hoặc mật khẩu không đúng.");
        }
        requireEligible(account);
        return issue(account, UUID.randomUUID(), client, clock.instant().plus(properties.refreshTtl()));
    }

    @Transactional
    public Tokens googleSession(Long id, String client) {
        var account = lockedAccount(id);
        requireMutableCredentials(account);
        requireEligible(account);
        return issue(account, UUID.randomUUID(), client, clock.instant().plus(properties.refreshTtl()));
    }

    // The reuse revocation must commit even though the request returns 401.
    @Transactional(noRollbackFor = TokenReuseException.class)
    public Tokens refresh(String raw, String client) {
        var token = lockedToken(raw, client);
        var now = clock.instant();
        if (token.getRevokedAt() != null) {
            refreshTokens.revokeFamily(token.getFamilyId(), now);
            throw new TokenReuseException();
        }
        if (!token.getExpiresAt().isAfter(now)) {
            throw invalidRefresh();
        }
        requireEligible(token.getAccount());
        token.setRevokedAt(now);
        refreshTokens.save(token);
        // A session has an absolute seven-day lifetime, not a sliding lifetime.
        return issue(token.getAccount(), token.getFamilyId(), client, token.getExpiresAt());
    }

    @Transactional
    public void logout(String raw, String client) {
        var token = lockedToken(raw, client);
        refreshTokens.revokeFamily(token.getFamilyId(), clock.instant());
    }

    @Transactional
    public void logoutAll(Long id) {
        var account = lockedAccount(id);
        requireActive(account);
        refreshTokens.revokeAccount(id, clock.instant());
    }

    @Transactional(readOnly = true)
    public AccountDto.Profile me(Long id) {
        var account = accounts.findById(id).orElseThrow(AuthService::unauthorized);
        requireActive(account);
        return AccountDto.Profile.from(account);
    }

    @Transactional
    public AccountDto.Profile update(Long id, AccountDto.Update request) {
        var account = lockedAccount(id);
        requireActive(account);
        account.setFullName(request.fullName());
        account.setPhone(request.phone());
        account.setAvatarUrl(request.avatarUrl());
        account.setUpdatedAt(LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC));
        return AccountDto.Profile.from(accounts.save(account));
    }

    @Transactional
    public AccountDto.Profile updateAvatar(Long id, MultipartFile file) {
        if (avatarStorage == null) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "AVATAR_STORAGE_UNAVAILABLE", "Chức năng tải ảnh đại diện chưa sẵn sàng.");
        }
        return savePreparedAvatar(id, avatarStorage.prepare(file));
    }

    @Transactional
    public AccountDto.Profile updateAvatarBase64(Long id, String dataUrl) {
        if (avatarStorage == null) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "AVATAR_STORAGE_UNAVAILABLE", "Chức năng tải ảnh đại diện chưa sẵn sàng.");
        }
        return savePreparedAvatar(id, avatarStorage.prepareBase64(dataUrl));
    }

    private AccountDto.Profile savePreparedAvatar(Long id, AccountAvatarStorage.Prepared prepared) {
        var account = lockedAccount(id);
        requireActive(account);
        String oldAvatarUrl = account.getAvatarUrl();
        String key = avatarStorage.write(prepared, account.getAccountId());
        String nextUrl = AccountAvatarStorage.AVATAR_PATH_PREFIX + key;
        try {
            account.setAvatarUrl(nextUrl);
            account.setUpdatedAt(LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC));
            var profile = AccountDto.Profile.from(accounts.saveAndFlush(account));
            avatarStorage.deleteIfManaged(oldAvatarUrl);
            return profile;
        } catch (RuntimeException ex) {
            avatarStorage.deleteIfManaged(nextUrl);
            throw ex;
        }
    }

    public AccountAvatarStorage.AvatarResource readAvatar(String fileKey) {
        if (avatarStorage == null) {
            throw new ApiException(HttpStatus.NOT_FOUND, "AVATAR_NOT_FOUND", "Không tìm thấy ảnh đại diện.");
        }
        return avatarStorage.read(fileKey);
    }

    @Transactional
    public void changePassword(Long id, AuthRequests.ChangePassword request) {
        var account = lockedAccount(id);
        requireMutableCredentials(account);
        requireActive(account);
        if (account.getPasswordHash() == null)
            throw new ApiException(HttpStatus.BAD_REQUEST, "PASSWORD_NOT_SET", "Tài khoản chưa có mật khẩu; chưa hỗ trợ đặt mật khẩu lần đầu.");
        if (!passwordMatches(request.currentPassword(), account.getPasswordHash())) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "CURRENT_PASSWORD_INCORRECT", "Mật khẩu hiện tại không đúng.");
        }
        resetVerifiedPassword(account, request.newPassword());
    }

    // Caller holds the account row lock and verified the password or the recovery OTP.
    void resetVerifiedPassword(Account account, String newPassword) {
        Long id = account.getAccountId();
        account.setPasswordHash(passwords.encode(newPassword));
        account.setUpdatedAt(LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC));
        accounts.saveAndFlush(account);
        refreshTokens.revokeAccount(id, clock.instant());
    }

    private Tokens issue(Account account, UUID family, String client, Instant expiry) {
        if (account.getSystemRole() == com.hsmibot.account.entity.SystemRole.ADMIN && !"WEB".equals(client))
            throw new ApiException(HttpStatus.FORBIDDEN, "ADMIN_WEB_ONLY", "Tài khoản admin chỉ được đăng nhập trên web.");
        if ("WEB".equals(client)
                && houseMembers != null
                && account.getSystemRole() != com.hsmibot.account.entity.SystemRole.ADMIN
                && houseMembers.existsByAccountAccountIdAndStatusAndRole(account.getAccountId(), MemberStatus.ACTIVE, MemberRole.MEMBER)
                && !houseMembers.existsByAccountAccountIdAndStatusAndRole(account.getAccountId(), MemberStatus.ACTIVE, MemberRole.OWNER)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "MEMBER_MOBILE_ONLY", "Tài khoản thành viên (Member) chỉ được đăng nhập trên ứng dụng Mobile.");
        }
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String raw = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        var token = new RefreshToken();
        token.setAccount(account); token.setTokenHash(hash(raw)); token.setFamilyId(family);
        token.setClientType(client); token.setCreatedAt(clock.instant()); token.setExpiresAt(expiry);
        refreshTokens.saveAndFlush(token);
        return new Tokens(jwt.issue(account.getAccountId()), "Bearer", properties.accessTtl().toSeconds(),
            raw, AccountDto.Profile.from(account));
    }

    private RefreshToken lockedToken(String raw, String client) {
        if (raw == null || !raw.matches("[A-Za-z0-9_-]{43}")) throw invalidRefresh();
        String hash = hash(raw);
        var candidate = refreshTokens.findByTokenHash(hash).orElseThrow(AuthService::invalidRefresh);
        Long accountId = candidate.getAccount().getAccountId();
        // All session/password operations lock the account first, serializing refresh,
        // logout-all and password changes even when they target different token rows.
        lockedAccount(accountId);
        refreshTokens.flush();
        var token = refreshTokens.findByTokenHash(hash).orElseThrow(AuthService::invalidRefresh);
        // Reload after obtaining the account lock (the first query could have read stale state).
        entityManager.refresh(token);
        if (!client.equals(token.getClientType())) throw invalidRefresh();
        return token;
    }

    @jakarta.persistence.PersistenceContext
    private jakarta.persistence.EntityManager entityManager;

    private Account lockedAccount(Long id) {
        return accounts.lockById(id).orElseThrow(AuthService::unauthorized);
    }
    private boolean passwordMatches(String raw, String encoded) {
        return raw != null && raw.getBytes(StandardCharsets.UTF_8).length <= 72
            && encoded != null && passwords.matches(raw, encoded);
    }
    private void requireActive(Account account) {
        requireEligible(account);
    }
    public static void requireEligible(Account account) {
        if (account.getStatus() == AccountStatus.INACTIVE)
            throw new ApiException(HttpStatus.FORBIDDEN, "ACCOUNT_INACTIVE", "Tài khoản đã bị vô hiệu hóa.");
        if (account.getStatus() != AccountStatus.ACTIVE || account.getEmailVerifiedAt() == null)
            throw new ApiException(HttpStatus.FORBIDDEN, "EMAIL_NOT_VERIFIED", "Vui lòng xác minh email trước khi đăng nhập.");
    }
    public static void requireMutableCredentials(Account account) {
        if (account.getSystemRole() == com.hsmibot.account.entity.SystemRole.ADMIN)
            throw new ApiException(HttpStatus.FORBIDDEN, "ADMIN_CREDENTIALS_FIXED", "Thông tin đăng nhập admin được quản lý bằng cấu hình hệ thống.");
    }
    private static ApiException invalidRefresh() {
        return new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_REFRESH_TOKEN", "Refresh token không hợp lệ hoặc đã hết hạn.");
    }
    private static ApiException unauthorized() {
        return new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Vui lòng đăng nhập lại.");
    }
    public static String hash(String raw) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(raw.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
}
