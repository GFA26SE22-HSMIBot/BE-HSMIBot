package com.hsmibot.house;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.test.context.*;
import org.flywaydb.core.Flyway;
import java.sql.*;
import java.util.UUID;
import static org.assertj.core.api.Assertions.*;

@ActiveProfiles(value="postgres-test",inheritProfiles=false)
@EnabledIfEnvironmentVariable(named="PG_AUTH_TEST_URL",matches=".+")
class PostgresHouseIntegrationTest extends HouseIntegrationTest {
 static final String SCHEMA="house_test_"+UUID.randomUUID().toString().replace("-","");
 static String env(String key,String fallback){return System.getenv().getOrDefault(key,fallback);}
 static Connection connect() throws SQLException {
   return DriverManager.getConnection(System.getenv("PG_AUTH_TEST_URL"),env("PG_AUTH_TEST_USERNAME",env("SUPABASE_DB_USERNAME","postgres")),env("PG_AUTH_TEST_PASSWORD",env("SUPABASE_DB_PASSWORD","")));
 }
 @DynamicPropertySource static void database(DynamicPropertyRegistry p) throws SQLException {
   try(var c=connect();var s=c.createStatement()){s.execute("CREATE SCHEMA "+SCHEMA);}
   com.hsmibot.support.PostgresMigrationCompatibility.prepare(System.getenv("PG_AUTH_TEST_URL"),env("PG_AUTH_TEST_USERNAME",env("SUPABASE_DB_USERNAME","postgres")),env("PG_AUTH_TEST_PASSWORD",env("SUPABASE_DB_PASSWORD","")),SCHEMA);
   String url=System.getenv("PG_AUTH_TEST_URL");
   p.add("spring.datasource.url",()->url+(url.contains("?")?"&":"?")+"currentSchema="+SCHEMA);
   p.add("spring.datasource.username",()->env("PG_AUTH_TEST_USERNAME",env("SUPABASE_DB_USERNAME","postgres")));
   p.add("spring.datasource.password",()->env("PG_AUTH_TEST_PASSWORD",env("SUPABASE_DB_PASSWORD","")));
   p.add("spring.datasource.driver-class-name",()->"org.postgresql.Driver");
   p.add("spring.flyway.schemas",()->SCHEMA);p.add("spring.flyway.enabled",()->true);
   p.add("spring.jpa.hibernate.ddl-auto",()->"validate");
   p.add("app.auth.jwt-secret",()->"dGVzdC1vbmx5LWtleS0zMi1ieXRlcy1ub3QtZm9yLXByb2R1Y3Rpb24=");
   p.add("app.identity.otp-secret",()->"dGVzdC1vbmx5LW90cC1rZXktMzItYnl0ZXMtbm90LXByb2R1Y3Rpb24=");
   p.add("app.auth.cookie-secure",()->false);p.add("app.identity.mail-from",()->"test@example.com");
   p.add("app.face.cleanup-enabled",()->false);p.add("logging.level.root",()->"WARN");p.add("debug",()->false);
 }
 @Test void databaseEnforcesExactlyOneMatchingOwnerAndUniqueAccountMembership() throws Exception {
   try(var c=connect();var s=c.createStatement()){
     c.setSchema(SCHEMA);
     assertThatThrownBy(()->s.execute("INSERT INTO house(house_name,status,owner_account_id) VALUES ('Invalid','ACTIVE',"+owner+")"))
       .isInstanceOf(SQLException.class).hasMessageContaining("exactly one");
     assertThatThrownBy(()->s.execute("DELETE FROM house_member WHERE house_id="+hid+" AND role='OWNER'"))
       .isInstanceOf(SQLException.class).hasMessageContaining("exactly one");
     assertThatThrownBy(()->s.execute("INSERT INTO house_member(house_id,account_id,display_name,role,status) VALUES ("+hid+","+owner+",'Duplicate','MEMBER','ACTIVE')"))
       .isInstanceOf(SQLException.class);
   }
 }
 @Test void v5RejectsLegacyMissingOwnerWithoutChangingData() throws Exception {
   String schema="house_migration_test_"+UUID.randomUUID().toString().replace("-","");
   try(var c=connect();var s=c.createStatement()){
     s.execute("CREATE SCHEMA "+schema);c.setSchema(schema);
     Flyway.configure().dataSource(System.getenv("PG_AUTH_TEST_URL"),env("PG_AUTH_TEST_USERNAME",env("SUPABASE_DB_USERNAME","postgres")),env("PG_AUTH_TEST_PASSWORD",env("SUPABASE_DB_PASSWORD","")))
       .schemas(schema).defaultSchema(schema).target("4").load().migrate();
     s.execute("INSERT INTO house(house_name,status) VALUES ('Legacy','ACTIVE')");
     assertThatThrownBy(()->Flyway.configure().dataSource(System.getenv("PG_AUTH_TEST_URL"),env("PG_AUTH_TEST_USERNAME",env("SUPABASE_DB_USERNAME","postgres")),env("PG_AUTH_TEST_PASSWORD",env("SUPABASE_DB_PASSWORD","")))
       .schemas(schema).defaultSchema(schema).load().migrate()).hasMessageContaining("requires review");
     try(var rows=s.executeQuery("SELECT count(*) FROM house")){rows.next();assertThat(rows.getInt(1)).isEqualTo(1);}
   } finally {
     try(var c=connect();var s=c.createStatement()){s.execute("DROP SCHEMA "+schema+" CASCADE");}
   }
 }
 @AfterAll static void cleanupSchema() throws SQLException {
   try(var c=connect();var s=c.createStatement()){s.execute("DROP SCHEMA "+SCHEMA+" CASCADE");}
 }
}
