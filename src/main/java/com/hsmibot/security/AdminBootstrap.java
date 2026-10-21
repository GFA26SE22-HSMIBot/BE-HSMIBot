package com.hsmibot.security;

import com.hsmibot.account.entity.*;
import com.hsmibot.account.repository.AccountRepository;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import jakarta.persistence.EntityManager;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.Locale;

/** Production startup invariant: one configured, active admin with fixed credentials. */
@Component
@Profile("!test & !postgres-test")
public class AdminBootstrap implements ApplicationRunner {
    private final AccountRepository accounts;
    private final PasswordEncoder passwords;
    private final Environment environment;
    private final EntityManager entityManager;
    private final Clock clock;
    public AdminBootstrap(AccountRepository accounts, PasswordEncoder passwords, Environment environment,
                          EntityManager entityManager, Clock clock) {
        this.accounts = accounts; this.passwords = passwords; this.environment = environment;
        this.entityManager = entityManager; this.clock = clock;
    }
    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        String email = required("HSMIBOT_ADMIN_EMAIL").strip().toLowerCase(Locale.ROOT);
        String password = required("HSMIBOT_ADMIN_PASSWORD");
        if (email.length() > 255 || !email.matches("[^\\s@]+@[^\\s@]+\\.[^\\s@]+"))
            throw new IllegalStateException("Invalid HSMIBOT_ADMIN_EMAIL");
        if (password.getBytes(StandardCharsets.UTF_8).length > 72)
            throw new IllegalStateException("Admin password must not exceed 72 UTF-8 bytes (BCrypt limit)");
        // Serialize concurrent first starts even when no admin row exists yet.
        entityManager.createNativeQuery("SELECT pg_advisory_xact_lock(49020261021)").getSingleResult();
        var admins = accounts.lockAdmins();
        if (!admins.isEmpty()) {
            var admin = admins.getFirst();
            if (admins.size() != 1 || !email.equals(admin.getEmail()) || admin.getPasswordHash() == null
                || !passwords.matches(password, admin.getPasswordHash())
                || admin.getStatus() != AccountStatus.ACTIVE || admin.getEmailVerifiedAt() == null)
                throw new IllegalStateException("Configured admin does not match the existing active admin; startup stopped");
            return;
        }
        if (accounts.existsByEmail(email))
            throw new IllegalStateException("Configured admin email belongs to an existing USER; startup stopped");
        var admin = new Account();
        admin.setEmail(email); admin.setPasswordHash(passwords.encode(password));
        admin.setFullName("System Administrator"); admin.setSystemRole(SystemRole.ADMIN);
        admin.setStatus(AccountStatus.ACTIVE); admin.setEmailVerifiedAt(clock.instant());
        admin.setCreatedAt(LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC));
        admin.setUpdatedAt(admin.getCreatedAt());
        accounts.saveAndFlush(admin);
    }
    private String required(String key) {
        String value = environment.getProperty(key);
        if (value == null || value.isBlank()) throw new IllegalStateException("Missing " + key);
        return value;
    }
}
