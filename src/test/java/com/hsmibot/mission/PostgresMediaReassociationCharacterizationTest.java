package com.hsmibot.mission;

import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionTemplate;
import static org.assertj.core.api.Assertions.assertThat;

/** Characterizes a direct-SQL reassociation gap; passing means unsafe behavior is still present. */
@org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named="ISOLATED_SCHEMA_TEST_URL", matches="jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/flyway_full_test")
class PostgresMediaReassociationCharacterizationTest extends MissionPatrolZoneIntegrationTest {
    @org.springframework.beans.factory.annotation.Autowired org.springframework.jdbc.core.JdbcTemplate jdbc;
    @org.springframework.beans.factory.annotation.Autowired com.hsmibot.media.service.MediaUploadAdmission admission;
    @org.springframework.test.context.DynamicPropertySource static void database(org.springframework.test.context.DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url",()->System.getenv("ISOLATED_SCHEMA_TEST_URL"));
        properties.add("spring.datasource.username",()->"lab");
        properties.add("spring.datasource.password",PostgresMediaReassociationCharacterizationTest::password);
        properties.add("spring.datasource.driver-class-name",()->"org.postgresql.Driver");
        properties.add("spring.jpa.database-platform",()->"org.hibernate.dialect.PostgreSQLDialect");
        properties.add("spring.jpa.hibernate.ddl-auto",()->"validate");
        properties.add("spring.flyway.enabled",()->true);
        properties.add("spring.flyway.url",()->System.getenv("ISOLATED_SCHEMA_TEST_URL"));
        properties.add("spring.flyway.user",()->"lab");
        properties.add("spring.flyway.password",PostgresMediaReassociationCharacterizationTest::password);
        properties.add("app.media.quota-account",()->"admission_test_only");
    }
    private static String password() {
        String value=System.getenv("ISOLATED_SCHEMA_TEST_PASSWORD");
        if(value==null || value.isBlank())throw new IllegalStateException("ISOLATED_SCHEMA_TEST_PASSWORD is required");
        return value;
    }
    @Test void mediaCanCurrentlyBeReassociatedWhileUploadIsReceiving() {
        long missionId=started(patrol());
        long mediaId=ids(body(missionId).path("input"))[0];
        long originalEvent=jdbc.queryForObject("select mission_event_id from media where media_id=?",Long.class,mediaId);
        long anotherEvent=jdbc.queryForObject("""
            insert into mission_event(mission_id,mission_step_id,robot_id,event_type,severity,source,occurred_at)
            select mission_id,mission_step_id,robot_id,event_type,severity,source,occurred_at
            from mission_event where mission_event_id=? returning mission_event_id
            """,Long.class,originalEvent);
        jdbc.update("insert into media_quota_account(account_id,max_bytes,published_bytes,reserved_bytes,updated_at) values ('admission_test_only',200000000,0,0,now()) on conflict(account_id) do nothing");
        try {
            var attempt=admission.admit(robot,mediaId);
            new TransactionTemplate(manager).executeWithoutResult(tx->
                    jdbc.update("update media set mission_event_id=? where media_id=?",anotherEvent,mediaId));
            assertThat(jdbc.queryForObject("select mission_event_id from media where media_id=?",Long.class,mediaId)).isEqualTo(anotherEvent);
            assertThat(jdbc.queryForObject("select status from media_storage_operation where operation_id=?",String.class,attempt.operationId())).isEqualTo("RECEIVING");
            assertThat(jdbc.queryForObject("select status from media_quota_reservation where operation_id=?",String.class,attempt.operationId())).isEqualTo("HELD");
        } finally {
            jdbc.update("update media set mission_event_id=? where media_id=?",originalEvent,mediaId);
            jdbc.update("delete from media_quota_reservation where operation_id in (select operation_id from media_storage_operation where media_id=?)",mediaId);
            jdbc.update("delete from media_storage_operation where media_id=?",mediaId);
            jdbc.update("delete from mission_event where mission_event_id=?",anotherEvent);
        }
    }
}
