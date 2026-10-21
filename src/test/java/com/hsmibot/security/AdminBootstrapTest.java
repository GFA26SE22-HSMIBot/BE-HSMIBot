package com.hsmibot.security;

import com.hsmibot.account.entity.*;
import com.hsmibot.account.repository.AccountRepository;
import com.hsmibot.auth.service.AuthService;
import com.hsmibot.auth.dto.AuthRequests;
import com.hsmibot.auth.config.AuthProperties;
import com.hsmibot.auth.repository.RefreshTokenRepository;
import com.hsmibot.auth.service.JwtService;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import org.junit.jupiter.api.*;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import java.time.*;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class AdminBootstrapTest {
    AccountRepository accounts = mock(AccountRepository.class);
    EntityManager em = mock(EntityManager.class);
    BCryptPasswordEncoder encoder = new BCryptPasswordEncoder(4);
    MockEnvironment env = new MockEnvironment().withProperty("HSMIBOT_ADMIN_EMAIL", "ADMIN@example.com")
        .withProperty("HSMIBOT_ADMIN_PASSWORD", "Example-password-2026");
    Clock clock = Clock.fixed(Instant.parse("2026-10-21T00:00:00Z"), ZoneOffset.UTC);
    AdminBootstrap bootstrap = new AdminBootstrap(accounts, encoder, env, em, clock);
    @BeforeEach void lock() {
        Query query = mock(Query.class);
        when(em.createNativeQuery(anyString())).thenReturn(query);
        when(accounts.lockAdmins()).thenReturn(List.of());
    }
    Account admin() {
        Account a = new Account(); a.setAccountId(1L); a.setEmail("admin@example.com");
        a.setSystemRole(SystemRole.ADMIN); a.setStatus(AccountStatus.ACTIVE);
        a.setEmailVerifiedAt(clock.instant()); a.setPasswordHash(encoder.encode("Example-password-2026"));
        return a;
    }
    @Test void createsVerifiedAdminWithHashedPassword() {
        bootstrap.run(null);
        var capture = org.mockito.ArgumentCaptor.forClass(Account.class);
        verify(accounts).saveAndFlush(capture.capture());
        Account a = capture.getValue();
        assertThat(a.getEmail()).isEqualTo("admin@example.com");
        assertThat(a.getSystemRole()).isEqualTo(SystemRole.ADMIN);
        assertThat(a.getStatus()).isEqualTo(AccountStatus.ACTIVE);
        assertThat(a.getEmailVerifiedAt()).isEqualTo(clock.instant());
        assertThat(encoder.matches("Example-password-2026", a.getPasswordHash())).isTrue();
    }
    @Test void shortAdminPasswordIsAccepted() {
        env.setProperty("HSMIBOT_ADMIN_PASSWORD", "1");
        bootstrap.run(null);
        var capture = org.mockito.ArgumentCaptor.forClass(Account.class);
        verify(accounts).saveAndFlush(capture.capture());
        assertThat(encoder.matches("1", capture.getValue().getPasswordHash())).isTrue();
    }
    @Test void bcryptByteLimitIsStillEnforced() {
        env.setProperty("HSMIBOT_ADMIN_PASSWORD", "é".repeat(37));
        assertThatThrownBy(() -> bootstrap.run(null)).hasMessageContaining("72 UTF-8 bytes");
        verify(accounts, never()).saveAndFlush(any());
    }
    @Test void restartDoesNotRewriteCredentials() {
        when(accounts.lockAdmins()).thenReturn(List.of(admin()));
        bootstrap.run(null); verify(accounts, never()).saveAndFlush(any());
    }
    @Test void mismatchedConfigStopsStartup() {
        when(accounts.lockAdmins()).thenReturn(List.of(admin()));
        env.setProperty("HSMIBOT_ADMIN_PASSWORD", "Different-password-2026");
        assertThatThrownBy(() -> bootstrap.run(null)).hasMessageContaining("does not match");
        verify(accounts, never()).saveAndFlush(any());
    }
    @Test void existingUserIsNeverPromoted() {
        when(accounts.existsByEmail("admin@example.com")).thenReturn(true);
        assertThatThrownBy(() -> bootstrap.run(null)).hasMessageContaining("existing USER");
    }
    @Test void missingConfigStopsStartup() {
        env.setProperty("HSMIBOT_ADMIN_PASSWORD", "");
        assertThatThrownBy(() -> bootstrap.run(null)).hasMessageContaining("Missing HSMIBOT_ADMIN_PASSWORD");
    }
    @Test void adminCannotUseMobileOrGoogleOrChangePassword() {
        Account a = admin();
        when(accounts.lockByEmail(a.getEmail())).thenReturn(Optional.of(a));
        when(accounts.lockById(1L)).thenReturn(Optional.of(a));
        AuthService auth = new AuthService(accounts, mock(RefreshTokenRepository.class), encoder,
            mock(JwtService.class), new AuthProperties(null,null,null,Duration.ofDays(7),false,null,List.of()), clock);
        assertThatThrownBy(() -> auth.login(new AuthRequests.Login(a.getEmail(), "Example-password-2026"), "MOBILE"))
            .hasMessageContaining("chỉ được đăng nhập trên web");
        assertThatThrownBy(() -> auth.googleSession(1L,"WEB")).hasMessageContaining("cấu hình hệ thống");
        assertThatThrownBy(() -> auth.changePassword(1L,null)).hasMessageContaining("cấu hình hệ thống");
    }
    @Test void webLoginSucceedsAndMobileRefreshIsRejected() {
        Account a = admin();
        var tokens = mock(RefreshTokenRepository.class);
        var jwt = mock(JwtService.class);
        when(accounts.lockByEmail(a.getEmail())).thenReturn(Optional.of(a));
        when(accounts.lockById(1L)).thenReturn(Optional.of(a));
        when(jwt.issue(1L)).thenReturn("web-access");
        AuthService auth = new AuthService(accounts, tokens, encoder, jwt,
            new AuthProperties(null,null,Duration.ofMinutes(15),Duration.ofDays(7),false,null,List.of()), clock);
        org.springframework.test.util.ReflectionTestUtils.setField(auth,"entityManager",em);
        assertThat(auth.login(new AuthRequests.Login(a.getEmail(), "Example-password-2026"), "WEB").accessToken()).isEqualTo("web-access");
        String raw = "a".repeat(43);
        var token = new com.hsmibot.auth.entity.RefreshToken();
        token.setAccount(a); token.setClientType("MOBILE"); token.setExpiresAt(clock.instant().plusSeconds(600));
        when(tokens.findByTokenHash(AuthService.hash(raw))).thenReturn(Optional.of(token));
        assertThatThrownBy(() -> auth.refresh(raw,"MOBILE")).hasMessageContaining("chỉ được đăng nhập trên web");
    }

}
