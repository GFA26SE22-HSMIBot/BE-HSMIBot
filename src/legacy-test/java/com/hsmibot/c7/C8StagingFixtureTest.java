package com.hsmibot.c7;

import com.hsmibot.account.entity.*;
import com.hsmibot.account.repository.AccountRepository;
import com.hsmibot.auth.dto.AuthRequests;
import com.hsmibot.house.service.HouseService;
import com.hsmibot.workflow.mqtt.MqttSettings;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import java.sql.*;
import java.time.Instant;
import java.util.*;
import static com.hsmibot.c7.C7Support.*;
import static org.assertj.core.api.Assertions.*;

/** Only isolated H2 and MockMvc. No staging reads/writes, listener, MQTT or direct JWT issuance. */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.MOCK,properties={
    "spring.config.import=", "spring.datasource.url=jdbc:h2:mem:c8_fixture_offline;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
    "app.robot.mqtt.enabled=false", "app.workflow.backend-executor-delay=3600000",
    "app.workflow.reconciliation-delay=3600000", "app.schedule.enabled=false"})
@ActiveProfiles("test")
class C8StagingFixtureTest {
    @Autowired javax.sql.DataSource source;
    @Autowired AccountRepository accounts;
    @Autowired org.springframework.web.context.WebApplicationContext web;
    @Autowired HouseService houses;
    @Autowired MqttSettings settings;
    Account account;AuthRequests.Login login;
    @BeforeEach void user() {
        account=new Account();account.setEmail("c8-offline-"+UUID.randomUUID()+"@example.test");account.setFullName("Offline staging USER");
        account.setStatus(AccountStatus.ACTIVE);account.setEmailVerifiedAt(Instant.now());
        account.setPasswordHash(new org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder(4).encode("offline-password"));
        account=accounts.saveAndFlush(account);login=new AuthRequests.Login(account.getEmail(),"offline-password");
    }
    @Test void isolatedFixtureIsOwnedAndNormalLoginJwtCanCreateQueuedProductionRun() throws Exception {
        var scope=UUID.randomUUID();tools.jackson.databind.JsonNode fixture;
        try(var db=source.getConnection()) {
            db.setAutoCommit(false);long before=count(db,"select count(*) from gateway_command");
            fixture=C8StagingFixture.provision(db,login,scope);db.commit();
            assertThat(count(db,"select count(*) from gateway_command")).isEqualTo(before);
        }
        assertThat(houses.get(account.getAccountId(),fixture.path("houseId").asLong()).membership().role().name()).isEqualTo("OWNER");
        var f=new Fixture(account.getAccountId(),fixture.path("robotDatabaseId").asLong(),fixture.path("workflowId").asLong());
        C8Runtime.fixture(web,f);
        var mvc=MockMvcBuilders.webAppContextSetup(web).apply(org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity()).build();
        var response=mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/auth/login").header("X-Client-Type","mobile")
            .contentType("application/json").content(JSON.createObjectNode().put("email",login.email()).put("password",login.password()).toString())).andReturn().getResponse();
        assertThat(response.getStatus()).isEqualTo(200);String token=JSON.readTree(response.getContentAsString()).path("data").path("accessToken").asText();
        assertThat(token).isNotBlank();
        settings.setEnabled(true);settings.setRobotDatabaseId(f.robot());
        try {
            var created=mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/workflows/"+f.workflow()+"/runs")
                .header("Authorization","Bearer "+token).contentType("application/json").content("{\"robotId\":"+f.robot()+"}")).andReturn().getResponse();
            assertThat(created.getStatus()).isEqualTo(200);var data=JSON.readTree(created.getContentAsString()).path("data");
            assertThat(data.path("status").asText()).isEqualTo("QUEUED");
            mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/workflow-runs/"+data.path("runId").asLong()+"/cancel").header("Authorization","Bearer "+token))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk());
            try(var db=source.getConnection()){assertThatThrownBy(()->C8StagingFixture.find(db,f.owner(),scope)).hasMessage("C8_FIXTURE_ALREADY_USED");}
        }finally{settings.setEnabled(false);}
    }
    @Test void sameUnusedScopeIsRepeatableWithoutAdditionalRowsOrAccountChanges() throws Exception {
        try(var db=source.getConnection()) {
            db.setAutoCommit(false);var scope=UUID.randomUUID();var first=C8StagingFixture.provision(db,login,scope);db.commit();
            long before=count(db,"select count(*) from house");String hash=account.getPasswordHash();
            assertThat(C8StagingFixture.provision(db,login,scope)).isEqualTo(first);db.commit();
            assertThat(count(db,"select count(*) from house")).isEqualTo(before);
            assertThat(accounts.findById(account.getAccountId()).orElseThrow().getPasswordHash()).isEqualTo(hash);
        }
    }
    @Test void rejectedLoginOrIneligibleAccountWritesNoFixture() throws Exception {
        try(var db=source.getConnection()) {
            db.setAutoCommit(false);long before=count(db,"select count(*) from house");
            assertThatThrownBy(()->C8StagingFixture.provision(db,new AuthRequests.Login(login.email(),"wrong-password"),UUID.randomUUID())).hasMessage("C8_EXISTING_PASSWORD_REQUIRED");
            for(var status:List.of(AccountStatus.PENDING_VERIFICATION,AccountStatus.INACTIVE)) {
                account.setStatus(status);accounts.saveAndFlush(account);
                assertThatThrownBy(()->C8StagingFixture.provision(db,login,UUID.randomUUID())).hasMessage("C8_VERIFIED_USER_REQUIRED");
            }
            account.setStatus(AccountStatus.ACTIVE);account.setSystemRole(SystemRole.ADMIN);accounts.saveAndFlush(account);
            assertThatThrownBy(()->C8StagingFixture.provision(db,login,UUID.randomUUID())).hasMessage("C8_VERIFIED_USER_REQUIRED");
            assertThat(count(db,"select count(*) from house")).isEqualTo(before);db.rollback();
        }
    }
    @Test void rollbackRemovesAllInsertedFixtureRows() throws Exception {
        try(var db=source.getConnection()) {
            db.setAutoCommit(false);var scope=UUID.randomUUID();long before=count(db,"select count(*) from house");
            C8StagingFixture.provision(db,login,scope);db.rollback();
            assertThat(C8StagingFixture.find(db,account.getAccountId(),scope)).isNull();
            assertThat(count(db,"select count(*) from house")).isEqualTo(before);
        }
    }
}
