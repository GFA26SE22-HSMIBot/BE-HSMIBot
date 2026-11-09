package com.hsmibot.media;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;
import com.hsmibot.media.api.CaptureDtos.*;
import java.util.UUID;
import static org.assertj.core.api.Assertions.*;

/** Actual V1-V60 migrations in a unique schema of an explicitly disposable PostgreSQL database. */
@EnabledIfEnvironmentVariable(named="CAPTURE_PG_TEST_URL",matches="jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/flyway_full_test")
class IndependentCapturePostgresIntegrationTest extends IndependentCaptureIntegrationTest {
    private static final String SCHEMA="capture_v60_"+UUID.randomUUID().toString().replace("-","");
    @DynamicPropertySource static void postgres(org.springframework.test.context.DynamicPropertyRegistry p) throws Exception {
        String url=System.getenv("CAPTURE_PG_TEST_URL"), password=System.getenv("CAPTURE_PG_TEST_PASSWORD");
        if(password==null || password.isBlank())throw new IllegalStateException("CAPTURE_PG_TEST_PASSWORD required");
        com.hsmibot.support.PostgresMigrationCompatibility.prepare(url,"lab",password,SCHEMA);
        org.flywaydb.core.Flyway.configure().dataSource(url,"lab",password).schemas(SCHEMA).defaultSchema(SCHEMA)
            .locations("filesystem:src/main/resources/db/migration").cleanDisabled(true).load().migrate();
        p.add("spring.datasource.url",()->url+"?currentSchema="+SCHEMA);
        p.add("spring.datasource.username",()->"lab");p.add("spring.datasource.password",()->password);
        p.add("spring.datasource.driver-class-name",()->"org.postgresql.Driver");
        p.add("spring.jpa.database-platform",()->"org.hibernate.dialect.PostgreSQLDialect");
        p.add("spring.jpa.hibernate.ddl-auto",()->"validate");p.add("spring.flyway.enabled",()->false);
    }
    @Test void realMigrationEnforcesImmutableOwnershipBindingAndManifestForDirectSql() {
        View job=captures.create(owner,house,robot,new Create(UUID.randomUUID(),"SNAPSHOT",null));
        assertThat(jdbc.queryForObject("select count(*) from flyway_schema_history where version='60' and success",Long.class)).isEqualTo(1);
        reject("update media_capture_request set house_id=house_id+100000 where request_id=?",job.requestId());
        reject("update media_capture_request set robot_id=robot_id+100000 where request_id=?",job.requestId());
        reject("update media set capture_request_id=null where media_id=?",job.media().id());
        reject("update media set media_type='VIDEO' where media_id=?",job.media().id());
        UUID token=captures.claim(robot,job.requestId()).claimToken();
        captures.result(robot,job.requestId(),new Result(token,"LOCAL_READY","image/jpeg",8L,sha256(new byte[8]),null,null));
        reject("update media_capture_request set local_size_bytes=9 where request_id=?",job.requestId());
        reject("update media_capture_request set status='CAPTURING' where request_id=?",job.requestId());
        assertThat(captures.get(owner,house,robot,job.requestId()).captureStatus()).isEqualTo("LOCAL_READY");
    }
    private void reject(String sql,Object id) {
        Throwable failure=catchThrowable(()->new TransactionTemplate(manager).executeWithoutResult(tx->jdbc.update(sql,id)));
        assertThat(failure).isNotNull();
        boolean constraint=false;
        for(Throwable t=failure;t!=null;t=t.getCause())if(t instanceof java.sql.SQLException ex && "23514".equals(ex.getSQLState()))constraint=true;
        assertThat(constraint).as("database constraint/trigger rejected direct DML").isTrue();
    }
    @Test void ordinaryRuntimeRoleCannotBypassCaptureGuard() {
        View job=captures.create(owner,house,robot,new Create(UUID.randomUUID(),"SNAPSHOT",null));
        String role="capture_rt_"+UUID.randomUUID().toString().replace("-","");
        jdbc.execute("create role "+role+" nologin nosuperuser");
        try {
            jdbc.execute("grant usage on schema "+SCHEMA+" to "+role);
            jdbc.execute("grant select,update on media_capture_request to "+role);
            Throwable failure=catchThrowable(()->new TransactionTemplate(manager).executeWithoutResult(tx->{
                jdbc.execute("set local role "+role);
                jdbc.update("update media_capture_request set house_id=house_id+100000 where request_id=?",job.requestId());
            }));
            assertSqlState(failure,"23514");
            failure=catchThrowable(()->new TransactionTemplate(manager).executeWithoutResult(tx->{
                jdbc.execute("set local role "+role);
                jdbc.execute("alter table media_capture_request disable trigger tr_capture_request_guard");
            }));
            assertSqlState(failure,"42501");
        } finally {
            jdbc.execute("revoke all on media_capture_request from "+role);
            jdbc.execute("revoke all on schema "+SCHEMA+" from "+role);
            jdbc.execute("drop role "+role);
        }
    }
    private void assertSqlState(Throwable failure,String state) {
        assertThat(failure).isNotNull();boolean found=false;
        for(Throwable t=failure;t!=null;t=t.getCause())if(t instanceof java.sql.SQLException ex && state.equals(ex.getSQLState()))found=true;
        assertThat(found).as("SQLSTATE "+state).isTrue();
    }
}
