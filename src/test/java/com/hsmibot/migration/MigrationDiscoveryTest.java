package com.hsmibot.migration;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import static org.assertj.core.api.Assertions.*;

class MigrationDiscoveryTest {
    @Test void packagedMigrationsHaveUniqueOrderedVersionsAndKeepAppliedAdminV34() {
        var info=Flyway.configure().dataSource("jdbc:h2:mem:migration_discovery","sa","")
                .locations("classpath:db/migration").load().info().all();
        assertThat(Arrays.stream(info).map(m->m.getVersion().getVersion()).toList())
                .containsExactly(java.util.stream.IntStream.rangeClosed(1,40).mapToObj(String::valueOf).toArray(String[]::new));
        assertThat(info[33].getScript()).isEqualTo("V34__single_system_admin.sql");
        assertThat(info[33].getChecksum()).isEqualTo(2022882591);
        assertThat(info[38].getScript()).isEqualTo("V39__seed_core_workflow_flow1.sql");
    }
    @Test void oldCollisionIsDetectedEvenWhenMigrationTargetIsEarlier(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("V34__single_system_admin.sql"),"select 1;");
        Files.writeString(dir.resolve("V34__seed_core_workflow_flow1.sql"),"select 2;");
        assertThatThrownBy(()->Flyway.configure().dataSource("jdbc:h2:mem:duplicate_discovery","sa","")
                .locations("filesystem:"+dir).target("17").load().info())
                .hasMessageContaining("more than one migration with version 34");
    }
    @Test void adminAndSuccessorsAreByteUnchangedAndSeedOnlyMoves() throws Exception {
        Map<String,String> pinned=Map.of(
            "V34__single_system_admin.sql","ffbfb7477f79ae73591baebe44ef4234f1873773e104b11cc77fd11ce198caff",
            "V35__seed_sample_robot.sql","bf4adef5fb8bee161fe9d69074c184e1bffcbe68f5b80f7cd6c91361b5680778",
            "V36__map_lifecycle_dependencies.sql","2da2a7ef48b25cc7999ba6b38f8b52b20d133d946c4bbb111ed3f90a3a078286",
            "V37__map_storage_cleanup_retry.sql","463eef40cc2de5fa5183dd040b56d6ce500ea480b7d8e379091442611f2631f8",
            "V38__gateway_mqtt_transport.sql","8d5821765e43095817fbfb0cf17c7dc511f51faeb5a277628a04d6def737235d",
            "V39__seed_core_workflow_flow1.sql","42e31b9a75081038109efc142e0f383918e30ce97248180193788d8a7c573b26");
        for(var entry:pinned.entrySet()) {
            try(var in=getClass().getResourceAsStream("/db/migration/"+entry.getKey())) {
                assertThat(in).isNotNull();
                assertThat(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(in.readAllBytes())))
                        .as(entry.getKey()).isEqualTo(entry.getValue());
            }
        }
    }
}
