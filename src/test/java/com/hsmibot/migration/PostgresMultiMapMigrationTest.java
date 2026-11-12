package com.hsmibot.migration;

import com.hsmibot.support.PostgresMigrationCompatibility;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import java.sql.*;
import java.util.*;
import static org.assertj.core.api.Assertions.*;

/**
 * V63 on legacy single-Map data (V47 seed plus fixtures inserted at V62) in a fresh schema of the explicitly named
 * test database, dropped afterwards: nothing is lost, an Active Map is set only when verified, ambiguous cases stay null.
 */
@EnabledIfEnvironmentVariable(named = "PG_AUTH_TEST_URL", matches = ".+")
class PostgresMultiMapMigrationTest {
    private static String url() { return System.getenv("PG_AUTH_TEST_URL"); }
    private static String env(String key, String fallback) { return System.getenv().getOrDefault(key, fallback); }
    private static String user() { return env("PG_AUTH_TEST_USERNAME", env("SUPABASE_DB_USERNAME", "postgres")); }
    private static String password() { return env("PG_AUTH_TEST_PASSWORD", env("SUPABASE_DB_PASSWORD", "")); }
    private static final List<String> TABLES = List.of("house", "map", "zone", "endpoint", "endpoint_group", "endpoint_group_member", "workflow", "robot", "mission");

