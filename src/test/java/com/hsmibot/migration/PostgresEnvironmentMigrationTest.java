package com.hsmibot.migration;

import com.hsmibot.support.PostgresMigrationCompatibility;
import com.hsmibot.support.RepositoryMigrations;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Opt-in V58 -> V59 verification for environment monitoring. It runs in a schema of its own inside
 * a disposable database named by {@code ENV_MIGRATION_TEST_URL}; it never resets, repairs, cleans or
 * drops anything outside that schema, never starts a service, and refuses a superuser connection or
 * a database whose name is not the expected disposable one.
 *
 * <p>Runbook when no local PostgreSQL is available: see {@code docs/integration/environment-telemetry-v1.md}.
 */
@EnabledIfEnvironmentVariable(named = "ENV_MIGRATION_TEST_URL", matches = ".+")
class PostgresEnvironmentMigrationTest {
    private static final String LOCATIONS = "filesystem:src/main/resources/db/migration";
    private static String url() { return System.getenv("ENV_MIGRATION_TEST_URL"); }
    private static String env(String key, String fallback) { return System.getenv().getOrDefault(key, fallback); }
    private static String user() { return env("ENV_MIGRATION_TEST_USERNAME", "postgres"); }
    private static String password() { return env("ENV_MIGRATION_TEST_PASSWORD", ""); }
    private static Connection connect() throws SQLException { return DriverManager.getConnection(url(), user(), password()); }

    private static Flyway flyway(String schema, String target) {
        var configure = Flyway.configure().dataSource(url(), user(), password()).schemas(schema).defaultSchema(schema)
                .locations(LOCATIONS).cleanDisabled(true).baselineOnMigrate(false);
        if (target != null) configure = configure.target(target);
        return configure.load();
    }

    /** A fresh schema plus the historical V18 preparation the repo already needs for a clean chain. */
    private static String schemaAt(String target) throws Exception {
        try (var c = connect(); var s = c.createStatement();
             var r = s.executeQuery("select current_database(),(select rolsuper from pg_roles where rolname=current_user)")) {
            assertThat(r.next()).isTrue();
            assertThat(r.getString(1)).as("disposable test database only").matches("hsmibot_env_migration_[a-zA-Z0-9_]+");
            assertThat(r.getBoolean(2)).as("never run migrations as a superuser").isFalse();
        }
        String schema = "env_v59_" + UUID.randomUUID().toString().replace("-", "");
        try (var c = connect(); var s = c.createStatement()) { s.execute("CREATE SCHEMA " + schema); }
        PostgresMigrationCompatibility.prepare(url(), user(), password(), schema);
        flyway(schema, target).migrate();
        return schema;
    }

    private static long scalarVersionApplied(String schema) throws Exception {
        try (var c = connect(); var s = c.createStatement()) {
            return scalar(s, "SELECT count(*) FROM " + schema + ".flyway_schema_history WHERE version='59' AND success");
        }
    }

    private static long scalar(Statement s, String sql) throws SQLException {
        try (var r = s.executeQuery(sql)) { r.next(); return r.getLong(1); }
    }
    private static String text(Statement s, String sql) throws SQLException {
        try (var r = s.executeQuery(sql)) { return r.next() ? r.getString(1) : null; }
    }

