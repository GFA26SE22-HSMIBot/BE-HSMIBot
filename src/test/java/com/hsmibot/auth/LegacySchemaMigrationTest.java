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
    private static String user() { return System.getenv().getOrDefault("PG_AUTH_TEST_USERNAME", System.getenv().getOrDefault("SUPABASE_DB_USERNAME", "postgres")); }
    private static String password() { return System.getenv().getOrDefault("PG_AUTH_TEST_PASSWORD", System.getenv().getOrDefault("SUPABASE_DB_PASSWORD", "")); }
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
    /**
     * V47 (applied in production, checksum pinned by MigrationDiscoveryTest) seeds three demo USER
     * accounts on the way to head. They are legitimate, intentionally retained rows, so the legacy
     * assertions below identify their own accounts instead of assuming the table is otherwise empty,
     * and the seed itself is pinned here: exactly these three, USER, ACTIVE, owning no ADMIN.
     */
    private static final String DEMO_EMAILS =
        "'demo.member@example.test','demo.owner@example.test','demo.second-owner@example.test'";

    private void assertSeedIntact(Connection c) throws SQLException {
        try (var statement = c.createStatement(); var rows = statement.executeQuery(
            "SELECT string_agg(email, ',' ORDER BY email) FROM account WHERE email IN (" + DEMO_EMAILS + ")")) {
            rows.next();
            assertThat(rows.getString(1)).isEqualTo(
                "demo.member@example.test,demo.owner@example.test,demo.second-owner@example.test");
        }
        try (var statement = c.createStatement(); var rows = statement.executeQuery(
            "SELECT count(*) FROM account WHERE email IN (" + DEMO_EMAILS + ")"
                + " AND (system_role <> 'USER' OR status <> 'ACTIVE' OR email_verified_at IS NULL)")) {
            rows.next();
            assertThat(rows.getInt(1)).as("the demo seed stays USER, ACTIVE and verified").isZero();
        }
        try (var statement = c.createStatement(); var rows = statement.executeQuery(
            "SELECT count(*) FROM account WHERE system_role = 'ADMIN'")) {
            rows.next();
            assertThat(rows.getInt(1)).as("the seed never creates an ADMIN").isZero();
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
            try (var statement = c.createStatement(); var rows = statement.executeQuery(
                "SELECT email, username FROM account WHERE email NOT IN (" + DEMO_EMAILS + ")")) {
                assertThat(rows.next()).isTrue();
                assertThat(rows.getString("email")).isEqualTo("legacy@example.com");
                assertThat(rows.getString("username")).isEqualTo("retained-legacy-name");
                assertThat(rows.next()).as("the legacy account is still the only account the chain did not seed").isFalse();
            }
            assertSeedIntact(c);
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

    @Test void v3RequiresLegacyVerificationRevokesSessionsAndSupportsGoogleOnlyAccounts() throws Exception {
        String schema = "auth_test_" + UUID.randomUUID().toString().replace("-", "");
        try (var c = connection()) {
            legacy(c, schema); insert(c, "legacy@example.com");
            var v2 = Flyway.configure().dataSource(System.getenv("PG_AUTH_TEST_URL"), user(), password())
                .schemas(schema).defaultSchema(schema).baselineVersion("1").target("2").load();
            v2.baseline(); v2.migrate();
            try (var statement = c.createStatement()) {
                statement.execute("INSERT INTO refresh_token(account_id, token_hash, family_id, client_type, created_at, expires_at) "
                    + "SELECT account_id, '" + "a".repeat(64) + "', '" + UUID.randomUUID() + "', 'MOBILE', now(), now() + interval '7 days' FROM account");
            }
            Flyway.configure().dataSource(System.getenv("PG_AUTH_TEST_URL"), user(), password())
                .schemas(schema).defaultSchema(schema).target("3").load().migrate();
            try (var statement = c.createStatement()) {
                try (var rows = statement.executeQuery("SELECT email_verified_at, username, password_hash FROM account")) {
                    assertThat(rows.next()).isTrue(); assertThat(rows.getObject(1)).isNull();
                    assertThat(rows.getString(2)).isEqualTo("retained-legacy-name"); assertThat(rows.getString(3)).isNotNull();
                }
                try (var rows = statement.executeQuery("SELECT revoked_at FROM refresh_token")) {
                    assertThat(rows.next()).isTrue(); assertThat(rows.getObject(1)).isNotNull();
                }
                statement.execute("INSERT INTO account(email, full_name, status) VALUES ('google@example.com', 'Google User', 'ACTIVE')");
            }
        } finally { drop(schema); }
    }

    @Test void v4ConvertsLegacyStatesPreservesVerificationAndRestrictsValues() throws Exception {
        String schema = "auth_test_" + UUID.randomUUID().toString().replace("-", "");
        try (var c = connection()) {
            legacy(c, schema);
            var v3 = Flyway.configure().dataSource(System.getenv("PG_AUTH_TEST_URL"), user(), password())
                .schemas(schema).defaultSchema(schema).baselineVersion("1").target("3").load();
            v3.baseline(); v3.migrate();
            try (var statement = c.createStatement()) {
                statement.execute("INSERT INTO account(email, full_name, status, email_verified_at) VALUES "
                    + "('verified@example.com', 'Verified', 'ACTIVE', '2026-10-10T00:00:00Z'),"
                    + "('pending@example.com', 'Pending', 'ACTIVE', NULL),"
                    + "('disabled@example.com', 'Disabled', 'SUSPENDED', '2026-10-10T00:00:00Z')");
            }
            flyway(schema).migrate();
            try (var statement = c.createStatement(); var rows = statement.executeQuery(
                "SELECT email, status, email_verified_at FROM account WHERE email NOT IN (" + DEMO_EMAILS + ") ORDER BY email")) {
                assertThat(rows.next()).isTrue(); assertThat(rows.getString(1)).isEqualTo("disabled@example.com");
                assertThat(rows.getString(2)).isEqualTo("INACTIVE");
                assertThat(rows.getObject(3)).isNotNull();
                assertThat(rows.next()).isTrue(); assertThat(rows.getString(1)).isEqualTo("pending@example.com");
                assertThat(rows.getString(2)).isEqualTo("PENDING_VERIFICATION");
                assertThat(rows.getObject(3)).isNull();
                assertThat(rows.next()).isTrue(); assertThat(rows.getString(1)).isEqualTo("verified@example.com");
                assertThat(rows.getString(2)).isEqualTo("ACTIVE");
                assertThat(rows.getObject(3)).isNotNull();
                assertThat(rows.next()).as("V4 converted exactly the three accounts under test").isFalse();
            }
            assertSeedIntact(c);
            try (var statement = c.createStatement()) {
                assertThatThrownBy(() -> statement.execute("UPDATE account SET status = 'SUSPENDED'"))
                    .isInstanceOf(SQLException.class);
                assertThatThrownBy(() -> statement.execute("UPDATE account SET status = 'ACTIVE' WHERE email = 'pending@example.com'"))
                    .isInstanceOf(SQLException.class);
            }
        } finally { drop(schema); }
    }

    @Test void v4UnexpectedStatusAbortsWithoutChangingLegacyAccounts() throws Exception {
        String schema = "auth_test_" + UUID.randomUUID().toString().replace("-", "");
        try (var c = connection()) {
            legacy(c, schema); insert(c, "legacy@example.com");
            var v3 = Flyway.configure().dataSource(System.getenv("PG_AUTH_TEST_URL"), user(), password())
                .schemas(schema).defaultSchema(schema).baselineVersion("1").target("3").load();
            v3.baseline(); v3.migrate();
            try (var statement = c.createStatement()) {
                statement.execute("ALTER TABLE account DROP CONSTRAINT ck_account_status");
                statement.execute("UPDATE account SET status = 'UNKNOWN'");
            }
            assertThatThrownBy(() -> flyway(schema).migrate()).hasMessageContaining("requires review");
            try (var statement = c.createStatement(); var rows = statement.executeQuery("SELECT status FROM account")) {
                assertThat(rows.next()).isTrue(); assertThat(rows.getString(1)).isEqualTo("UNKNOWN");
            }
        } finally { drop(schema); }
    }
}
