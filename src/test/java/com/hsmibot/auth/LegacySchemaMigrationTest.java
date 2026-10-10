package com.hsmibot.auth;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.core.io.ClassPathResource;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.*;
import java.util.UUID;
import static org.assertj.core.api.Assertions.*;

@EnabledIfEnvironmentVariable(named = "PG_AUTH_TEST_URL", matches = ".+")
class LegacySchemaMigrationTest {
    private static String user() { return System.getenv().getOrDefault("PG_AUTH_TEST_USERNAME", "postgres"); }
    private static String password() { return System.getenv().getOrDefault("PG_AUTH_TEST_PASSWORD", ""); }
    private Connection connection() throws SQLException {
        return DriverManager.getConnection(System.getenv("PG_AUTH_TEST_URL"), user(), password());
    }
    private Flyway flyway(String schema) {
        return Flyway.configure().dataSource(System.getenv("PG_AUTH_TEST_URL"), user(), password())
            .schemas(schema).defaultSchema(schema).baselineVersion("1").load();
    }
    private void legacy(Connection connection, String schema) throws Exception {
        try (var statement = connection.createStatement()) { statement.execute("CREATE SCHEMA " + schema); }
        connection.setSchema(schema);
        try (var in = new ClassPathResource("db/migration/V1__initial_schema.sql").getInputStream();
             var statement = connection.createStatement()) {
            statement.execute(new String(in.readAllBytes(), StandardCharsets.UTF_8));
            // Match the inspected database's existing but empty history table.
            statement.execute("""
                CREATE TABLE flyway_schema_history (
                    installed_rank integer NOT NULL PRIMARY KEY,
                    version varchar(50), description varchar(200) NOT NULL,
                    type varchar(20) NOT NULL, script varchar(1000) NOT NULL,
                    checksum integer, installed_by varchar(100) NOT NULL,
                    installed_on timestamp NOT NULL DEFAULT now(),
                    execution_time integer NOT NULL, success boolean NOT NULL
                )
                """);
            // Execute the actual preparation script, redirected only to this isolated test schema.
            String preparation = Files.readString(Path.of("scripts/prepare-legacy-baseline.sql"))
                .replace("public.", schema + ".").replace("'public'", "'" + schema + "'");
            statement.execute(preparation);
        }
    }
    private void insert(Connection c, String email) throws SQLException {
        try (var statement = c.prepareStatement("""
            INSERT INTO account(email, password_hash, full_name, status, username)
            VALUES (?, ?, 'Legacy account', 'ACTIVE', 'retained-legacy-name')
            """)) {
            statement.setString(1, email);
            statement.setString(2, new org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder().encode("password123"));
            statement.executeUpdate();
        }
    }
    private void drop(String schema) throws SQLException {
        try (var c = connection(); var statement = c.createStatement()) {
            statement.execute("DROP SCHEMA " + schema + " CASCADE");
        }
    }
    @Test void explicitBaselinePreservesLegacyAccountAndNormalizesEmail() throws Exception {
        String schema = "auth_test_" + UUID.randomUUID().toString().replace("-", "");
        try (var c = connection()) {
            legacy(c, schema);
            insert(c, " Legacy@Example.com ");
            var flyway = flyway(schema);
            flyway.baseline();
            flyway.migrate();
            try (var statement = c.createStatement(); var rows = statement.executeQuery("SELECT email, username FROM account")) {
                assertThat(rows.next()).isTrue();
                assertThat(rows.getString("email")).isEqualTo("legacy@example.com");
                assertThat(rows.getString("username")).isEqualTo("retained-legacy-name");
                assertThat(rows.next()).isFalse();
            }
        } finally { drop(schema); }
    }
    @Test void duplicateEmailsAbortMigrationWithoutChangingLegacyData() throws Exception {
        String schema = "auth_test_" + UUID.randomUUID().toString().replace("-", "");
        try (var c = connection()) {
            legacy(c, schema);
            insert(c, " Legacy@Example.com "); insert(c, "legacy@example.com");
            var flyway = flyway(schema);
            flyway.baseline();
            assertThatThrownBy(flyway::migrate).hasMessageContaining("Duplicate normalized account emails");
            try (var statement = c.createStatement(); var rows = statement.executeQuery(
                "SELECT count(*) FROM account WHERE email = ' Legacy@Example.com '")) {
                rows.next(); assertThat(rows.getInt(1)).isEqualTo(1);
            }
            try (var statement = c.createStatement(); var rows = statement.executeQuery(
                "SELECT count(*) FROM information_schema.tables WHERE table_schema = '" + schema + "' AND table_name = 'refresh_token'")) {
                rows.next(); assertThat(rows.getInt(1)).isZero();
            }
        } finally { drop(schema); }
    }
}
