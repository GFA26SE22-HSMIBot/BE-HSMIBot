package com.hsmibot.migration;

import com.hsmibot.support.PostgresMigrationCompatibility;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Exercises a clean V1-to-latest chain and the final mission-only/sample-data migrations. */
@EnabledIfEnvironmentVariable(named = "PG_AUTH_TEST_URL", matches = ".+")
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class PostgresFinalMigrationIntegrationTest {
    private static final String SCHEMA = "fmig_" + UUID.randomUUID().toString().replace("-", "");
    private static final String NEIGHBOR_SCHEMA = "near_" + UUID.randomUUID().toString().replace("-", "");
    private static final String LOCATIONS = "filesystem:src/main/resources/db/migration";
    private static String url() { return System.getenv("PG_AUTH_TEST_URL"); }
    private static String env(String key, String fallback) { return System.getenv().getOrDefault(key, fallback); }
    private static String user() { return env("PG_AUTH_TEST_USERNAME", env("SUPABASE_DB_USERNAME", "postgres")); }
    private static String password() { return env("PG_AUTH_TEST_PASSWORD", env("SUPABASE_DB_PASSWORD", "")); }
    private static Connection connect() throws SQLException { return DriverManager.getConnection(url(), user(), password()); }
    private static Flyway flyway() {
        return Flyway.configure().dataSource(url(), user(), password()).schemas(SCHEMA).defaultSchema(SCHEMA)
                .locations(LOCATIONS).cleanDisabled(true).baselineOnMigrate(false).load();
    }

    @AfterAll
    static void dropTestSchema() throws SQLException {
        try (var c = connect(); var s = c.createStatement()) {
            s.execute("DROP SCHEMA IF EXISTS " + SCHEMA + " CASCADE");
            s.execute("DROP SCHEMA IF EXISTS " + NEIGHBOR_SCHEMA + " CASCADE");
        }
    }

    @Test
    @Order(2)
    void finalMigrationsValidateArchiveAndPreserveConsistentSeedData() throws Exception {
        try (var c = connect(); var s = c.createStatement()) {
            s.execute("CREATE SCHEMA " + NEIGHBOR_SCHEMA);
            s.execute("CREATE TABLE " + NEIGHBOR_SCHEMA + ".map(status text, CONSTRAINT ck_map_metadata CHECK(status='READY'))");
            s.execute("CREATE SCHEMA " + SCHEMA);
        }
        PostgresMigrationCompatibility.prepare(url(), user(), password(), SCHEMA);
        flyway().migrate();
        var f = flyway();
        assertThat(f.validateWithResult().validationSuccessful).isTrue();
        assertThat(f.info().pending()).as("migrated to the latest packaged version").isEmpty();

        try (var c = connect(); var s = c.createStatement()) {
            assertThat(scalar(s, "SELECT count(*) FROM " + SCHEMA + ".flyway_schema_history WHERE version IN ('45','46','47') AND success")).isEqualTo(3);
            String archive = SCHEMA + "_legacy_v45";
            assertThat(scalar(s, "SELECT count(*) FROM information_schema.tables WHERE table_schema='" + archive + "' AND table_name IN ('workflow_run','gateway_command','gateway_message','web_push_subscription','push_delivery','schedule_outbox')")).isEqualTo(6);
            assertThat(scalar(s, "SELECT count(*) FROM information_schema.columns WHERE table_schema='" + SCHEMA + "' AND table_name='gateway_message' AND column_name IN ('created_at','updated_at')")).isEqualTo(2);

            String mapConstraint = text(s, "SELECT pg_get_constraintdef(oid) FROM pg_catalog.pg_constraint WHERE conname='ck_map_metadata' AND conrelid='" + SCHEMA + ".map'::regclass");
            assertThat(mapConstraint).contains("READY", "INACTIVE", "25000000");
            for (String index : new String[]{"ix_map_house_status", "ix_zone_map_status", "ix_endpoint_map", "ix_endpoint_group_map", "ix_robot_current_map", "ix_mission_event_detected_zone"}) {
                assertThat(scalar(s, "SELECT count(*) FROM pg_catalog.pg_indexes WHERE schemaname='" + SCHEMA + "' AND indexname='" + index + "'")).as(index).isEqualTo(1);
            }

            assertThat(scalar(s, "SELECT count(*) FROM " + SCHEMA + ".account WHERE email IN ('demo.owner@example.test','demo.member@example.test','demo.second-owner@example.test')")).isEqualTo(3);
            assertThat(scalar(s, "SELECT count(*) FROM " + SCHEMA + ".house WHERE description LIKE '%[seed:hsmibot-v47:%'")).isEqualTo(2);
            assertThat(scalar(s, "SELECT count(*) FROM " + SCHEMA + ".map WHERE bundle_key IN ('00000000-0000-0000-0000-000000000101','00000000-0000-0000-0000-000000000102')")).isEqualTo(2);
            assertThat(scalar(s, "SELECT count(*) FROM " + SCHEMA + ".robot WHERE serial_number IN ('HSMI-DEMO-001','HSMI-DEMO-002')")).isEqualTo(2);
            assertThat(scalar(s, "SELECT count(*) FROM " + SCHEMA + ".mission_event WHERE idempotency_key IN ('demo-event-normal-001','demo-event-001')")).isEqualTo(2);
            assertThat(scalar(s, "SELECT count(*) FROM " + SCHEMA + ".alert WHERE dedupe_key='demo-alert-smoke-001'")).isEqualTo(1);
            assertThat(scalar(s, "SELECT count(*) FROM " + SCHEMA + ".alert_recipient ar JOIN " + SCHEMA + ".alert a USING(alert_id) JOIN " + SCHEMA + ".house_member hm ON hm.house_member_id=ar.house_member_id WHERE a.dedupe_key='demo-alert-smoke-001' AND hm.house_id<>a.house_id")).isZero();
            assertThat(scalar(s, "SELECT count(*) FROM " + SCHEMA + ".media md JOIN " + SCHEMA + ".alert a ON a.alert_id=md.alert_id JOIN " + SCHEMA + ".mission_event e ON e.mission_event_id=md.mission_event_id WHERE md.file_name='demo-smoke-evidence.jpg' AND a.mission_event_id<>e.mission_event_id")).isZero();
        }

        // Execute the seed logic itself again; Flyway's already-applied status is not an idempotency test.
        String seedSql = Files.readString(Path.of("src/main/resources/db/migration/V47__seed_sample_project_data.sql"));
        try (var c = connect(); var s = c.createStatement()) {
            long before = scalar(s, "SELECT count(*) FROM " + SCHEMA + ".account")
                    + scalar(s, "SELECT count(*) FROM " + SCHEMA + ".house")
                    + scalar(s, "SELECT count(*) FROM " + SCHEMA + ".mission_event")
                    + scalar(s, "SELECT count(*) FROM " + SCHEMA + ".alert_recipient");
            s.execute("SET search_path TO \"" + SCHEMA + "\"");
            s.execute(seedSql);
            long after = scalar(s, "SELECT count(*) FROM " + SCHEMA + ".account")
                    + scalar(s, "SELECT count(*) FROM " + SCHEMA + ".house")
                    + scalar(s, "SELECT count(*) FROM " + SCHEMA + ".mission_event")
                    + scalar(s, "SELECT count(*) FROM " + SCHEMA + ".alert_recipient");
            assertThat(after).isEqualTo(before);
        }
    }

    @Test
    @Order(1)
    void v46RejectsInvalidLegacyMapWithoutRewritingIt() throws Exception {
        String badSchema = "fmigbad_" + UUID.randomUUID().toString().replace("-", "");
        try (var c = connect(); var s = c.createStatement()) { s.execute("CREATE SCHEMA " + badSchema); }
        try {
            PostgresMigrationCompatibility.prepare(url(), user(), password(), badSchema);
            Flyway.configure().dataSource(url(), user(), password()).schemas(badSchema).defaultSchema(badSchema)
                    .locations(LOCATIONS).target("45").cleanDisabled(true).load().migrate();
            try (var c = connect()) {
                c.setAutoCommit(false);
                try (var s = c.createStatement()) {
                    s.execute("SET search_path TO \"" + badSchema + "\"");
                    s.execute("SET CONSTRAINTS ALL DEFERRED");
                    s.execute("INSERT INTO account(email,password_hash,full_name,status,email_verified_at,system_role,created_at,updated_at) VALUES ('v46.invalid.map@example.test','test-hash','V46 Test Owner','ACTIVE',CURRENT_TIMESTAMP,'USER',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)");
                    s.execute("INSERT INTO house(owner_account_id,house_name,status,created_at,updated_at) SELECT account_id,'V46 Test House','ACTIVE',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP FROM account WHERE email='v46.invalid.map@example.test'");
                    s.execute("INSERT INTO house_member(house_id,account_id,role,nickname,display_name,status,joined_at,created_at,updated_at) SELECT h.house_id,a.account_id,'OWNER','Owner','V46 Test Owner','ACTIVE',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP FROM house h JOIN account a ON a.account_id=h.owner_account_id WHERE h.house_name='V46 Test House'");
                    s.execute("ALTER TABLE map DROP CONSTRAINT ck_map_metadata");
                    s.execute("INSERT INTO map(house_id,map_name,map_version,map_type,status,resolution,origin_x,origin_y,origin_yaw,width,height,floor_number,room_number,robot_map_key,frame_id,bundle_key,created_at,updated_at) " +
                            "SELECT h.house_id,'Invalid legacy map','test','OCCUPANCY','BROKEN',0.05,0,0,0,10,10,1,1,'v46-invalid-map','map','00000000-0000-0000-0000-000000000901',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP FROM house h WHERE h.house_name='V46 Test House'");
                }
                c.commit();
            }

            var latest = Flyway.configure().dataSource(url(), user(), password()).schemas(badSchema).defaultSchema(badSchema)
                    .locations(LOCATIONS).cleanDisabled(true).load();
            assertThatThrownBy(latest::migrate).hasStackTraceContaining("unsupported status");
            try (var c = connect(); var s = c.createStatement()) {
                assertThat(scalar(s, "SELECT count(*) FROM \"" + badSchema + "\".map WHERE status='BROKEN' AND map_name='Invalid legacy map'")).isEqualTo(1);
                assertThat(scalar(s, "SELECT count(*) FROM \"" + badSchema + "\".flyway_schema_history WHERE version='46' AND success")).isZero();
            }
        } finally {
            try (var c = connect(); var s = c.createStatement()) { s.execute("DROP SCHEMA IF EXISTS " + badSchema + " CASCADE"); }
        }
    }

    private static long scalar(Statement s, String sql) throws SQLException {
        try (ResultSet r = s.executeQuery(sql)) { assertThat(r.next()).isTrue(); return r.getLong(1); }
    }

    private static String text(Statement s, String sql) throws SQLException {
        try (ResultSet r = s.executeQuery(sql)) { assertThat(r.next()).isTrue(); return r.getString(1); }
    }
}
