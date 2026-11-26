package com.hsmibot.migration;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.stream.*;
import static org.assertj.core.api.Assertions.*;

class MigrationDiscoveryTest {
    /** Exactly the history applied to the canonical Supabase database (V1–V17, V17.1, V18–V47). */
    static final List<String> APPLIED = Stream.concat(Stream.concat(IntStream.rangeClosed(1,17).mapToObj(String::valueOf),
            Stream.of("17.1")), IntStream.rangeClosed(18,47).mapToObj(String::valueOf)).toList();
    /** Packaged after APPLIED, additive only, and not part of the recorded Supabase history pinned here (V48 config sync … V60 independent capture). */
    static final List<String> PENDING = List.of("48","49","50","51","52","53","54","55","56","57","58","59","60","61","62","63","64","65","66","67","68","69","70","71");

    @Test void packagedMigrationsHaveUniqueOrderedVersionsAndKeepAppliedAdminV34() {
        var info=Flyway.configure().dataSource("jdbc:h2:mem:migration_discovery","sa","")
                .locations("classpath:db/migration").load().info().all();
        assertThat(Arrays.stream(info).map(m->m.getVersion().getVersion()).toList())
                .containsExactlyElementsOf(Stream.concat(APPLIED.stream(),PENDING.stream()).toList());
        assertThat(info[APPLIED.indexOf("34")].getScript()).isEqualTo("V34__single_system_admin.sql");
        assertThat(info[APPLIED.indexOf("34")].getChecksum()).isEqualTo(2022882591);
        assertThat(info[APPLIED.indexOf("44")].getScript()).isEqualTo("V44__seed_core_workflow_flow1_after_repair.sql");
        // Checksums recorded in the Supabase flyway_schema_history; a differing file would fail Flyway validate there.
        var recorded=Map.of("44",-1481305101,"45",1802564652,"46",1213532221,"47",-347717534);
        recorded.forEach((version,checksum)->assertThat(info[APPLIED.indexOf(version)].getChecksum()).as("V"+version).isEqualTo(checksum));
    }
    @Test void oldCollisionIsDetectedEvenWhenMigrationTargetIsEarlier(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("V34__single_system_admin.sql"),"select 1;");
        Files.writeString(dir.resolve("V34__seed_core_workflow_flow1.sql"),"select 2;");
        assertThatThrownBy(()->Flyway.configure().dataSource("jdbc:h2:mem:duplicate_discovery","sa","")
                .locations("filesystem:"+dir).target("17").load().info())
                .hasMessageContaining("more than one migration with version 34");
    }
    @Test void appliedMigrationsAreByteUnchangedAndMovedScriptsKeepTheirContent() throws Exception {
        // V43/V44 are the former V38 MQTT transport and V39 seed, moved byte-for-byte after the repair series.
        Map<String,String> pinned=Map.ofEntries(
            Map.entry("V17.1__repair_media_alert_link.sql","18aeb0f4f2bf04ba41fa6857d667a4c20420cd6bf6c5d7db5e6cb916da5018b4"),
            Map.entry("V34__single_system_admin.sql","ffbfb7477f79ae73591baebe44ef4234f1873773e104b11cc77fd11ce198caff"),
            Map.entry("V35__seed_sample_robot.sql","bf4adef5fb8bee161fe9d69074c184e1bffcbe68f5b80f7cd6c91361b5680778"),
            Map.entry("V36__map_lifecycle_dependencies.sql","2da2a7ef48b25cc7999ba6b38f8b52b20d133d946c4bbb111ed3f90a3a078286"),
            Map.entry("V37__map_storage_cleanup_retry.sql","463eef40cc2de5fa5183dd040b56d6ce500ea480b7d8e379091442611f2631f8"),
            Map.entry("V38__repair_missing_file_cleanup_job.sql","0e5e9a2c2bf0fa5a04b4ce2288e6263cb81c782b2d693a4f1044839225ae1915"),
            Map.entry("V39__repair_gateway_command_step_run.sql","6f0f8bfd8bf798fad8463acf6158c358cf890bebb0cc7972f6c109d567cdf50b"),
            Map.entry("V40__reconcile_missing_workflow_runtime.sql","8b8315a6bf90782ee9e1ad5c81211bc15e3f9473ce02ca40732f0e0e9bfcbe43"),
            Map.entry("V41__reconcile_library_and_mission_runtime.sql","3584112dcf83ff13a79e2e82840a4dccff471ebd7c691c1914252379ab6ca9a3"),
            Map.entry("V42__reconcile_ownership_request.sql","a0f72ce8cc9e4b504719a8b5ccbe6aec466c4c43d33f89b205db4c5c07eebbb4"),
            Map.entry("V43__gateway_mqtt_transport_after_repair.sql","8d5821765e43095817fbfb0cf17c7dc511f51faeb5a277628a04d6def737235d"),
            Map.entry("V44__seed_core_workflow_flow1_after_repair.sql","42e31b9a75081038109efc142e0f383918e30ce97248180193788d8a7c573b26"),
            Map.entry("V45__mission_only_runtime_after_repair.sql","b21b799c712c558a6567cad2eecd8c6ea5477dfa29dac5330ea9ca102236a697"),
            Map.entry("V46__repair_map_lifecycle_constraint.sql","4bef6fe65755225510bc91e4ad6a055dd835ffaaae2a77abf0cff938b7b5c8fb"),
            Map.entry("V47__seed_sample_project_data.sql","bfc77ab7c8b1e160ff5e8862bc3dbc59ccd45c09e944f298bc8767eab7a11320"));
        for(var entry:pinned.entrySet()) {
            try(var in=getClass().getResourceAsStream("/db/migration/"+entry.getKey())) {
                assertThat(in).as(entry.getKey()).isNotNull();
                assertThat(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).replace("\r\n", "\n").getBytes(java.nio.charset.StandardCharsets.UTF_8))))
                        .as(entry.getKey()).isEqualTo(entry.getValue());
            }
        }
    }
}
