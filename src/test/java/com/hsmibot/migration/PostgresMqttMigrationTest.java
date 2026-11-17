package com.hsmibot.migration;

import com.hsmibot.support.PostgresMigrationCompatibility;
import com.hsmibot.support.RepositoryMigrations;
import org.flywaydb.core.api.MigrationVersion;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.sql.*;
import java.util.*;
import static org.assertj.core.api.Assertions.*;

/** Only the explicitly named new MQTT database. No Docker startup, app startup, reset, repair or DROP. */
@EnabledIfEnvironmentVariable(named="MQTT_MIGRATION_TEST_URL",matches=".+")
class PostgresMqttMigrationTest {
    private static String url(){return System.getenv("MQTT_MIGRATION_TEST_URL");}
    private static String user(){return System.getenv("MQTT_MIGRATION_TEST_USERNAME");}
    private static String password(){return System.getenv("MQTT_MIGRATION_TEST_PASSWORD");}
    private static String locations(){return "filesystem:src/main/resources/db/migration";}
    private static Connection connect() throws SQLException{return DriverManager.getConnection(url(),user(),password());}
    @BeforeAll static void isolatedDatabaseOnly() throws Exception {
        try(var c=connect();var s=c.createStatement();var r=s.executeQuery("select current_database(),(select rolsuper from pg_roles where rolname=current_user)")) {
            assertThat(r.next()).isTrue();
            assertThat(r.getString(1)).matches("hsmibot_mqtt_integration_[a-zA-Z0-9_]+");
            assertThat(r.getBoolean(2)).isFalse();
        }
    }
    private static Flyway flyway(String schema,String location,String target) {
        return Flyway.configure().dataSource(url(),user(),password()).schemas(schema).defaultSchema(schema)
                .locations(location).target(target).cleanDisabled(true).baselineOnMigrate(false).load();
    }
    private static String schema() throws Exception {
        String schema="mqtt_c41_"+UUID.randomUUID().toString().replace("-","");
        try(var c=connect();var s=c.createStatement()){s.execute("CREATE SCHEMA "+schema);}
        return schema;
    }
    private static String history(String schema) throws Exception {
        try(var c=connect();var s=c.createStatement();var r=s.executeQuery("select coalesce(json_agg(h order by installed_rank)::text,'[]') from "+schema+".flyway_schema_history h")) {r.next();return r.getString(1);}
    }
    /**
     * V17.1 was added after this test, repairing exactly the dependency the test used to expose: V18
     * indexes media.alert_id, which a clean V1 baseline never created. The chain is self-sufficient
     * now, so this pins the repair itself instead of the historical breakage.
     */
    @Test void unassistedCleanChainIsRepairedByV17_1ForTheHistoricalV18Dependency() throws Exception {
        String schema=schema();
        var flyway=flyway(schema,locations(),"latest");
        flyway.migrate();
        assertThat(flyway.validateWithResult().validationSuccessful).isTrue();
        assertThat(flyway.info().current().getVersion().getVersion()).isEqualTo(RepositoryMigrations.head());
        try(var c=connect();var s=c.createStatement()) {
            try(var r=s.executeQuery("select script from "+schema+".flyway_schema_history where version='17.1'")) {
                assertThat(r.next()).as("the repair is part of the applied chain").isTrue();
                assertThat(r.getString(1)).isEqualTo("V17.1__repair_media_alert_link.sql");
            }
            try(var r=s.executeQuery("select count(*) from information_schema.columns where table_schema='"+schema+"' and table_name='media' and column_name='alert_id'")) {
                r.next();assertThat(r.getInt(1)).as("V18 can index the link because V17.1 creates it").isEqualTo(1);
            }
        }
    }
    @Test void prepareFreshPublicDatabaseWithExplicitExistingV18Preparation() throws Exception {
        try(var c=connect();var s=c.createStatement();var r=s.executeQuery("select count(*) from pg_tables where schemaname='public'")) {
            r.next(); assertThat(r.getInt(1)).as("public must be empty: never reset an existing database").isZero();
        }
        PostgresMigrationCompatibility.prepare(url(),user(),password(),"public");
        // Pinned at 44, the point in the recorded production history where all three facts below hold
        // together: V43 adds gateway_command.transport, V44 is the core workflow seed the repair series
        // moved there from V39, and V45 then archives the workflow runtime away entirely.
        var f=flyway("public",locations(),"44");f.migrate();assertThat(f.validateWithResult().validationSuccessful).isTrue();
        assertThat(f.info().current().getVersion().getVersion()).isEqualTo("44");
        try(var c=connect();var s=c.createStatement()) {
            try(var r=s.executeQuery("select script,checksum from flyway_schema_history where version='34'")) {
                assertThat(r.next()).isTrue();assertThat(r.getString(1)).isEqualTo("V34__single_system_admin.sql");assertThat(r.getInt(2)).isEqualTo(2022882591);assertThat(r.next()).isFalse();
            }
            try(var r=s.executeQuery("select status from workflow_version v join workflow_definition d using(definition_id) where d.definition_key='core-full-house-security-fire-patrol'")) {assertThat(r.next()).isTrue();assertThat(r.getString(1)).isEqualTo("DRAFT");}
            try(var r=s.executeQuery("select count(*) from information_schema.columns where table_schema='public' and table_name='gateway_command' and column_name='transport'")) {r.next();assertThat(r.getInt(1)).isEqualTo(1);}
        }
    }
    @Test void adminV34HistoryRemainsCompatibleWithV35ThroughV39() throws Exception {
        String schema=schema();PostgresMigrationCompatibility.prepare(url(),user(),password(),schema);
        var previous=flyway(schema,locations(),"34");previous.migrate();
        // Pinned at 39: this test is about V34 keeping its checksum across V35-V39, so the pending
        // set it asserts has to stay that window rather than growing with every later migration.
        var current=flyway(schema,locations(),"39");
        assertThat(Arrays.stream(current.info().pending()).map(m->m.getVersion().getVersion()).toList()).containsExactly("35","36","37","38","39");
        int checksum=Arrays.stream(previous.info().applied()).filter(m->m.getVersion().getVersion().equals("34")).findFirst().orElseThrow().getChecksum();
        current.migrate();assertThat(current.validateWithResult().validationSuccessful).isTrue();
        assertThat(Arrays.stream(current.info().applied()).filter(m->m.getVersion().getVersion().equals("34")).findFirst().orElseThrow().getChecksum()).isEqualTo(checksum);
    }
    @Test void seedAlreadyAppliedAsV34IsRejectedWithoutHistoryRepair(@TempDir Path directory) throws Exception {
        String schema=schema();PostgresMigrationCompatibility.prepare(url(),user(),password(),schema);
        try(var files=Files.list(Path.of("src/main/resources/db/migration"))) {
            for(Path file:files.toList()) {
                // Flyway's own ordering, so V17.1 is copied like any other pre-V34 script instead of
                // being read as the integer "17.1" and throwing.
                if(RepositoryMigrations.versionOf(file).compareTo(MigrationVersion.fromVersion("34"))<0)
                    Files.copy(file,directory.resolve(file.getFileName()));
            }
        }
        // The repair series moved the former V39 seed to V44 byte-for-byte; this is that same script.
        Files.copy(Path.of("src/main/resources/db/migration/V44__seed_core_workflow_flow1_after_repair.sql"),directory.resolve("V34__seed_core_workflow_flow1.sql"));
        flyway(schema,"filesystem:"+directory,"34").migrate();String before=history(schema);
        var validation=flyway(schema,locations(),"latest").validateWithResult();
        assertThat(validation.validationSuccessful).isFalse();
        assertThat(validation.invalidMigrations.stream().anyMatch(m->m.version.equals("34"))).isTrue();
        assertThat(history(schema)).isEqualTo(before);
    }
}
