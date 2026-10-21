package com.hsmibot.auth;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.test.context.*;
import java.sql.*;
import java.util.UUID;

/**
 * Opt-in PostgreSQL run. Creates/drops only a unique test schema; never migrates public.
 * PG_AUTH_TEST_URL, PG_AUTH_TEST_USERNAME, PG_AUTH_TEST_PASSWORD configure the database.
 */
@ActiveProfiles(value = "postgres-test", inheritProfiles = false)
@EnabledIfEnvironmentVariable(named = "PG_AUTH_TEST_URL", matches = ".+")
class PostgresAuthIntegrationTest extends AuthIntegrationTest {
    @org.springframework.beans.factory.annotation.Autowired jakarta.persistence.EntityManager entityManager;
    @org.springframework.beans.factory.annotation.Autowired org.springframework.transaction.PlatformTransactionManager manager;

    @org.junit.jupiter.api.Test void startupBootstrapAndDatabaseUniqueness() {
        var env = new org.springframework.mock.env.MockEnvironment()
            .withProperty("HSMIBOT_ADMIN_EMAIL", "startup-admin@example.com")
            .withProperty("HSMIBOT_ADMIN_PASSWORD", "Test-admin-password-2026");
        var bootstrap = new com.hsmibot.security.AdminBootstrap(accounts, passwords, env, entityManager, java.time.Clock.systemUTC());
        new org.springframework.transaction.support.TransactionTemplate(manager).executeWithoutResult(tx -> {
            bootstrap.run(null); bootstrap.run(null);
            var admin = accounts.findByEmail("startup-admin@example.com").orElseThrow();
            org.assertj.core.api.Assertions.assertThat(admin.getSystemRole()).isEqualTo(com.hsmibot.account.entity.SystemRole.ADMIN);
        });
        try {
            org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                new org.springframework.transaction.support.TransactionTemplate(manager).executeWithoutResult(tx -> {
                    var other = new com.hsmibot.account.entity.Account();
                    other.setEmail("second-admin@example.com"); other.setFullName("Second");
                    other.setSystemRole(com.hsmibot.account.entity.SystemRole.ADMIN);
                    other.setStatus(com.hsmibot.account.entity.AccountStatus.ACTIVE);
                    other.setCreatedAt(java.time.LocalDateTime.now()); other.setUpdatedAt(other.getCreatedAt());
                    accounts.saveAndFlush(other);
                })).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        } finally {
            accounts.findByEmail("startup-admin@example.com").ifPresent(accounts::delete);
        }
    }

    private static final String SCHEMA = "auth_test_" + UUID.randomUUID().toString().replace("-", "");
    private static String env(String key, String fallback) {
        return System.getenv().getOrDefault(key, fallback);
    }
    private static Connection connect() throws SQLException {
        return DriverManager.getConnection(System.getenv("PG_AUTH_TEST_URL"),
            env("PG_AUTH_TEST_USERNAME", env("SUPABASE_DB_USERNAME", "postgres")), env("PG_AUTH_TEST_PASSWORD", env("SUPABASE_DB_PASSWORD", "")));
    }
    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) throws SQLException {
        try (var connection = connect(); var statement = connection.createStatement()) {
            statement.execute("CREATE SCHEMA " + SCHEMA);
        }
        com.hsmibot.support.PostgresMigrationCompatibility.prepare(System.getenv("PG_AUTH_TEST_URL"), env("PG_AUTH_TEST_USERNAME", env("SUPABASE_DB_USERNAME", "postgres")), env("PG_AUTH_TEST_PASSWORD", env("SUPABASE_DB_PASSWORD", "")), SCHEMA);
        String url = System.getenv("PG_AUTH_TEST_URL");
        properties.add("spring.datasource.url", () -> url + (url.contains("?") ? "&" : "?") + "currentSchema=" + SCHEMA);
        properties.add("spring.datasource.username", () -> env("PG_AUTH_TEST_USERNAME", env("SUPABASE_DB_USERNAME", "postgres")));
        properties.add("spring.datasource.password", () -> env("PG_AUTH_TEST_PASSWORD", env("SUPABASE_DB_PASSWORD", "")));
        properties.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        properties.add("spring.flyway.schemas", () -> SCHEMA);
        properties.add("spring.flyway.enabled", () -> true);
        properties.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
        properties.add("app.auth.jwt-secret", () -> "dGVzdC1vbmx5LWtleS0zMi1ieXRlcy1ub3QtZm9yLXByb2R1Y3Rpb24=");
        properties.add("app.auth.cookie-secure", () -> false);
        properties.add("app.identity.otp-secret", () -> "dGVzdC1vbmx5LW90cC1rZXktMzItYnl0ZXMtbm90LXByb2R1Y3Rpb24=");
        properties.add("app.identity.google-client-ids", () -> "test-web-client-id");
        properties.add("app.identity.mail-from", () -> "test@example.com");
        properties.add("logging.level.root", () -> "WARN");
        properties.add("debug", () -> false);
    }
    @AfterAll
    static void cleanup() throws SQLException {
        try (var connection = connect(); var statement = connection.createStatement()) {
            statement.execute("DROP SCHEMA " + SCHEMA + " CASCADE");
        }
    }
}
