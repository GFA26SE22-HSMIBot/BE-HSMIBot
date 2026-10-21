package com.hsmibot.alert;

import com.hsmibot.account.entity.*;
import com.hsmibot.account.repository.AccountRepository;
import com.hsmibot.alert.entity.*;
import com.hsmibot.alert.repository.*;
import com.hsmibot.alert.service.AlertService;
import com.hsmibot.house.entity.*;
import com.hsmibot.house.repository.*;
import com.hsmibot.push.api.WebPushDtos.SubscriptionRequest;
import com.hsmibot.push.entity.WebPushSubscription;
import com.hsmibot.push.repository.WebPushSubscriptionRepository;
import com.hsmibot.push.service.WebPushService;
import com.hsmibot.robot.entity.Robot;
import com.hsmibot.robot.repository.RobotRepository;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.*;
import java.sql.*; import java.time.*; import java.util.*;
import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@ActiveProfiles(value="postgres-test",inheritProfiles=false)
@EnabledIfEnvironmentVariable(named="PG_AUTH_TEST_URL",matches=".+")
class PostgresAlertPushIntegrationTest {
 private static final String SCHEMA="alert_push_test_"+UUID.randomUUID().toString().replace("-","");
 private static String env(String k,String d){return System.getenv().getOrDefault(k,d);}
 private static Connection connect() throws SQLException{return DriverManager.getConnection(System.getenv("PG_AUTH_TEST_URL"),env("PG_AUTH_TEST_USERNAME",env("SUPABASE_DB_USERNAME","postgres")),env("PG_AUTH_TEST_PASSWORD",env("SUPABASE_DB_PASSWORD","")));}
 @DynamicPropertySource static void database(DynamicPropertyRegistry p) throws SQLException {try(var c=connect();var s=c.createStatement()){s.execute("CREATE SCHEMA "+SCHEMA);}String u=System.getenv("PG_AUTH_TEST_URL");p.add("spring.datasource.url",()->u+(u.contains("?")?"&":"?")+"currentSchema="+SCHEMA);p.add("spring.datasource.username",()->env("PG_AUTH_TEST_USERNAME",env("SUPABASE_DB_USERNAME","postgres")));p.add("spring.datasource.password",()->env("PG_AUTH_TEST_PASSWORD",env("SUPABASE_DB_PASSWORD","")));p.add("spring.datasource.driver-class-name",()->"org.postgresql.Driver");p.add("spring.flyway.schemas",()->SCHEMA);p.add("spring.flyway.enabled",()->true);p.add("spring.jpa.hibernate.ddl-auto",()->"validate");p.add("app.auth.jwt-secret",()->"dGVzdC1vbmx5LWtleS0zMi1ieXRlcy1ub3QtZm9yLXByb2R1Y3Rpb24=");p.add("app.identity.otp-secret",()->"dGVzdC1vb3QtZm9yLXByb2R1Y3Rpb24=");p.add("app.auth.cookie-secure",()->false);p.add("app.identity.mail-from",()->"test@example.com");p.add("app.face.cleanup-enabled",()->false);p.add("app.mapping.cleanup-enabled",()->false);p.add("logging.level.root",()->"WARN");}
 @AfterAll static void cleanup() throws SQLException {try(var c=connect();var s=c.createStatement()){s.execute("DROP SCHEMA "+SCHEMA+" CASCADE");}}
 @Autowired AccountRepository accounts; @Autowired HouseRepository houses; @Autowired HouseMemberRepository members; @Autowired RobotRepository robots; @Autowired AlertRepository alerts; @Autowired AlertRecipientRepository recipients; @Autowired AlertService alertService; @Autowired WebPushService push; @Autowired WebPushSubscriptionRepository subscriptions;
 private Account account(String suffix){var a=new Account();a.setEmail(suffix+"-"+UUID.randomUUID()+"@example.test");a.setFullName(suffix);a.setStatus(AccountStatus.ACTIVE);a.setEmailVerifiedAt(Instant.now());return accounts.save(a);}
 private House house(Account owner,String name){var h=new House();h.setOwnerAccount(owner);h.setHouseName(name);h.setStatus("ACTIVE");h=houses.save(h);var m=new HouseMember();m.setHouse(h);m.setAccount(owner);m.setRole(MemberRole.OWNER);m.setStatus(MemberStatus.ACTIVE);m.setDisplayName(owner.getFullName());m.setJoinedAt(LocalDateTime.now());members.save(m);return h;}
 private void member(House h,Account a){var m=new HouseMember();m.setHouse(h);m.setAccount(a);m.setRole(MemberRole.MEMBER);m.setStatus(MemberStatus.ACTIVE);m.setDisplayName(a.getFullName());m.setJoinedAt(LocalDateTime.now());members.save(m);}
 @Test void unreadAndPushQueueAreScopedByHouseAndDeduped(){
  Account a1=account("house-a-owner"),a2=account("house-a-member"),b1=account("house-b-owner");House ha=house(a1,"A");House hb=house(b1,"B");member(ha,a2);
  Robot ra=new Robot();ra.setHouse(ha);ra.setRobotName("robot-a-1");robots.save(ra);Robot rb=new Robot();rb.setHouse(hb);rb.setRobotName("robot-b-1");robots.save(rb);
  Alert alert=new Alert();alert.setHouse(ha);alert.setAlertType("SMOKE");alert.setSeverity("HIGH");alert.setTitle("Smoke");alert.setMessage("Smoke detected");alert.setStatus("OPEN");alert.setCreatedAt(LocalDateTime.now());alert.setDedupeKey("test-"+UUID.randomUUID());alert=alerts.save(alert);
  AlertRecipient r1=recipient(alert,a1); AlertRecipient r2=recipient(alert,a2);push.upsert(a1.getAccountId(),new SubscriptionRequest("https://push.example.test/"+UUID.randomUUID(),"p256dh","auth"));
  assertThat(alertService.unreadCount(a1.getAccountId())).isEqualTo(1);assertThat(alertService.unreadCount(a2.getAccountId())).isEqualTo(1);assertThat(alertService.unreadCount(b1.getAccountId())).isZero();
  assertThat(push.enqueue(r1)).isEqualTo(1);assertThat(push.enqueue(r1)).isZero();assertThat(push.enqueue(r2)).isZero();assertThat(subscriptions.findByAccountAccountIdAndEnabledTrue(a1.getAccountId())).hasSize(1);
  alertService.markRead(a1.getAccountId(),alert.getAlertId(),true);assertThat(alertService.unreadCount(a1.getAccountId())).isZero();assertThat(alertService.unreadCount(a2.getAccountId())).isEqualTo(1);
  assertThat(robots.findByRobotIdAndHouseHouseId(ra.getRobotId(),ha.getHouseId())).isPresent();assertThat(robots.findByRobotIdAndHouseHouseId(ra.getRobotId(),hb.getHouseId())).isEmpty();
 }
 private AlertRecipient recipient(Alert a,Account account){var r=new AlertRecipient();r.setAlert(a);r.setHouseMember(members.findByHouseHouseIdAndAccountAccountId(a.getHouse().getHouseId(),account.getAccountId()).orElseThrow());r.setDeliveryStatus("PENDING");r.setDeliveryChannel("IN_APP");r.setLocationSnapshot(AlertLocationSnapshot.from(a));return recipients.save(r);}
}