    @Test void v63PreservesLegacyDataAndSetsOnlyVerifiedActiveMaps() throws Exception {
        String schema = "mm_" + UUID.randomUUID().toString().replace("-", "");
        try (var c = DriverManager.getConnection(url(), user(), password()); var s = c.createStatement()) {
            s.execute("CREATE SCHEMA " + schema);
            try {
                PostgresMigrationCompatibility.prepare(url(), user(), password(), schema);
                flyway(schema, "62").migrate();
                s.execute("SET search_path TO \"" + schema + "\"");

                long houseA = id(s, "SELECT house_id FROM house WHERE house_name='Demo Smart House'");
                long houseB = id(s, "SELECT house_id FROM house WHERE house_name='Demo Second House'");
                long mapA = id(s, "SELECT map_id FROM map WHERE house_id=" + houseA);
                long mapB = id(s, "SELECT map_id FROM map WHERE house_id=" + houseB);
                long robotA = id(s, "SELECT robot_id FROM robot WHERE serial_number='HSMI-DEMO-001'");
                long robotB = id(s, "SELECT robot_id FROM robot WHERE serial_number='HSMI-DEMO-002'");
                long houseC, houseD, mapD;
                c.setAutoCommit(false);
                // A: one READY Map, its Robot on it (verified). B: one READY Map but its Robot points at A's Map (ambiguous).
                s.executeUpdate("UPDATE map SET status='READY' WHERE map_id IN (" + mapA + "," + mapB + ")");
                s.executeUpdate("UPDATE robot SET current_map_id=" + mapA + " WHERE robot_id IN (" + robotA + "," + robotB + ")");
                s.executeUpdate(workflow(houseA, "SYSTEM_DIRECT_GOAL", "ACTIVE"));
                s.executeUpdate(workflow(houseB, "PATROL", "DRAFT"));
                // C: no Map at all. D: one Map, INACTIVE (not verifiable as the Robot's map).
                houseC = house(s, "c"); houseD = house(s, "d");
                s.executeUpdate(workflow(houseC, "PATROL", "DRAFT"));
                s.executeUpdate("INSERT INTO map(house_id,map_name,map_version,map_type,status,resolution,origin_x,origin_y,origin_yaw,width,height,robot_map_key,frame_id,bundle_key,created_at,updated_at)"
                        + " VALUES (" + houseD + ",'D','v1','OCCUPANCY','INACTIVE',0.05,0,0,0,10,10,'map_d','map','" + UUID.randomUUID() + "',now(),now())");
                mapD = id(s, "SELECT map_id FROM map WHERE house_id=" + houseD);
                s.executeUpdate(workflow(houseD, "PATROL", "DRAFT"));
                c.commit(); c.setAutoCommit(true);
                var before = counts(s);
                long workflowsA = id(s, "SELECT count(*) FROM workflow WHERE house_id=" + houseA + " AND workflow_type<>'SYSTEM_DIRECT_GOAL'");
                assertThat(workflowsA).isGreaterThan(0);

                // Verify the V62 -> V63 boundary independently of later additive migrations.
                var flyway = flyway(schema, "63");
                flyway.migrate();
                assertThat(flyway.validateWithResult().validationSuccessful).isTrue();
                assertThat(flyway.info().current().getVersion().getVersion()).isEqualTo("63");
                assertThat(counts(s)).as("no row deleted or added").isEqualTo(before);

                assertThat(nullable(s, "SELECT active_map_id FROM house WHERE house_id=" + houseA)).isEqualTo(mapA);
                assertThat(nullable(s, "SELECT previous_active_map_id FROM house WHERE house_id=" + houseA)).isNull();
                assertThat(nullable(s, "SELECT current_map_id FROM robot WHERE robot_id=" + robotA)).as("moved into the House").isNull();
                assertThat(nullable(s, "SELECT active_map_id FROM house WHERE house_id=" + houseB)).as("Robot on another Map: ambiguous").isNull();
                assertThat(nullable(s, "SELECT current_map_id FROM robot WHERE robot_id=" + robotB)).as("not moved, kept").isEqualTo(mapA);
                assertThat(nullable(s, "SELECT active_map_id FROM house WHERE house_id=" + houseC)).isNull();
                assertThat(nullable(s, "SELECT active_map_id FROM house WHERE house_id=" + houseD)).as("INACTIVE is not verified").isNull();

                assertThat(id(s, "SELECT count(*) FROM workflow WHERE house_id=" + houseA + " AND workflow_type<>'SYSTEM_DIRECT_GOAL' AND map_id=" + mapA)).isEqualTo(workflowsA);
                assertThat(nullable(s, "SELECT map_id FROM workflow WHERE house_id=" + houseA + " AND workflow_type='SYSTEM_DIRECT_GOAL'")).isNull();
                assertThat(nullable(s, "SELECT map_id FROM workflow WHERE house_id=" + houseB)).isEqualTo(mapB);
                assertThat(nullable(s, "SELECT map_id FROM workflow WHERE house_id=" + houseC)).isNull();
                assertThat(nullable(s, "SELECT map_id FROM workflow WHERE house_id=" + houseD)).isEqualTo(mapD);
                assertThat(id(s, "SELECT count(*) FROM map WHERE image_sha256 IS NOT NULL")).as("never guessed in SQL").isZero();
                assertThat(id(s, "SELECT count(*) FROM zone WHERE map_id=" + mapA)).isEqualTo(3);
                assertThat(id(s, "SELECT count(*) FROM endpoint_group_member WHERE map_id=" + mapA)).isEqualTo(1);

                // New constraints: many Maps per House, keys unique per House, same-House references only.
                s.executeUpdate(map(houseA, "second_floor"));
                rejected(s, map(houseA, "second_floor"), "23505", "uq_map_house_key");
                s.executeUpdate(map(houseB, "second_floor"));
                rejected(s, "UPDATE house SET active_map_id=" + mapB + " WHERE house_id=" + houseA, "23503", "fk_house_active_map");
                rejected(s, "UPDATE house SET previous_active_map_id=" + mapA + " WHERE house_id=" + houseA, "23514", "ck_house_previous_active_map");
                rejected(s, "UPDATE workflow SET map_id=" + mapB + " WHERE house_id=" + houseA + " AND workflow_type='SYSTEM_DIRECT_GOAL'", "23503", "fk_workflow_map");
                rejected(s, "UPDATE map SET image_sha256='ABC' WHERE map_id=" + mapA, "23514", "ck_map_image_sha256");
                assertThat(s.executeUpdate("UPDATE map SET image_sha256='" + "a".repeat(64) + "' WHERE map_id=" + mapA)).isEqualTo(1);
                rejected(s, "DELETE FROM map WHERE map_id=" + mapA, "23503", null);

                // V62 still in force next to V63.
                String v62 = string(s, "SELECT prosrc FROM pg_proc p JOIN pg_namespace n ON n.oid=p.pronamespace WHERE n.nspname='" + schema + "' AND p.proname='protect_gateway_command_v40'");
                assertThat(v62).contains("NEW.expires_at < OLD.expires_at");
            } finally {
                if (!c.getAutoCommit()) { c.rollback(); c.setAutoCommit(true); }
                s.execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
                s.execute("DROP SCHEMA IF EXISTS " + schema + "_legacy_v45 CASCADE");
            }
        }
    }

