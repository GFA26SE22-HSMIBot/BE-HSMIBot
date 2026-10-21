package com.hsmibot.security;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.test.context.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import com.hsmibot.house.service.OwnershipService;
import com.hsmibot.account.entity.*;
import java.sql.*;
import java.util.*;
import java.util.concurrent.*;
import static org.assertj.core.api.Assertions.*;

/** Flyway and PostgreSQL constraints run only inside a uniquely named test schema. */
@ActiveProfiles(value="postgres-test",inheritProfiles=false)
@EnabledIfEnvironmentVariable(named="PG_AUTH_TEST_URL",matches=".+")
class PostgresRoleAuthorizationIntegrationTest extends RoleAuthorizationIntegrationTest {
    static final String SCHEMA="roles_test_"+UUID.randomUUID().toString().replace("-","");
    @Autowired JdbcTemplate jdbc;
    static Connection connect() throws SQLException{return DriverManager.getConnection(System.getenv("PG_AUTH_TEST_URL"),System.getenv().getOrDefault("PG_AUTH_TEST_USERNAME",System.getenv().getOrDefault("SUPABASE_DB_USERNAME","postgres")),System.getenv().getOrDefault("PG_AUTH_TEST_PASSWORD",System.getenv().getOrDefault("SUPABASE_DB_PASSWORD","")));}
    @DynamicPropertySource static void database(DynamicPropertyRegistry p)throws SQLException{
        try(var c=connect();var s=c.createStatement()){s.execute("CREATE SCHEMA "+SCHEMA);} com.hsmibot.support.PostgresMigrationCompatibility.prepare(System.getenv("PG_AUTH_TEST_URL"),System.getenv().getOrDefault("PG_AUTH_TEST_USERNAME",System.getenv().getOrDefault("SUPABASE_DB_USERNAME","postgres")),System.getenv().getOrDefault("PG_AUTH_TEST_PASSWORD",System.getenv().getOrDefault("SUPABASE_DB_PASSWORD","")),SCHEMA);
        String url=System.getenv("PG_AUTH_TEST_URL");
        p.add("spring.datasource.url",()->url+(url.contains("?")?"&":"?")+"currentSchema="+SCHEMA);
        p.add("spring.datasource.username",()->System.getenv().getOrDefault("PG_AUTH_TEST_USERNAME",System.getenv().getOrDefault("SUPABASE_DB_USERNAME","postgres")));
        p.add("spring.datasource.password",()->System.getenv().getOrDefault("PG_AUTH_TEST_PASSWORD",System.getenv().getOrDefault("SUPABASE_DB_PASSWORD","")));
        p.add("spring.datasource.driver-class-name",()->"org.postgresql.Driver");p.add("spring.flyway.schemas",()->SCHEMA);p.add("spring.flyway.enabled",()->true);p.add("spring.jpa.hibernate.ddl-auto",()->"validate");
        p.add("app.auth.jwt-secret",()->"dGVzdC1vbmx5LWtleS0zMi1ieXRlcy1ub3QtZm9yLXByb2R1Y3Rpb24=");p.add("app.auth.cookie-secure",()->false);
        p.add("app.identity.otp-secret",()->"dGVzdC1vbmx5LW90cC1rZXktMzItYnl0ZXMtbm90LXByb2R1Y3Rpb24=");p.add("app.identity.google-client-ids",()->"test-web-client-id");p.add("app.identity.mail-from",()->"test@example.com");
        p.add("app.face.cleanup-enabled",()->false);p.add("app.mapping.cleanup-enabled",()->false);p.add("logging.level.root",()->"WARN");p.add("debug",()->false);
    }
    @AfterAll static void cleanup()throws SQLException{try(var c=connect();var s=c.createStatement()){s.execute("DROP SCHEMA "+SCHEMA+" CASCADE");}}
    @Test void databaseRejectsAdminMembershipAndRolePromotionOfHouseMember(){
        assertThatThrownBy(()->jdbc.update("update account set system_role='ADMIN' where account_id=?",owner)).hasMessageContaining("ADMIN cannot own or join");
        assertThatThrownBy(()->jdbc.update("update house_member set account_id=? where house_member_id=?",admin,mid)).hasMessageContaining("ADMIN cannot have House membership");
        assertThat(accounts.findById(owner).orElseThrow().getSystemRole()).isEqualTo(SystemRole.USER);
    }
    @Test void databaseRejectsOwnerMismatchAndAuditTampering(){
        assertThatThrownBy(()->jdbc.update("update house set owner_account_id=? where house_id=?",member,hid)).hasMessageContaining("exactly one active OWNER");
        new TransactionTemplate(manager).executeWithoutResult(tx->{
            var event=new SecurityAuditEvent();event.setEventId(UUID.randomUUID());event.setActorAccountId(admin);event.setAction("TEST");event.setTargetType("HOUSE");event.setTargetId(hid.toString());event.setOutcome("SUCCESS");event.setOccurredAt(java.time.Instant.now());audits.saveAndFlush(event);
        });
        assertThatThrownBy(()->jdbc.update("delete from security_audit_event where target_id=?",hid.toString())).hasMessageContaining("append-only");
    }
    @Test void publishedVersionCannotBeModifiedThroughSql(){
        var v=published();
        assertThatThrownBy(()->jdbc.update("update workflow_version set definition_document='{}'::jsonb where version_id=?",v.getVersionId())).hasMessageContaining("immutable");
    }
    @Test void concurrentRecipientAcceptsProduceOneOwnerAndOneTransferAudit()throws Exception{
        var request=ownership.create(owner,hid,new OwnershipService.Create(mid,proof(owner)));
        String p1=proof(member),p2=proof(member);var start=new CountDownLatch(1);var pool=Executors.newFixedThreadPool(2);
        try{
            var a=pool.submit(()->{start.await();return ownership.accept(member,hid,request.requestId(),new OwnershipService.Confirm(p1),"TRANSFER");});
            var b=pool.submit(()->{start.await();return ownership.accept(member,hid,request.requestId(),new OwnershipService.Confirm(p2),"TRANSFER");});
            start.countDown();assertThat(a.get(15,TimeUnit.SECONDS).status()).isEqualTo("ACCEPTED");assertThat(b.get(15,TimeUnit.SECONDS).status()).isEqualTo("ACCEPTED");
        }finally{pool.shutdownNow();}
        assertThat(jdbc.queryForObject("select count(*) from house_member where house_id=? and role='OWNER' and status='ACTIVE'",Integer.class,hid)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from security_audit_event where target_id=? and action='OWNERSHIP_TRANSFER_ACCEPTED'",Integer.class,hid.toString())).isEqualTo(1);
    }
    @Test void upgradeFromV16PreservesExistingAccountsHousesWorkflowsAndMissions()throws Exception{
        String schema="roles_upgrade_"+UUID.randomUUID().toString().replace("-","");
        try(var c=connect();var statement=c.createStatement()){statement.execute("CREATE SCHEMA "+schema);}
        String base=System.getenv("PG_AUTH_TEST_URL");String url=base+(base.contains("?")?"&":"?")+"currentSchema="+schema;
        String user=System.getenv().getOrDefault("PG_AUTH_TEST_USERNAME",System.getenv().getOrDefault("SUPABASE_DB_USERNAME","postgres")),password=System.getenv().getOrDefault("PG_AUTH_TEST_PASSWORD",System.getenv().getOrDefault("SUPABASE_DB_PASSWORD",""));
        try{
            org.flywaydb.core.Flyway.configure().dataSource(url,user,password).schemas(schema).defaultSchema(schema).target("16").load().migrate();
            try(var c=DriverManager.getConnection(url,user,password);var st=c.createStatement()){
                c.setAutoCommit(false);
                st.executeUpdate("insert into account(account_id,email,password_hash,full_name,status,email_verified_at,created_at,updated_at) values(9001,'legacy-test@example.com','fixture-hash','Legacy USER','ACTIVE',now(),now(),now())");
                st.executeUpdate("insert into house(house_id,owner_account_id,house_name,status,created_at,updated_at) values(9001,9001,'Legacy House','ACTIVE',now(),now())");
                st.executeUpdate("insert into house_member(house_member_id,house_id,account_id,role,status,display_name,joined_at,created_at,updated_at) values(9001,9001,9001,'OWNER','ACTIVE','Legacy owner',now(),now(),now())");
                st.executeUpdate("insert into workflow(workflow_id,house_id,workflow_key,version_no,workflow_name,status,is_template,created_at,updated_at) values(9001,9001,'d06abb1a-a81b-4d03-ae12-2faabcc70b42',1,'Legacy workflow','DRAFT',false,now(),now())");
                st.executeUpdate("insert into robot(robot_id,house_id,serial_number,robot_name) values(9001,9001,'ROLE-MIGRATION-TEST','Test robot')");
                st.executeUpdate("insert into mission(mission_id,robot_id,requested_by,workflow_id,mission_name,status,created_at) values(9001,9001,9001,9001,'Legacy mission','QUEUED',now())");c.commit();
            }
            org.flywaydb.core.Flyway.configure().dataSource(url,user,password).schemas(schema).defaultSchema(schema).load().migrate();
            try(var c=DriverManager.getConnection(url,user,password);var st=c.createStatement()){
                try(var rs=st.executeQuery("select system_role from account where account_id=9001")){assertThat(rs.next()).isTrue();assertThat(rs.getString(1)).isEqualTo("USER");}
                try(var rs=st.executeQuery("select owner_account_id from house where house_id=9001")){assertThat(rs.next()).isTrue();assertThat(rs.getLong(1)).isEqualTo(9001);}
                try(var rs=st.executeQuery("select workflow_id,binding_id,execution_snapshot from mission where mission_id=9001")){assertThat(rs.next()).isTrue();assertThat(rs.getLong(1)).isEqualTo(9001);assertThat(rs.getObject(2)).isNull();assertThat(rs.getObject(3)).isNull();}
                try(var rs=st.executeQuery("select count(*) from workflow where workflow_id=9001")){rs.next();assertThat(rs.getInt(1)).isEqualTo(1);}
                try(var rs=st.executeQuery("select member_history_enabled,member_media_enabled from house_access_policy where house_id=9001")){assertThat(rs.next()).isTrue();assertThat(rs.getBoolean(1)).isFalse();assertThat(rs.getBoolean(2)).isFalse();}
            }
        }finally{try(var c=connect();var st=c.createStatement()){st.execute("DROP SCHEMA "+schema+" CASCADE");}}
    }

    @Test void deactivationDuringTransferAccountLockWaitCannotGrantOwnership()throws Exception{
        var request=ownership.create(owner,hid,new OwnershipService.Create(mid,proof(owner)));String recipientProof=proof(member);
        var locked=new CountDownLatch(1);var release=new CountDownLatch(1);var pool=Executors.newFixedThreadPool(2);
        try{
            var deactivate=pool.submit(()->new TransactionTemplate(manager).executeWithoutResult(tx->{
                var account=accounts.lockById(member).orElseThrow();locked.countDown();
                try{if(!release.await(10,TimeUnit.SECONDS))throw new IllegalStateException("Timed out waiting for transfer lock");}catch(InterruptedException e){Thread.currentThread().interrupt();throw new IllegalStateException(e);}
                account.deactivate();accounts.saveAndFlush(account);
            }));
            assertThat(locked.await(5,TimeUnit.SECONDS)).isTrue();
            var accept=pool.submit(()->ownership.accept(member,hid,request.requestId(),new OwnershipService.Confirm(recipientProof),"TRANSFER"));
            long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);boolean waiting=false;
            while(System.nanoTime()<deadline){
                Integer count=jdbc.queryForObject("select count(*) from pg_stat_activity where datname=current_database() and pid<>pg_backend_pid() and wait_event_type='Lock' and query like '%account%'",Integer.class);
                if(count!=null&&count>0){waiting=true;break;}Thread.sleep(20);
            }
            assertThat(waiting).as("Transfer must have loaded Account and be waiting for its row lock").isTrue();release.countDown();deactivate.get(10,TimeUnit.SECONDS);
            assertThatThrownBy(()->accept.get(10,TimeUnit.SECONDS)).isInstanceOfSatisfying(ExecutionException.class,e->assertThat(e.getCause()).isInstanceOfSatisfying(com.hsmibot.common.api.ApiException.class,api->assertThat(api.code()).isEqualTo("ACCOUNT_INACTIVE")));
            assertThat(houseRepo.findById(hid).orElseThrow().getOwnerAccount().getAccountId()).isEqualTo(owner);
        }finally{release.countDown();pool.shutdownNow();}
    }

}