    @Test
    void v59IsAdditiveOverV58AndPreservesExistingSensorThresholdData() throws Exception {
        String schema = schemaAt("58");
        assertThat(flyway(schema, "58").info().current().getVersion().getVersion()).isEqualTo("58");
        // V58-era rows written before the upgrade, including a threshold that must survive untouched.
        long houseId;
        long robotId;
        try (var c = connect(); var s = c.createStatement()) {
            assertThat(scalar(s, "SELECT count(*) FROM information_schema.columns WHERE table_schema='" + schema
                    + "' AND table_name='sensor_threshold' AND column_name='hysteresis_value'"))
                    .as("the column does not exist yet at V58").isZero();
            houseId = scalar(s, "SELECT house_id FROM " + schema + ".house ORDER BY house_id LIMIT 1");
            robotId = scalar(s, "SELECT robot_id FROM " + schema + ".robot ORDER BY robot_id LIMIT 1");
            s.execute("INSERT INTO " + schema + ".sensor_threshold(house_id,sensor_type,metric,warning_value,critical_value,unit,enabled)"
                    + " VALUES(" + houseId + ",'MQ2','SMOKE',300,600,'ADC_COUNT',true)");
        }

        flyway(schema, null).migrate();
        var after = flyway(schema, null);
        assertThat(after.validateWithResult().validationSuccessful).isTrue();
        assertThat(after.info().pending()).as("V59 is the latest packaged migration").isEmpty();

        try (var c = connect(); var s = c.createStatement()) {
            assertThat(scalar(s, "SELECT count(*) FROM " + schema + ".flyway_schema_history WHERE version='59' AND success")).isEqualTo(1);
            // Existing data preserved, and the new column is nullable with no value invented for it.
            assertThat(scalar(s, "SELECT count(*) FROM " + schema + ".sensor_threshold WHERE metric='SMOKE'"
                    + " AND warning_value=300 AND critical_value=600 AND unit='ADC_COUNT' AND enabled AND hysteresis_value IS NULL")).isEqualTo(1);
            assertThat(text(s, "SELECT is_nullable FROM information_schema.columns WHERE table_schema='" + schema
                    + "' AND table_name='sensor_threshold' AND column_name='hysteresis_value'")).isEqualTo("YES");

            // environment_episode shape, constraints and index.
            assertThat(scalar(s, "SELECT count(*) FROM information_schema.tables WHERE table_schema='" + schema
                    + "' AND table_name='environment_episode'")).isEqualTo(1);
            assertThat(scalar(s, "SELECT count(*) FROM information_schema.columns WHERE table_schema='" + schema
                    + "' AND table_name='environment_episode' AND column_name IN "
                    + "('environment_episode_id','house_id','robot_id','metric','anomaly_type','state','severity','last_value',"
                    + "'first_breach_at','activated_at','recovery_since','closed_at','last_observed_at','last_notified_at',"
                    + "'episode_seq','alert_id','updated_at')")).isEqualTo(17);
            assertThat(scalar(s, "SELECT count(*) FROM pg_catalog.pg_indexes WHERE schemaname='" + schema
                    + "' AND indexname='ix_environment_episode_house'")).isEqualTo(1);
            assertThat(text(s, "SELECT pg_get_constraintdef(oid) FROM pg_catalog.pg_constraint"
                    + " WHERE conname='uq_environment_episode' AND conrelid='" + schema + ".environment_episode'::regclass"))
                    .contains("house_id", "robot_id", "metric", "anomaly_type");
            assertThat(text(s, "SELECT pg_get_constraintdef(oid) FROM pg_catalog.pg_constraint"
                    + " WHERE conname='ck_environment_episode_state' AND conrelid='" + schema + ".environment_episode'::regclass"))
                    .contains("NORMAL", "PENDING", "ACTIVE", "RECOVERED");

            // One episode per House + robot + metric + anomaly is enforced by the database itself.
            String insert = "INSERT INTO " + schema + ".environment_episode(house_id,robot_id,metric,anomaly_type,state,updated_at)"
                    + " VALUES(" + houseId + "," + robotId + ",'SMOKE','SMOKE_DETECTED','PENDING',now())";
            s.execute(insert);
            assertThatThrownBy(() -> { try (var dup = connect(); var d = dup.createStatement()) { d.execute(insert); } })
                    .as("a second active episode for the same sensor is impossible").hasMessageContaining("uq_environment_episode");
            assertThatThrownBy(() -> { try (var bad = connect(); var b = bad.createStatement()) {
                b.execute("INSERT INTO " + schema + ".environment_episode(house_id,robot_id,metric,anomaly_type,state,updated_at)"
                        + " VALUES(" + houseId + "," + robotId + ",'SMOKE','OTHER','WRONG',now())"); } })
                    .as("an unknown state is rejected").hasMessageContaining("ck_environment_episode_state");
        }
    }

    /**
     * A clean V1-to-latest chain reaches V59, and every new column has the type the JPA mapping
     * expects. Full application-wide {@code ddl-auto=validate} is a separate runbook step, because
     * it needs the whole Spring context pointed at this schema.
     */
    @Test
    void aCleanChainReachesV59WithColumnTypesMatchingTheEntityMapping() throws Exception {
        String schema = schemaAt(null);
        assertThat(flyway(schema, null).validateWithResult().validationSuccessful).isTrue();
        // The clean chain has to reach the repository head; the V59 column contract below is then
        // verified on the schema as later migrations leave it, which is the stronger statement.
        assertThat(flyway(schema, null).info().current().getVersion().getVersion()).isEqualTo(RepositoryMigrations.head());
        assertThat(scalarVersionApplied(schema)).as("V59 itself is part of that chain").isEqualTo(1);

        try (var c = connect(); var s = c.createStatement()) {
            // BigDecimal columns.
            for (String column : new String[]{"last_value"})
                assertThat(text(s, "SELECT data_type FROM information_schema.columns WHERE table_schema='" + schema
                        + "' AND table_name='environment_episode' AND column_name='" + column + "'")).as(column).isEqualTo("numeric");
            assertThat(text(s, "SELECT data_type FROM information_schema.columns WHERE table_schema='" + schema
                    + "' AND table_name='sensor_threshold' AND column_name='hysteresis_value'")).isEqualTo("numeric");
            // LocalDateTime columns: timestamp without time zone, matching every other audit column.
            for (String column : new String[]{"first_breach_at", "activated_at", "recovery_since", "closed_at",
                    "last_observed_at", "last_notified_at", "updated_at"})
                assertThat(text(s, "SELECT data_type FROM information_schema.columns WHERE table_schema='" + schema
                        + "' AND table_name='environment_episode' AND column_name='" + column + "'"))
                        .as(column).isEqualTo("timestamp without time zone");
            // Only updated_at is NOT NULL among the timestamps; the state machine leaves the rest open.
            assertThat(scalar(s, "SELECT count(*) FROM information_schema.columns WHERE table_schema='" + schema
                    + "' AND table_name='environment_episode' AND is_nullable='NO'"))
                    .as("id, house_id, robot_id, metric, anomaly_type, state, episode_seq, updated_at").isEqualTo(8);
            // Foreign keys point at the existing tables; nothing in V59 redefines them.
            assertThat(scalar(s, "SELECT count(*) FROM information_schema.table_constraints WHERE table_schema='" + schema
                    + "' AND table_name='environment_episode' AND constraint_type='FOREIGN KEY'")).isEqualTo(3);
        }
    }
}