    private static Flyway flyway(String schema, String target) {
        var config = Flyway.configure().dataSource(url(), user(), password()).schemas(schema).defaultSchema(schema)
                .locations("filesystem:src/main/resources/db/migration").cleanDisabled(true).baselineOnMigrate(false);
        if (target != null) config.target(target);
        return config.load();
    }
    /** A House with its OWNER member in the caller's transaction (the owner trigger is deferred to commit). */
    private static long house(Statement s, String tag) throws SQLException {
        String email = "mm-" + tag + "-" + UUID.randomUUID() + "@example.test";
        s.executeUpdate("INSERT INTO account(email,full_name,status,email_verified_at,system_role,created_at,updated_at) VALUES ('" + email + "','Owner " + tag + "','ACTIVE',now(),'USER',now(),now())");
        long account = id(s, "SELECT account_id FROM account WHERE email='" + email + "'");
        s.executeUpdate("INSERT INTO house(owner_account_id,house_name,status,created_at,updated_at) VALUES (" + account + ",'House " + tag + "','ACTIVE',now(),now())");
        long house = id(s, "SELECT max(house_id) FROM house WHERE owner_account_id=" + account);
        s.executeUpdate("INSERT INTO house_member(house_id,account_id,role,display_name,status,joined_at,created_at,updated_at) VALUES ("
                + house + "," + account + ",'OWNER','Owner','ACTIVE',now(),now(),now())");
        return house;
    }
    private static String workflow(long house, String type, String status) {
        return "INSERT INTO workflow(house_id,workflow_key,version_no,workflow_name,workflow_type,status,is_template,variable_contract,created_at,updated_at) VALUES ("
                + house + ",'" + UUID.randomUUID() + "',1,'" + type + "','" + type + "','" + status + "',false,'{}'::jsonb,now(),now())";
    }
    private static String map(long house, String key) {
        return "INSERT INTO map(house_id,map_name,status,resolution,origin_x,origin_y,origin_yaw,width,height,robot_map_key,frame_id,bundle_key,created_at,updated_at) VALUES ("
                + house + ",'" + key + "','READY',0.05,0,0,0,10,10,'" + key + "','map','" + UUID.randomUUID() + "',now(),now())";
    }
    private static Map<String, Long> counts(Statement s) throws SQLException {
        var out = new LinkedHashMap<String, Long>();
        for (var t : TABLES) out.put(t, id(s, "SELECT count(*) FROM " + t));
        return out;
    }
    private static long id(Statement s, String sql) throws SQLException {
        try (var r = s.executeQuery(sql)) { assertThat(r.next()).as(sql).isTrue(); return r.getLong(1); }
    }
    private static Long nullable(Statement s, String sql) throws SQLException {
        try (var r = s.executeQuery(sql)) { assertThat(r.next()).as(sql).isTrue(); long v = r.getLong(1); return r.wasNull() ? null : v; }
    }
    private static String string(Statement s, String sql) throws SQLException {
        try (var r = s.executeQuery(sql)) { assertThat(r.next()).as(sql).isTrue(); return r.getString(1); }
    }
    private static void rejected(Statement s, String sql, String state, String constraint) {
        assertThatThrownBy(() -> s.executeUpdate(sql)).as(sql).isInstanceOfSatisfying(SQLException.class, e -> {
            assertThat(e.getSQLState()).isEqualTo(state);
            if (constraint != null) assertThat(e.getMessage()).contains(constraint);
        });
    }
}
