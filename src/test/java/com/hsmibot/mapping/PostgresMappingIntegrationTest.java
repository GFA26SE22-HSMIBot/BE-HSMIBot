package com.hsmibot.mapping;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.test.context.*;
import org.flywaydb.core.Flyway;
import java.sql.*;
import java.util.UUID;
import static org.assertj.core.api.Assertions.*;

@ActiveProfiles(value="postgres-test",inheritProfiles=false)
@EnabledIfEnvironmentVariable(named="PG_AUTH_TEST_URL",matches=".+")
class PostgresMappingIntegrationTest extends MappingIntegrationTest {
 static final String SCHEMA="mapping_test_"+UUID.randomUUID().toString().replace("-","");
 static String env(String key,String fallback){return System.getenv().getOrDefault(key,fallback);}
 static Connection connect()throws SQLException{return DriverManager.getConnection(System.getenv("PG_AUTH_TEST_URL"),env("PG_AUTH_TEST_USERNAME",env("SUPABASE_DB_USERNAME","postgres")),env("PG_AUTH_TEST_PASSWORD",env("SUPABASE_DB_PASSWORD","")));}
 @DynamicPropertySource static void database(DynamicPropertyRegistry p)throws SQLException {
   try(var c=connect();var s=c.createStatement()){s.execute("CREATE SCHEMA "+SCHEMA);} com.hsmibot.support.PostgresMigrationCompatibility.prepare(System.getenv("PG_AUTH_TEST_URL"),env("PG_AUTH_TEST_USERNAME",env("SUPABASE_DB_USERNAME","postgres")),env("PG_AUTH_TEST_PASSWORD",env("SUPABASE_DB_PASSWORD","")),SCHEMA);
   String url=System.getenv("PG_AUTH_TEST_URL");
   p.add("spring.datasource.url",()->url+(url.contains("?")?"&":"?")+"currentSchema="+SCHEMA);
   p.add("spring.datasource.username",()->env("PG_AUTH_TEST_USERNAME",env("SUPABASE_DB_USERNAME","postgres")));p.add("spring.datasource.password",()->env("PG_AUTH_TEST_PASSWORD",env("SUPABASE_DB_PASSWORD","")));
   p.add("spring.datasource.driver-class-name",()->"org.postgresql.Driver");p.add("spring.flyway.schemas",()->SCHEMA);
   p.add("spring.flyway.enabled",()->true);p.add("spring.jpa.hibernate.ddl-auto",()->"validate");
   p.add("app.auth.jwt-secret",()->"dGVzdC1vbmx5LWtleS0zMi1ieXRlcy1ub3QtZm9yLXByb2R1Y3Rpb24=");
   p.add("app.identity.otp-secret",()->"dGVzdC1vbmx5LW90cC1rZXktMzItYnl0ZXMtbm90LXByb2R1Y3Rpb24=");
   p.add("app.auth.cookie-secure",()->false);p.add("app.identity.mail-from",()->"test@example.com");
   p.add("app.mapping.cleanup-enabled",()->false);p.add("app.face.cleanup-enabled",()->false);
   p.add("logging.level.root",()->"WARN");p.add("debug",()->false);
 }
 @org.springframework.beans.factory.annotation.Autowired
 org.springframework.transaction.support.TransactionTemplate transactions;

 @Test void mapListAllowsAnotherReaderWhileStillExcludingWriters() {
   transactions.executeWithoutResult(status -> {
     service.list(owner, hid);
     assertHouseReadLock();
   });
 }

 private void assertHouseReadLock() {
   try (var connection = connect(); var statement = connection.createStatement()) {
     connection.setSchema(SCHEMA);
     String row = "select house_id from house where house_id = " + hid;
     try (var rows = statement.executeQuery(row + " for share nowait")) {
       assertThat(rows.next()).isTrue();
     }
     assertThatThrownBy(() -> statement.executeQuery(row + " for update nowait"))
         .isInstanceOfSatisfying(SQLException.class, error -> assertThat(error.getSQLState()).isEqualTo("55P03"));
   } catch (SQLException error) {
     throw new AssertionError(error);
   }
 }
 @Test void databaseRejectsCrossMapGroupMembers()throws Exception{
   var m=imported();var g=service.addGroup(owner,mapId(hid),new com.hsmibot.mapping.dto.MappingDtos.GroupWrite("G",null));
   var other=houses.create(outsider,new com.hsmibot.house.dto.HouseDtos.HouseWrite("Other",null,null)).house().houseId();
   service.importMap(outsider,other,"Other",pgm(),yaml(),eps(),zs());var e=service.endpoints(outsider,mapId(other)).getFirst();
   try(var c=connect();var s=c.createStatement()){
     c.setSchema(SCHEMA);
     assertThatThrownBy(()->s.execute("INSERT INTO endpoint_group_member(endpoint_group_id,endpoint_id,map_id,sequence_no) VALUES ("+
       g.groupId()+","+e.endpointId()+","+m.mapId()+",0)")).isInstanceOf(SQLException.class);
   }
 }
 @Test void v8RejectsUnknownLegacyConfigWithoutDeletingIt()throws Exception{
   String schema="mapping_legacy_test_"+UUID.randomUUID().toString().replace("-","");
   try(var c=connect();var s=c.createStatement()){
     s.execute("CREATE SCHEMA "+schema);c.setSchema(schema);
     Flyway.configure().dataSource(System.getenv("PG_AUTH_TEST_URL"),env("PG_AUTH_TEST_USERNAME",env("SUPABASE_DB_USERNAME","postgres")),env("PG_AUTH_TEST_PASSWORD",env("SUPABASE_DB_PASSWORD","")))
       .schemas(schema).defaultSchema(schema).target("7").load().migrate();
     s.execute("INSERT INTO endpoint_group(group_name) VALUES ('Legacy')");
     assertThatThrownBy(()->Flyway.configure().dataSource(System.getenv("PG_AUTH_TEST_URL"),env("PG_AUTH_TEST_USERNAME",env("SUPABASE_DB_USERNAME","postgres")),env("PG_AUTH_TEST_PASSWORD",env("SUPABASE_DB_PASSWORD","")))
       .schemas(schema).defaultSchema(schema).load().migrate()).hasMessageContaining("requires review");
     try(var rows=s.executeQuery("SELECT group_name FROM endpoint_group")){assertThat(rows.next()).isTrue();assertThat(rows.getString(1)).isEqualTo("Legacy");}
   }finally{try(var c=connect();var s=c.createStatement()){s.execute("DROP SCHEMA "+schema+" CASCADE");}}
 }
 @AfterAll static void dropSchema()throws SQLException{try(var c=connect();var s=c.createStatement()){s.execute("DROP SCHEMA "+SCHEMA+" CASCADE");}}
}
