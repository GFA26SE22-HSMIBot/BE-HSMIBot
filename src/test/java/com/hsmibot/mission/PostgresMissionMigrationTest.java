package com.hsmibot.mission;

import com.hsmibot.support.PostgresMigrationCompatibility;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import java.sql.*;
import java.util.UUID;
import static org.assertj.core.api.Assertions.*;

/** Dedicated disposable DB only; intentionally independent of project DB_* and .env. */
@EnabledIfEnvironmentVariable(named="MISSION_MIGRATION_TEST_URL",matches="jdbc:postgresql://127\\.0\\.0\\.1:55440/.*")
class PostgresMissionMigrationTest {
 @Test void v40PreservesHistoryRemovesActiveTablesAndEnforcesInvariants() throws Exception {
  String url=System.getenv("MISSION_MIGRATION_TEST_URL"),user="hau",schema="mission_test_"+UUID.randomUUID().toString().replace("-","");
  try{
   PostgresMigrationCompatibility.prepare(url,user,"",schema);
   var flyway=Flyway.configure().dataSource(url,user,"").schemas(schema).defaultSchema(schema).locations("filesystem:src/main/resources/db/migration").target("39").load();flyway.migrate();
   try(var c=DriverManager.getConnection(url,user,"");var s=c.createStatement()){
    s.execute("SET search_path TO \""+schema+"\"");
    s.execute("INSERT INTO account(email,full_name,status,email_verified_at,system_role) VALUES ('test-v40@example.com','Test','ACTIVE',now(),'USER')");
    c.setAutoCommit(false);
    s.execute("INSERT INTO house(owner_account_id,house_name,status) SELECT account_id,'House','ACTIVE' FROM account WHERE email='test-v40@example.com'");
    s.execute("INSERT INTO house_member(house_id,account_id,role,status,display_name) SELECT house_id,owner_account_id,'OWNER','ACTIVE','Owner' FROM house");c.commit();c.setAutoCommit(true);
    s.execute("INSERT INTO workflow_definition(definition_key,name,created_at) VALUES ('legacy-template','Legacy template',now())");
    s.execute("INSERT INTO robot(house_id,robot_name,status) SELECT house_id,'Fixture','OFFLINE' FROM house LIMIT 1");
    s.execute("INSERT INTO mission(robot_id,requested_by,mission_name,status) SELECT robot_id,(SELECT account_id FROM account WHERE email='test-v40@example.com'),'legacy','QUEUED' FROM robot LIMIT 1");
    var next=Flyway.configure().dataSource(url,user,"").schemas(schema).defaultSchema(schema).locations("filesystem:src/main/resources/db/migration").load();
    assertThatThrownBy(next::migrate).hasMessageContaining("V40 requires");
    s.execute("UPDATE mission SET status='CANCELLED'");next.migrate();next.validate();
    try(var rs=s.executeQuery("SELECT count(*) FROM information_schema.tables WHERE table_schema='"+schema+"' AND table_name IN ('workflow_run','task_run','step_run','workflow_definition','house_workflow_binding','ownership_request','web_push_subscription','map_storage_cleanup')")){rs.next();assertThat(rs.getInt(1)).isZero();}
    // The cancelled legacy Mission survives V40; V47 then seeds exactly one demo Mission on the way
    // to head. Naming both is stricter than counting: a lost or duplicated row still fails here.
    try(var rs=s.executeQuery("SELECT string_agg(mission_name,',' ORDER BY mission_name) FROM mission")){rs.next();assertThat(rs.getString(1)).isEqualTo("Demo Patrol - Map Pending,legacy");}
    try(var rs=s.executeQuery("SELECT count(*) FROM mission WHERE mission_name='legacy' AND status='CANCELLED'")){rs.next();assertThat(rs.getInt(1)).isEqualTo(1);}
    // The archive schema is created by V45 (the repair series renumbered the former V39), so the
    // name follows the migration that actually makes it. The finally block drops this same schema.
    try(var rs=s.executeQuery("SELECT count(*) FROM information_schema.tables WHERE table_schema='"+schema+"_legacy_v45'")){rs.next();assertThat(rs.getInt(1)).isEqualTo(21);}
    try(var rs=s.executeQuery("SELECT count(*) FROM \""+schema+"_legacy_v45\".workflow_definition WHERE definition_key='legacy-template'")){rs.next();assertThat(rs.getInt(1)).isEqualTo(1);}
    s.execute("INSERT INTO workflow(house_id,workflow_key,version_no,workflow_name,status,workflow_type,variable_contract,is_template) SELECT house_id,gen_random_uuid(),1,'Fixture workflow','ACTIVE','PATROL','{}'::jsonb,false FROM house LIMIT 1");
    String admission="INSERT INTO mission(robot_id,requested_by,workflow_id,execution_snapshot,mission_name,status) SELECT r.robot_id,h.owner_account_id,w.workflow_id,'{\"workflow\":{}}'::jsonb,'new mission','QUEUED' FROM robot r JOIN house h ON h.house_id=r.house_id JOIN workflow w ON w.house_id=h.house_id LIMIT 1";
    s.execute(admission);
    assertThatThrownBy(()->s.execute(admission)).isInstanceOf(SQLException.class).hasMessageContaining("uq_mission_active_robot");
    assertThatThrownBy(()->s.execute("UPDATE mission SET execution_snapshot='{}'::jsonb WHERE status='QUEUED'")).isInstanceOf(SQLException.class).hasMessageContaining("immutable");
    var config=new org.hibernate.cfg.Configuration();
    config.setPhysicalNamingStrategy(new org.hibernate.boot.model.naming.PhysicalNamingStrategySnakeCaseImpl());
    config.setProperty("hibernate.connection.url",url);config.setProperty("hibernate.connection.username",user);
    config.setProperty("hibernate.default_schema",schema);config.setProperty("hibernate.hbm2ddl.auto","validate");
    var scanner=new org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider(false);
    scanner.addIncludeFilter(new org.springframework.core.type.filter.AnnotationTypeFilter(jakarta.persistence.Entity.class));
    for(var candidate:scanner.findCandidateComponents("com.hsmibot"))config.addAnnotatedClass(Class.forName(candidate.getBeanClassName()));
    config.buildSessionFactory().close();
    assertThatThrownBy(()->s.execute("UPDATE house SET owner_account_id=NULL")).isInstanceOf(SQLException.class);
    // Restoring no data is necessary: rejected deferred trigger rolled the whole statement back.
    try(var rs=s.executeQuery("SELECT count(*) FROM information_schema.columns WHERE table_schema='"+schema+"' AND table_name='gateway_command' AND column_name='mission_step_id'")){rs.next();assertThat(rs.getInt(1)).isEqualTo(1);}
   }
  }finally{
   try(var c=DriverManager.getConnection(url,user,"");var s=c.createStatement()){
    s.execute("DROP SCHEMA IF EXISTS \""+schema+"_legacy_v45\" CASCADE");s.execute("DROP SCHEMA IF EXISTS \""+schema+"\" CASCADE");
   }
  }
 }
}
