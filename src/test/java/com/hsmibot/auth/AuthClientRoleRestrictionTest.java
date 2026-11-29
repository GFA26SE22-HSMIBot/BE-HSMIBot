package com.hsmibot.auth;

import com.hsmibot.account.entity.Account;
import com.hsmibot.account.entity.AccountStatus;
import com.hsmibot.account.entity.SystemRole;
import com.hsmibot.account.repository.AccountRepository;
import com.hsmibot.auth.config.AuthProperties;
import com.hsmibot.auth.dto.AuthRequests;
import com.hsmibot.auth.repository.RefreshTokenRepository;
import com.hsmibot.auth.service.AuthService;
import com.hsmibot.auth.service.JwtService;
import com.hsmibot.common.api.ApiException;
import com.hsmibot.house.entity.MemberRole;
import com.hsmibot.house.entity.MemberStatus;
import com.hsmibot.house.repository.HouseMemberRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AuthClientRoleRestrictionTest {

    private static final String RAW_PASSWORD = "Example-password-2026";

    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder(4);
    private final Clock clock = Clock.fixed(Instant.parse("2026-11-29T02:00:00Z"), ZoneOffset.UTC);

    private AccountRepository accounts;
    private RefreshTokenRepository refreshTokens;
    private HouseMemberRepository houseMembers;
    private JwtService jwt;
    private AuthService authService;

    @BeforeEach
    void setUp() {
        accounts = mock(AccountRepository.class);
        refreshTokens = mock(RefreshTokenRepository.class);
        houseMembers = mock(HouseMemberRepository.class);
        jwt = mock(JwtService.class);
        authService = new AuthService(
                accounts,
                refreshTokens,
                houseMembers,
                encoder,
                jwt,
                new AuthProperties(null, null, Duration.ofMinutes(15), Duration.ofDays(7), false, null, List.of()),
                clock
        );
    }

    private Account activeAccount(Long id, String email, SystemRole systemRole) {
        Account a = new Account();
        a.setAccountId(id);
        a.setEmail(email);
        a.setFullName("Test User " + id);
        a.setPasswordHash(encoder.encode(RAW_PASSWORD));
        a.setSystemRole(systemRole);
        a.setStatus(AccountStatus.ACTIVE);
        a.setEmailVerifiedAt(clock.instant());
        when(accounts.lockByEmail(email)).thenReturn(Optional.of(a));
        when(accounts.lockById(id)).thenReturn(Optional.of(a));
        when(jwt.issue(id)).thenReturn("jwt-" + id);
        return a;
    }

    @Test
    void webBlocksMemberOnlyAccount() {
        activeAccount(10L, "member@example.com", SystemRole.USER);
        when(houseMembers.existsByAccountAccountIdAndStatusAndRole(10L, MemberStatus.ACTIVE, MemberRole.MEMBER)).thenReturn(true);
        when(houseMembers.existsByAccountAccountIdAndStatusAndRole(10L, MemberStatus.ACTIVE, MemberRole.OWNER)).thenReturn(false);

        assertThatThrownBy(() -> authService.login(new AuthRequests.Login("member@example.com", RAW_PASSWORD), "WEB"))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> {
                    ApiException apiEx = (ApiException) ex;
                    assertThat(apiEx.status()).isEqualTo(HttpStatus.FORBIDDEN);
                    assertThat(apiEx.code()).isEqualTo("MEMBER_MOBILE_ONLY");
                });
    }

    @Test
    void webAllowsOwnerAccount() {
        activeAccount(11L, "owner@example.com", SystemRole.USER);
        when(houseMembers.existsByAccountAccountIdAndStatusAndRole(11L, MemberStatus.ACTIVE, MemberRole.MEMBER)).thenReturn(false);
        when(houseMembers.existsByAccountAccountIdAndStatusAndRole(11L, MemberStatus.ACTIVE, MemberRole.OWNER)).thenReturn(true);

        var tokens = authService.login(new AuthRequests.Login("owner@example.com", RAW_PASSWORD), "WEB");
        assertThat(tokens.accessToken()).isEqualTo("jwt-11");
    }

    @Test
    void webAllowsOwnerWhoIsAlsoMemberOfAnotherHouse() {
        activeAccount(12L, "owner-member@example.com", SystemRole.USER);
        when(houseMembers.existsByAccountAccountIdAndStatusAndRole(12L, MemberStatus.ACTIVE, MemberRole.MEMBER)).thenReturn(true);
        when(houseMembers.existsByAccountAccountIdAndStatusAndRole(12L, MemberStatus.ACTIVE, MemberRole.OWNER)).thenReturn(true);

        var tokens = authService.login(new AuthRequests.Login("owner-member@example.com", RAW_PASSWORD), "WEB");
        assertThat(tokens.accessToken()).isEqualTo("jwt-12");
    }

    @Test
    void webAllowsAdminAccount() {
        activeAccount(13L, "admin@example.com", SystemRole.ADMIN);

        var tokens = authService.login(new AuthRequests.Login("admin@example.com", RAW_PASSWORD), "WEB");
        assertThat(tokens.accessToken()).isEqualTo("jwt-13");
    }

    @Test
    void webAllowsNewUserWithoutHouseYet() {
        activeAccount(14L, "newuser@example.com", SystemRole.USER);
        when(houseMembers.existsByAccountAccountIdAndStatusAndRole(14L, MemberStatus.ACTIVE, MemberRole.MEMBER)).thenReturn(false);
        when(houseMembers.existsByAccountAccountIdAndStatusAndRole(14L, MemberStatus.ACTIVE, MemberRole.OWNER)).thenReturn(false);

        var tokens = authService.login(new AuthRequests.Login("newuser@example.com", RAW_PASSWORD), "WEB");
        assertThat(tokens.accessToken()).isEqualTo("jwt-14");
    }

    @Test
    void mobileBlocksAdminAccount() {
        activeAccount(20L, "admin@example.com", SystemRole.ADMIN);

        assertThatThrownBy(() -> authService.login(new AuthRequests.Login("admin@example.com", RAW_PASSWORD), "MOBILE"))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> {
                    ApiException apiEx = (ApiException) ex;
                    assertThat(apiEx.status()).isEqualTo(HttpStatus.FORBIDDEN);
                    assertThat(apiEx.code()).isEqualTo("ADMIN_WEB_ONLY");
                });
    }

    @Test
    void mobileAllowsMemberAccount() {
        activeAccount(21L, "member@example.com", SystemRole.USER);
        when(houseMembers.existsByAccountAccountIdAndStatusAndRole(21L, MemberStatus.ACTIVE, MemberRole.MEMBER)).thenReturn(true);
        when(houseMembers.existsByAccountAccountIdAndStatusAndRole(21L, MemberStatus.ACTIVE, MemberRole.OWNER)).thenReturn(false);

        var tokens = authService.login(new AuthRequests.Login("member@example.com", RAW_PASSWORD), "MOBILE");
        assertThat(tokens.accessToken()).isEqualTo("jwt-21");
    }

    @Test
    void mobileAllowsOwnerAccount() {
        activeAccount(22L, "owner@example.com", SystemRole.USER);
        when(houseMembers.existsByAccountAccountIdAndStatusAndRole(22L, MemberStatus.ACTIVE, MemberRole.MEMBER)).thenReturn(false);
        when(houseMembers.existsByAccountAccountIdAndStatusAndRole(22L, MemberStatus.ACTIVE, MemberRole.OWNER)).thenReturn(true);

        var tokens = authService.login(new AuthRequests.Login("owner@example.com", RAW_PASSWORD), "MOBILE");
        assertThat(tokens.accessToken()).isEqualTo("jwt-22");
    }
}
