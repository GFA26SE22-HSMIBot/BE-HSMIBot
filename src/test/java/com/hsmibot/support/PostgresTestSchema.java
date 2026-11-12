package com.hsmibot.support;

import org.springframework.test.context.DynamicPropertyRegistry;
import java.sql.*;
import java.util.UUID;

/**
 * Opt-in PostgreSQL schema for an H2 integration test subclass: one unique schema, full Flyway
 * chain, Hibernate validate, then DROP. Never touches public or any existing schema.
 * PG_AUTH_TEST_URL, PG_AUTH_TEST_USERNAME, PG_AUTH_TEST_PASSWORD configure the database.
 */
public final class PostgresTestSchema {
    private PostgresTestSchema() {}
    private static String env(String key, String fallback) { return System.getenv().getOrDefault(key, fallback); }
    private static String user() { return env("PG_AUTH_TEST_USERNAME", env("SUPABASE_DB_USERNAME", "postgres")); }
    private static String password() { return env("PG_AUTH_TEST_PASSWORD", env("SUPABASE_DB_PASSWORD", "")); }
    private static Connection connect() throws SQLException {
        return DriverManager.getConnection(System.getenv("PG_AUTH_TEST_URL"), user(), password());
    }
    public static String name(String prefix) { return prefix + "_" + UUID.randomUUID().toString().replace("-", ""); }
    public static void register(DynamicPropertyRegistry properties, String schema) throws SQLException {
        try (var connection = connect(); var statement = connection.createStatement()) {
            statement.execute("CREATE SCHEMA " + schema);
        }
        PostgresMigrationCompatibility.prepare(System.getenv("PG_AUTH_TEST_URL"), user(), password(), schema);
        String url = System.getenv("PG_AUTH_TEST_URL");
        properties.add("spring.datasource.url", () -> url + (url.contains("?") ? "&" : "?") + "currentSchema=" + schema);
        properties.add("spring.datasource.username", PostgresTestSchema::user);
        properties.add("spring.datasource.password", PostgresTestSchema::password);
        properties.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        properties.add("spring.flyway.schemas", () -> schema);
        properties.add("spring.flyway.enabled", () -> true);
        properties.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
        properties.add("app.auth.jwt-secret", () -> "dGVzdC1vbmx5LWtleS0zMi1ieXRlcy1ub3QtZm9yLXByb2R1Y3Rpb24=");
        properties.add("app.auth.cookie-secure", () -> false);
        properties.add("app.identity.otp-secret", () -> "dGVzdC1vbmx5LW90cC1rZXktMzItYnl0ZXMtbm90LXByb2R1Y3Rpb24=");
        properties.add("app.identity.google-client-ids", () -> "test-web-client-id");
        properties.add("app.identity.mail-from", () -> "test@example.com");
        properties.add("logging.level.root", () -> "WARN");
        // Same non-database runtime switches as the H2 'test' profile, so only the database differs.
        properties.add("app.face.cleanup-enabled", () -> false);
        properties.add("app.face.analysis.enabled", () -> false);
        properties.add("app.mapping.cleanup-enabled", () -> false);
        properties.add("app.media.storage-provider", () -> "LOCAL_VPS");
        properties.add("app.media.local.root", () -> "./target/test-media-storage-" + schema);
        properties.add("app.media.max-total-bytes", () -> 5368709120L);
        properties.add("app.media.min-free-bytes", () -> 0);
        properties.add("app.media.require-mount", () -> false);
        properties.add("app.media.max-concurrent-uploads", () -> 3);
        properties.add("app.workflow.recovery-enabled", () -> false);
        properties.add("app.media.capture.expiry.enabled", () -> false);
    }
    public static void drop(String schema) throws SQLException {
        try (var connection = connect(); var statement = connection.createStatement()) {
            statement.execute("DROP SCHEMA " + schema + " CASCADE");
        }
    }
}
