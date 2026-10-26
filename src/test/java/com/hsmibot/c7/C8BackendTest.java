package com.hsmibot.c7;

import com.hsmibot.workflow.mqtt.*;
import com.hsmibot.workflow.repository.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;
import java.time.*;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static com.hsmibot.c7.C7Support.*;

/** In-process H2 only, no HTTP listener, Paho client, PostgreSQL or ROS. */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.MOCK,properties={
        "spring.config.import=", "spring.datasource.url=jdbc:h2:mem:c8_offline;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
        "app.robot.mqtt.enabled=false","app.workflow.backend-executor-delay=3600000",
        "app.workflow.reconciliation-delay=3600000","app.schedule.enabled=false"})
@ActiveProfiles("test")
class C8BackendTest {
    @Autowired org.springframework.web.context.WebApplicationContext web;
    @Autowired ApplicationContext app;
    @Autowired MqttSettings settings;
    @Autowired MqttCommandService service;
    @Autowired GatewayCommandRepository commands;
    @Autowired WorkflowRunRepository runs;
    @org.springframework.test.context.bean.override.mockito.MockitoSpyBean com.hsmibot.workflow.service.WorkflowRunService runService;
    C8Session session;C8Backend backend;C8Backend.Guard guard;JsonNode h;
    @org.junit.jupiter.api.io.TempDir java.nio.file.Path exportRoot;
    C8PayloadExports exports;
    @BeforeEach void setup() throws Exception {
        var state=java.nio.file.Files.createDirectory(exportRoot.resolve("hsmibot-c8-exports"),java.nio.file.attribute.PosixFilePermissions.asFileAttribute(java.nio.file.attribute.PosixFilePermissions.fromString("rwx------")));
        exports=new C8PayloadExports(C8Attempt.reserve(state));
        session=new C8Session(Clock.systemUTC());guard=new C8Backend.Guard(session,exports);backend=new C8Backend(app,guard);
        settings.setEnabled(true);
    }
    @AfterEach void cleanup(){try{session.close(backend::cancelAndFence);}finally{settings.setEnabled(false);}}
    void queued(){h=backend.createQueued();backend.assertQueued();session.queued(h);}
    void started(){queued();session.start(new C8Session.Permit(h,Instant.now(),Instant.now().plusSeconds(60),"offline-simulated-owner"),backend::start);}
    @Test void runtimeUsesRealAuthenticatedControllersAndPreservesHouseAuthorization() throws Exception {
        var fixture=C7Fixtures.create(app);settings.setRobotDatabaseId(fixture.robot());
        var mvc=org.springframework.test.web.servlet.setup.MockMvcBuilders.webAppContextSetup(web)
                .apply(org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity()).build();
        // Test JWT only. The runtime adapter reads an operator's real token and never issues tokens.
        String token=app.getBean(com.hsmibot.auth.service.JwtService.class).issue(fixture.owner());
        var access=new C8Runtime.HttpAccess((method,path,body)->{
            try {
                var request=org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request(org.springframework.http.HttpMethod.valueOf(method),path)
                        .header("Authorization","Bearer "+token);
                if(body!=null)request.contentType("application/json").content(body);
                var response=mvc.perform(request).andReturn().getResponse();require(response.getStatus()==200,"AUTHENTICATED_HTTP_REJECTED");
                return JSON.readTree(response.getContentAsString()).path("data");
            }catch(Exception e){throw new IllegalStateException("AUTHENTICATED_HTTP_REJECTED");}
        },fixture.owner());
        var actual=new C8Backend(app,guard,fixture,f->{}).authenticated(access);
        try {
            var ids=actual.createQueued();C8Session.validateCommand(ids);actual.assertQueued();
            mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/workflows/"+fixture.workflow()+"/runs")
                    .contentType("application/json").content("{\"robotId\":"+fixture.robot()+"}"))
                    .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isUnauthorized());
            var other=C7Fixtures.create(app);
            mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/workflows/"+fixture.workflow()+"/runs")
                    .header("Authorization","Bearer "+app.getBean(com.hsmibot.auth.service.JwtService.class).issue(other.owner()))
                    .contentType("application/json").content("{\"robotId\":"+fixture.robot()+"}"))
                    .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isForbidden());
            actual.cancelAndFence();assertThat(runs.findById(ids.path("workflowRunId").asLong()).orElseThrow().getStatus()).isEqualTo("CANCELED");
        }finally{actual.cancelAndFence();}
    }
    ObjectNode message(String type,String status) {
        return JSON.createObjectNode().put("schemaVersion",1).put("robotId","hsmibot").put("commandId",h.path("commandId").asLong())
                .put("workflowRunId",h.path("workflowRunId").asLong()).put("stepRunId",h.path("stepRunId").asLong()).put("type",type).put("status",status);
    }
    @Test void freshRealIdsAndCommittedQueueUseExistingFixtureWithoutDispatch() {
        queued();assertThat(h.path("commandId").asLong()).isPositive();assertThat(h.path("workflowRunId").asLong()).isPositive();
        assertThat(h.path("stepRunId").asLong()).isPositive();C8Session.validateCommand(h);
        assertThat(service.prepare(h.path("commandId").asLong(),true)).isNull();
        backend.cancelAndFence();assertThat(service.prepare(h.path("commandId").asLong(),true)).isNull();
        var otherSession=new C8Session(Clock.systemUTC());var other=new C8Backend(app,new C8Backend.Guard(otherSession));
        try {
            var next=other.createQueued();for(String key:List.of("commandId","workflowRunId","stepRunId"))assertThat(next.path(key).asLong()).isGreaterThan(h.path(key).asLong());
        }finally{other.cancelAndFence();}
    }
    @Test void preparedFixtureCanBindProductionMappingWithoutProvisioningAnotherRobot() {
        var f=C7Fixtures.create(app);settings.setRobotDatabaseId(f.robot());
        long robotCount=app.getBean(com.hsmibot.robot.repository.RobotRepository.class).count();
        var recorded=new ArrayList<Fixture>();var prepared=new C8Backend(app,guard,f,recorded::add);
        try {
            var scope=prepared.createQueued();assertThat(scope.path("robotDatabaseId").asLong()).isEqualTo(f.robot());
            assertThat(app.getBean(com.hsmibot.robot.repository.RobotRepository.class).count()).isEqualTo(robotCount);
            assertThat(recorded).containsExactly(f);prepared.assertQueued();
        }finally{prepared.cancelAndFence();}
    }
    @Test void fourMessagesUseProductionOutboxInboxWithDurabilityBeforeAckAndIdempotentDuplicates() throws Exception {
        queued();var observed=new C8BoundedLauncherTest.Simulated(h,Instant.now(),exports,exportRoot.resolve("robot-run"));
        var robotSide=observed.side();robotSide.requireVerifiedContract();robotSide.begin(h);
        var permit=robotSide.poll(h);session.start(permit,backend::start);var published=new ArrayList<JsonNode>();
        MqttWire recording=new MqttWire(){
            public boolean ready(){return true;}
            public void publish(String topic,String payload,long expiry){
                assertThat(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
                if(topic.equals(PREFIX+"result-acks"))assertThat(backend.committed()).isTrue();
                else assertThat(commands.findById(h.path("commandId").asLong()).orElseThrow().getAttempts()).isEqualTo(1);
                published.add(JSON.readTree(payload));
            }
        };
        var wire=(MqttWire)guard.postProcessAfterInitialization(recording,"recording");
        var gatedService=(MqttCommandService)guard.postProcessAfterInitialization(service,"mqttService");
        var outbox=new MqttOutbox(gatedService,wire,settings);outbox.drain();
        assertThat(published).containsExactly(h.path("command"));
        var inbox=(MqttInbound)guard.postProcessAfterInitialization(app.getBean(MqttInbound.class),"inbox");
        var received=message("COMMAND_ACK","RECEIVED");
        inbox.accept(PREFIX+"command-acks",JSON.writeValueAsBytes(received),false,1,wire);
        inbox.accept(PREFIX+"command-acks",JSON.writeValueAsBytes(received),false,1,wire);
        var result=message("STEP_RESULT","SUCCEEDED");result.putObject("output").put("duration_seconds",1);result.putNull("error");
        // Paho's real callback passes its unproxied `this`, not the Spring MqttWire proxy.
        inbox.accept(PREFIX+"step-results",JSON.writeValueAsBytes(result),false,1,recording);
        inbox.accept(PREFIX+"step-results",JSON.writeValueAsBytes(result),false,1,recording);
        assertThat(published).hasSize(3);assertThat(published.get(1).path("status").asText()).isEqualTo("ACCEPTED");assertThat(published.get(2)).isEqualTo(published.get(1));
        outbox.drain();assertThat(published).hasSize(3);assertThat(backend.committed()).isTrue();guard.healthy();
        assertThat(commands.findById(h.path("commandId").asLong()).orElseThrow().getAttempts()).isEqualTo(1);
        // Native observation is simulated; numeric tuple and result are from the real production fixture/inbox.
        backend.verifyTerminal();assertThat(exports.complete()).isTrue();
        assertThat(JSON.readTree(java.nio.file.Files.readString(exports.command())).toString()).isEqualTo(C8NativeRobotSide.sorted(published.getFirst()).toString());
        assertThat(JSON.readTree(java.nio.file.Files.readString(exports.result())).toString()).isEqualTo(C8NativeRobotSide.sorted(result).toString());
        assertThat(JSON.readTree(java.nio.file.Files.readString(exports.ack())).toString()).isEqualTo(C8NativeRobotSide.sorted(published.get(1)).toString());
        robotSide.acceptAfterStop(h);assertThat(robotSide.resultAckPersisted(h)).isTrue();robotSide.stopAndFence();
        assertThat(observed.stopWrites).isEqualTo(1);assertThat(observed.collectArgs).contains("--backend-command","--backend-result","--backend-ack");
    }
    @Test void mismatchedIdsCannotReachProductionInbox() {
        started();session.prepare(h.path("commandId").asLong(),true);service.prepare(h.path("commandId").asLong(),true);session.publication(h.path("command").toString());
        var inbox=(MqttInbound)guard.postProcessAfterInitialization(app.getBean(MqttInbound.class),"inbox");
        MqttWire noPublish=new MqttWire(){public boolean ready(){return true;}public void publish(String t,String p,long e){throw new AssertionError("must not ACK");}};
        var wrong=message("STEP_RESULT","SUCCEEDED").put("stepRunId",Long.MAX_VALUE);wrong.putObject("output").put("duration_seconds",1);wrong.putNull("error");
        assertThatThrownBy(()->inbox.accept(PREFIX+"step-results",JSON.writeValueAsBytes(wrong),false,1,noPublish)).hasMessage("C8_INBOUND_SCOPE");
        assertThat(backend.committed()).isFalse();assertThatThrownBy(guard::healthy).hasMessage("C8_BACKEND_GUARD_FAILED");
    }
    @Test void ambiguousProductionWireSubmissionNeverExportsSuccessOrRepeatsDispatch() {
        started();var calls=new java.util.concurrent.atomic.AtomicInteger();
        MqttWire uncertain=new MqttWire(){public boolean ready(){return true;}public void publish(String t,String p,long e){calls.incrementAndGet();throw new IllegalStateException("AMBIGUOUS_PUBLICATION");}};
        var wire=(MqttWire)guard.postProcessAfterInitialization(uncertain,"uncertain");
        var gated=(MqttCommandService)guard.postProcessAfterInitialization(service,"service");
        var outbox=new MqttOutbox(gated,wire,settings);outbox.drain();outbox.drain();
        assertThat(calls).hasValue(1);assertThat(commands.findById(h.path("commandId").asLong()).orElseThrow().getAttempts()).isEqualTo(1);
        assertThat(exports.complete()).isFalse();assertThat(java.nio.file.Files.exists(exports.command())).isFalse();
        assertThatThrownBy(guard::healthy).hasMessage("C8_BACKEND_GUARD_FAILED");
    }
    @Test void cancellationFencesPartiallyDispatchedRunAndGuardCannotBlindlyRetry() {
        started();long id=h.path("commandId").asLong();
        var gated=(MqttCommandService)guard.postProcessAfterInitialization(service,"service");
        assertThat(gated.prepare(id,true)).isNotNull(); // committed, publication outcome deliberately unknown
        assertThat(gated.prepare(id,true)).isNull();
        session.close(backend::cancelAndFence);assertThat(service.prepare(id,true)).isNull();
        assertThat(commands.findById(id).orElseThrow().getStatus()).isEqualTo("CANCELED");
        assertThat(runs.findById(h.path("workflowRunId").asLong()).orElseThrow().getStatus()).isEqualTo("CANCELED");
    }
    @Test void outboxGuardExcludesUnrelatedPreviousScope() {
        queued();long previous=h.path("commandId").asLong();var old=commands.findById(previous).orElseThrow().getStatus();
        var nextSession=new C8Session(Clock.systemUTC());var nextGuard=new C8Backend.Guard(nextSession);var next=new C8Backend(app,nextGuard);
        try {
            var nextH=next.createQueued();var gated=(MqttCommandService)nextGuard.postProcessAfterInitialization(service,"service");
            assertThat(gated.pending()).containsExactly(nextH.path("commandId").asLong());
            assertThat(commands.findById(previous).orElseThrow().getStatus()).isEqualTo(old);
        }finally{next.cancelAndFence();}
    }
    @Test void fixtureAndRunRollbackTogetherOnCreateFailure() {
        long count=runs.count();long accounts=app.getBean(com.hsmibot.account.repository.AccountRepository.class).count();
        org.mockito.Mockito.doThrow(new IllegalStateException("OFFLINE_ROLLBACK")).when(runService).create(
                org.mockito.ArgumentMatchers.anyLong(),org.mockito.ArgumentMatchers.anyLong(),org.mockito.ArgumentMatchers.any());
        assertThatThrownBy(backend::createQueued).hasMessage("OFFLINE_ROLLBACK");
        assertThat(runs.count()).isEqualTo(count);assertThat(app.getBean(com.hsmibot.account.repository.AccountRepository.class).count()).isEqualTo(accounts);
    }
    @Test void singletonClaimRefusesExistingOwner() throws Exception {
        var db=org.mockito.Mockito.mock(java.sql.Connection.class);var statement=org.mockito.Mockito.mock(java.sql.Statement.class);var result=org.mockito.Mockito.mock(java.sql.ResultSet.class);
        org.mockito.Mockito.when(db.createStatement()).thenReturn(statement);org.mockito.Mockito.when(statement.executeQuery("select pg_try_advisory_lock(70820261024)")).thenReturn(result);
        org.mockito.Mockito.when(result.next()).thenReturn(true);org.mockito.Mockito.when(result.getBoolean(1)).thenReturn(false);
        assertThatThrownBy(()->C8Backend.claim(db)).hasMessage("C8_ANOTHER_BACKEND");
    }
}
