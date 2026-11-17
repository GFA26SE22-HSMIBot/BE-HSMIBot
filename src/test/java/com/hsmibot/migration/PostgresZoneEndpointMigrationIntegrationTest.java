package com.hsmibot.migration;

import com.hsmibot.support.PostgresMigrationCompatibility;
import com.hsmibot.support.RepositoryMigrations;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import java.sql.*;
import java.util.UUID;
import static org.assertj.core.api.Assertions.*;

/** V51–V55 on a fresh schema of the explicitly named test database (V47 seed data), dropped afterwards. */
@EnabledIfEnvironmentVariable(named = "PG_AUTH_TEST_URL", matches = ".+")
class PostgresZoneEndpointMigrationIntegrationTest {
    private static String url() { return System.getenv("PG_AUTH_TEST_URL"); }
    private static String env(String key, String fallback) { return System.getenv().getOrDefault(key, fallback); }
    private static String user() { return env("PG_AUTH_TEST_USERNAME", env("SUPABASE_DB_USERNAME", "postgres")); }
    private static String password() { return env("PG_AUTH_TEST_PASSWORD", env("SUPABASE_DB_PASSWORD", "")); }

    @Test void zoneEndpointOrderAndMediaStorageConstraintsHoldOnPostgres() throws Exception {
        String schema = "zep_" + UUID.randomUUID().toString().replace("-", "");
        try (var c = DriverManager.getConnection(url(), user(), password()); var s = c.createStatement()) {
            s.execute("CREATE SCHEMA " + schema);
            try {
                PostgresMigrationCompatibility.prepare(url(), user(), password(), schema);
                var flyway = Flyway.configure().dataSource(url(), user(), password()).schemas(schema).defaultSchema(schema)
                        .locations("filesystem:src/main/resources/db/migration").cleanDisabled(true).baselineOnMigrate(false).load();
                flyway.migrate();
                assertThat(flyway.validateWithResult().validationSuccessful).isTrue();
                // The chain must reach the repository head, not the head of the day this was written:
                // the V51-V55 constraints below are then checked against the schema as it ships today.
                assertThat(flyway.info().current().getVersion().getVersion()).isEqualTo(RepositoryMigrations.head());
                s.execute("SET search_path TO \"" + schema + "\"");

                String living = "(SELECT zone_id FROM zone WHERE zone_key='LIVING_ROOM')";
                String stair = "(SELECT zone_id FROM zone WHERE zone_key='STAIR_SPEED')";
                assertThat(s.executeUpdate("UPDATE endpoint SET zone_id=" + living + ",zone_sequence_no=1 WHERE endpoint_key='LIVING_WAYPOINT'")).isEqualTo(1);
                rejected(s, "UPDATE endpoint SET zone_id=" + living + ",zone_sequence_no=2 WHERE endpoint_key='SECOND_PARK'", "23503", "fk_endpoint_zone"); // other Map
                rejected(s, "UPDATE endpoint SET zone_id=" + living + ",zone_sequence_no=1 WHERE endpoint_key='HOME_CHARGER'", "23505", "uq_endpoint_zone_sequence");
                rejected(s, "UPDATE endpoint SET zone_id=" + living + ",zone_sequence_no=NULL WHERE endpoint_key='HOME_CHARGER'", "23514", "ck_endpoint_zone_sequence");
                rejected(s, "UPDATE endpoint SET zone_id=NULL,zone_sequence_no=2 WHERE endpoint_key='HOME_CHARGER'", "23514", "ck_endpoint_zone_sequence");
                rejected(s, "UPDATE endpoint SET zone_id=" + living + ",zone_sequence_no=0 WHERE endpoint_key='HOME_CHARGER'", "23514", "ck_endpoint_zone_sequence");
                assertThat(s.executeUpdate("UPDATE endpoint SET zone_id=" + stair + ",zone_sequence_no=1 WHERE endpoint_key='HOME_CHARGER'")).isEqualTo(1);
                // The database refuses to orphan the link; MappingService.deleteZone unlinks the Endpoints first.
                rejected(s, "DELETE FROM zone WHERE zone_key='STAIR_SPEED'", "23503", "fk_endpoint_zone");
                assertThat(s.executeUpdate("UPDATE endpoint SET zone_id=NULL,zone_sequence_no=NULL WHERE endpoint_key='HOME_CHARGER'")).isEqualTo(1);
                assertThat(s.executeUpdate("DELETE FROM zone WHERE zone_key='STAIR_SPEED'")).isEqualTo(1);

                rejected(s, "UPDATE media SET storage_provider='S3' WHERE file_name='demo-smoke-evidence.jpg'", "23514", "ck_media_storage_provider");
                assertThat(s.executeUpdate("UPDATE media SET storage_provider='LOCAL_VPS',storage_sha256='" + "a".repeat(64)
                        + "',storage_size_bytes=10 WHERE file_name='demo-smoke-evidence.jpg'")).isEqualTo(1);
            } finally {
                s.execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
                s.execute("DROP SCHEMA IF EXISTS " + schema + "_legacy_v45 CASCADE");
            }
        }
    }

    private static void rejected(Statement s, String sql, String state, String constraint) {
        assertThatThrownBy(() -> s.executeUpdate(sql)).as(sql).isInstanceOfSatisfying(SQLException.class, e -> {
            assertThat(e.getSQLState()).isEqualTo(state);
            assertThat(e.getMessage()).contains(constraint);
        });
    }
}
