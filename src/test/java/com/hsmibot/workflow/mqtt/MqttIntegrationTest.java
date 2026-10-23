package com.hsmibot.workflow.mqtt;

import com.hsmibot.account.entity.*;
import com.hsmibot.account.repository.AccountRepository;
import com.hsmibot.house.dto.HouseDtos.HouseWrite;
import com.hsmibot.house.repository.HouseRepository;
import com.hsmibot.house.service.HouseService;
import com.hsmibot.robot.entity.Robot;
import com.hsmibot.robot.repository.RobotRepository;
import com.hsmibot.workflow.dto.GatewayDtos.Ack;
import com.hsmibot.workflow.dto.WorkflowRunDtos.Create;
import com.hsmibot.workflow.entity.*;
import com.hsmibot.workflow.repository.*;
import com.hsmibot.workflow.service.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.json.JsonMapper;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.nio.charset.StandardCharsets;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@SpringBootTest(properties={"app.robot.mqtt.enabled=false","app.robot.gateway.shared-secret=test-secret",
        "app.workflow.backend-executor-delay=3600000","app.workflow.reconciliation-delay=3600000"})
@org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
@ActiveProfiles("test")
class MqttIntegrationTest {
    @Autowired org.springframework.test.web.servlet.MockMvc mvc;
    @Autowired com.hsmibot.auth.service.JwtService jwt;
    @Autowired AccountRepository accounts;
    @Autowired HouseService houses;
    @Autowired HouseRepository houseRepository;
    @Autowired RobotRepository robots;
    @Autowired WorkflowRepository workflows;
    @Autowired WorkflowTaskRepository tasks;
    @Autowired TaskStepRepository definitions;
    @Autowired WorkflowRunRepository runs;
    @Autowired StepRunRepository steps;
    @Autowired GatewayCommandRepository commands;
    @Autowired GatewayMessageRepository messages;
    @Autowired WorkflowRunService runService;
    @Autowired BackendStepExecutor backend;
    @Autowired RobotGatewayService gateway;
    @Autowired MqttCommandService service;
    @Autowired MqttInbound inbound;
    @Autowired MqttContract contract;
    @Autowired MqttSettings settings;
    @Autowired PlatformTransactionManager tm;
    @Autowired JsonMapper json;
    @org.springframework.test.context.bean.override.mockito.MockitoSpyBean WorkflowContextService context;
    @Autowired org.springframework.context.ApplicationContext applicationContext;
    Long accountId, robotId, workflowId, runId, stepId, commandId;

    @BeforeEach void setup() throws Exception {
        var a=new Account(); a.setEmail(UUID.randomUUID()+"@example.com"); a.setFullName("MQTT test");
        a.setStatus(AccountStatus.ACTIVE); a.setEmailVerifiedAt(Instant.now()); a=accounts.saveAndFlush(a); accountId=a.getAccountId();
        var h=houses.create(accountId,new HouseWrite("MQTT test",null,null)).house().houseId();
        var r=new Robot(); r.setHouse(houseRepository.findById(h).orElseThrow()); r.setRobotName("hsmibot");
        r.setSerialNumber("test-"+UUID.randomUUID()); r.setStatus("OFFLINE"); r=robots.saveAndFlush(r); robotId=r.getRobotId();
        settings.setRobotDatabaseId(robotId); settings.setEnabled(true); settings.setRetrySeconds(1);
        var w=new Workflow(); w.setHouse(r.getHouse()); w.setWorkflowKey(UUID.randomUUID()); w.setVersionNo(1);
        w.setWorkflowName("MQTT WAIT"); w.setStatus(WorkflowStatus.ACTIVE); w.setVariableContract(Map.of()); w=workflows.saveAndFlush(w); workflowId=w.getWorkflowId();
        var t=new WorkflowTask(); t.setWorkflow(w); t.setSequenceNo(1); t.setTaskName("Wait task"); t.setStatus(DefinitionStatus.ENABLED); t=tasks.saveAndFlush(t);
        var s=new TaskStep(); s.setWorkflowTask(t); s.setSequenceNo(1); s.setStepName("Wait one second"); s.setStepType("CONDITION");
        s.setAction("WAIT"); s.setParamIn("{\"duration_seconds\":1}"); s.setTimeoutSeconds(120); s.setStaticConfig(Map.of());
        s.setInputContract(Map.of()); s.setOutputMapping(Map.of()); s.setStatus(DefinitionStatus.ENABLED); definitions.saveAndFlush(s);
        var response=mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/workflows/"+workflowId+"/runs")
                .header("Authorization","Bearer "+jwt.issue(accountId)).contentType("application/json").content("{\"robotId\":"+robotId+"}"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk()).andReturn().getResponse().getContentAsString();
        var created=json.readTree(response).path("data"); runId=created.path("runId").asLong();
        stepId=created.path("tasks").get(0).path("steps").get(0).path("stepRunId").asLong();
        commandId=commands.findByStepRunStepRunId(stepId).orElseThrow().getCommandId();
    }
    @AfterEach void disable() { settings.setEnabled(false); }
    private byte[] payload(String type,String status) {
        return ("{\"schemaVersion\":1,\"type\":\""+type+"\",\"robotId\":\"hsmibot\",\"commandId\":"+commandId
                +",\"workflowRunId\":"+runId+",\"stepRunId\":"+stepId+",\"status\":\""+status+"\""
                +("STEP_RESULT".equals(type)?",\"output\":{\"duration_seconds\":1},\"error\":null":"")+"}").getBytes(StandardCharsets.UTF_8);
    }
    private void dispatch() { runService.start(accountId,runId); assertThat(service.prepare(commandId)).isNotNull(); }
    private void result(MqttWire wire) { inbound.accept(settings.results(),payload("STEP_RESULT","SUCCEEDED"),false,1,wire); }
    private TransactionTemplate tx() { return new TransactionTemplate(tm); }
    private void expire() { tx().executeWithoutResult(s->commands.findById(commandId).orElseThrow().setExpiresAt(LocalDateTime.now().minusSeconds(1))); }

    @Test void realMqtt5TlsWireCompletesNewRunAndReconnects(@org.junit.jupiter.api.io.TempDir java.nio.file.Path directory) throws Exception {
        try(var broker=new Mqtt5TlsFixture(directory)) {
            settings.setUri(broker.uri()); settings.setUsername("backend-test"); settings.setPassword("test-only-password");
            try(var wire=wire(broker)) {
                awaitReady(wire); runService.start(accountId,runId);
                new MqttOutbox(service,wire,settings).drain();
                var command=broker.published.poll(10,TimeUnit.SECONDS); assertThat(command).isNotNull();
                assertThat(command.topic()).isEqualTo(settings.commands());
                assertThat(json.readTree(command.payload()).path("commandId").asLong()).isEqualTo(commandId);
                broker.deliver(settings.commandAcks(),new String(payload("COMMAND_ACK","RECEIVED"),StandardCharsets.UTF_8));
                broker.disconnect();
                // Reconnect resubscribes; the committed queue is the only source of outbound retry.
                Thread.sleep(100); awaitReady(wire);
                broker.deliver(settings.results(),new String(payload("STEP_RESULT","SUCCEEDED"),StandardCharsets.UTF_8));
                var ack=broker.published.poll(10,TimeUnit.SECONDS); assertThat(ack).isNotNull();
                assertThat(ack.topic()).isEqualTo(settings.resultAcks());
                assertThat(runs.findById(runId).orElseThrow().getStatus()).isEqualTo("SUCCEEDED");
                assertThat(steps.findById(stepId).orElseThrow().getStatus()).isEqualTo("SUCCEEDED");
            }
        }
    }
    private PahoMqttWire wire(Mqtt5TlsFixture broker) throws Exception { return new PahoMqttWire(settings,inbound,broker.clientSockets()); }
    private void awaitReady(PahoMqttWire wire) throws Exception {
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(15);
        while(System.nanoTime()<deadline) {if(wire.ready())return;Thread.sleep(20);}
        fail("MQTT TLS client did not connect/subscribe");
    }

    @Test void newlyCreatedRunSucceedsThroughMqttAndResultIsCommittedBeforeAck() {
        var wire=mock(MqttWire.class); when(wire.ready()).thenReturn(true);
        doAnswer(inv->{
            assertThat(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            assertThat(runs.findById(runId).orElseThrow().getStatus()).isEqualTo("SUCCEEDED");
            assertThat(steps.findById(stepId).orElseThrow().getOutputData()).isEqualTo("{\"duration_seconds\":1}");
            assertThat(messages.findByMessageId("mqtt:result:"+commandId)).isPresent(); return null;
        }).when(wire).publish(eq(settings.resultAcks()),anyString(),anyLong());
        runService.start(accountId,runId);
        new MqttOutbox(service,wire,settings).drain();
        verify(wire).publish(eq(settings.commands()),contains("\"action\":\"WAIT\""),anyLong());
        inbound.accept(settings.commandAcks(),payload("COMMAND_ACK","RECEIVED"),false,1,wire);
        assertThat(steps.findById(stepId).orElseThrow().getStatus()).isEqualTo("DISPATCHED");
        result(wire); expire(); result(wire);
        verify(wire,times(2)).publish(eq(settings.resultAcks()),anyString(),anyLong());
        assertThat(commands.findById(commandId).orElseThrow().getStatus()).isEqualTo("ACKED");
    }
    @Test void waitCannotExecuteInBackendOrLegacyHttpEvenWhenMqttIsLaterDisabled() {
        settings.setEnabled(false);
        tx().executeWithoutResult(s->backend.execute(steps.findById(stepId).orElseThrow()));
        assertThat(steps.findById(stepId).orElseThrow().getStatus()).isEqualTo("QUEUED");
        assertThat(gateway.poll(robotId,50,"test-secret")).isEmpty();
        assertThatThrownBy(()->gateway.ack(robotId,stepId,new Ack("legacy","SUCCEEDED",null,null),"test-secret"))
                .hasMessageContaining("MQTT");
    }
    @Test void enablingMqttDoesNotConvertSuccessorOfAnExistingLegacyRun() {
        settings.setEnabled(false);
        tx().executeWithoutResult(status->{
            var wait=steps.findById(stepId).orElseThrow().getTaskStep();wait.setSequenceNo(2);definitions.saveAndFlush(wait);
            var receive=new TaskStep();receive.setWorkflowTask(wait.getWorkflowTask());receive.setSequenceNo(1);receive.setStepName("Legacy receive");
            receive.setStepType("COMMUNICATE");receive.setAction("RECEIVE_COMMAND");receive.setParamIn("{\"input_type\":\"TEXT\"}");
            receive.setTimeoutSeconds(120);receive.setStaticConfig(Map.of());receive.setInputContract(Map.of());receive.setOutputMapping(Map.of());receive.setStatus(DefinitionStatus.ENABLED);definitions.saveAndFlush(receive);
        });
        var legacy=runService.create(accountId,workflowId,new Create(robotId));
        runService.start(accountId,legacy.runId());settings.setEnabled(true);
        var command=gateway.poll(robotId,10,"test-secret").getFirst();
        gateway.ack(robotId,command.stepRunId(),new Ack("legacy-result-"+UUID.randomUUID(),"SUCCEEDED","{}",null),"test-secret");
        Long waitId=legacy.tasks().getFirst().steps().get(1).stepRunId();
        assertThat(steps.findById(waitId).orElseThrow().getStatus()).isEqualTo("QUEUED");
        assertThat(commands.findByStepRunStepRunId(waitId)).isEmpty();
    }
    @Test void unstartedRunDoesNotPublishAndCommitPrecedesCommandPublication() {
        var wire=mock(MqttWire.class); when(wire.ready()).thenReturn(true);
        new MqttOutbox(service,wire,settings).drain(); verify(wire,never()).publish(anyString(),anyString(),anyLong());
        runService.start(accountId,runId);
        doAnswer(inv->{
            assertThat(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            assertThat(commands.findById(commandId).orElseThrow().getAttempts()).isEqualTo(1);
            assertThat(steps.findById(stepId).orElseThrow().getStatus()).isEqualTo("DISPATCHED"); return null;
        }).when(wire).publish(anyString(),anyString(),anyLong());
        new MqttOutbox(service,wire,settings).drain();
    }
    @Test void restartRecoversCommittedOutboxAfterFailedPublishWithSameCommandIdentity() {
        runService.start(accountId,runId);
        var offline=mock(MqttWire.class); when(offline.ready()).thenReturn(true);
        doThrow(new IllegalStateException("offline")).when(offline).publish(anyString(),anyString(),anyLong());
        new MqttOutbox(service,offline,settings).drain();
        tx().executeWithoutResult(s->commands.findById(commandId).orElseThrow().setDeliveredAt(LocalDateTime.now().minusSeconds(5)));
        var restarted=mock(MqttWire.class); when(restarted.ready()).thenReturn(true);
        new MqttOutbox(service,restarted,settings).drain();
        verify(restarted).publish(eq(settings.commands()),contains("\"commandId\":"+commandId),anyLong());
        assertThat(commands.findById(commandId).orElseThrow().getAttempts()).isEqualTo(2);
        result(restarted);
        assertThat(runs.findById(runId).orElseThrow().getStatus()).isEqualTo("SUCCEEDED");
    }
    @Test void expiredUnsentAndDeliveredCommandsDoNotExecuteOrAckResults() {
        expire(); assertThat(service.prepare(commandId)).isNull();
        assertThat(commands.findById(commandId).orElseThrow().getStatus()).isEqualTo("EXPIRED");
        assertThat(steps.findById(stepId).orElseThrow().getStatus()).isEqualTo("CANCELED");
        var wire=mock(MqttWire.class);
        assertThatThrownBy(()->result(wire)).isInstanceOf(com.hsmibot.common.api.ApiException.class);
        verifyNoInteractions(wire);
    }
    @Test void lateDeliveryPersistsReconciliationWithoutResultAck() {
        dispatch(); expire(); var wire=mock(MqttWire.class); result(wire);
        assertThat(commands.findById(commandId).orElseThrow().getStatus()).isEqualTo("EXPIRED");
        assertThat(steps.findById(stepId).orElseThrow().getStatus()).isEqualTo("RECONCILING");
        assertThat(runs.findById(runId).orElseThrow().getStatus()).isEqualTo("RECONCILING"); verifyNoInteractions(wire);
    }
    @Test void rejectsMalformedSpoofedRetainedWrongMappingAndPrematureResults() {
        var wire=mock(MqttWire.class);
        assertThatThrownBy(()->result(wire)).isInstanceOf(com.hsmibot.common.api.ApiException.class);
        dispatch();
        String valid=new String(payload("STEP_RESULT","SUCCEEDED"),StandardCharsets.UTF_8);
        for (String bad:List.of("{}",valid.replace("hsmibot","other"),valid.replace("\"duration_seconds\":1","\"duration_seconds\":2"),
                valid.replace("\"workflowRunId\":"+runId,"\"workflowRunId\":999999"),valid.replace("\"schemaVersion\":1","\"schemaVersion\":2"),
                valid.replace("\"commandId\":"+commandId,"\"commandId\":\""+commandId+"\""),valid+"{}",
                valid.replace("\"schemaVersion\":1","\"schemaVersion\":1,\"schemaVersion\":1")))
            assertThatThrownBy(()->inbound.accept(settings.results(),bad.getBytes(StandardCharsets.UTF_8),false,1,wire)).isInstanceOf(com.hsmibot.common.api.ApiException.class);
        assertThatThrownBy(()->inbound.accept(settings.results(),payload("STEP_RESULT","SUCCEEDED"),true,1,wire)).isInstanceOf(com.hsmibot.common.api.ApiException.class);
        assertThatThrownBy(()->inbound.accept(settings.results(),payload("STEP_RESULT","SUCCEEDED"),false,0,wire)).isInstanceOf(com.hsmibot.common.api.ApiException.class);
        assertThatThrownBy(()->inbound.accept("unauthorized/topic",payload("STEP_RESULT","SUCCEEDED"),false,1,wire)).isInstanceOf(com.hsmibot.common.api.ApiException.class);
        verifyNoInteractions(wire);
    }
    @Test void canceledRunRejectsLateResult() {
        dispatch(); runService.cancel(accountId,runId); var wire=mock(MqttWire.class);
        assertThatThrownBy(()->result(wire)).isInstanceOf(com.hsmibot.common.api.ApiException.class); verifyNoInteractions(wire);
    }
    @Test void concurrentDuplicateResultIsCommittedOnce() throws Exception {
        dispatch(); var wire=mock(MqttWire.class);
        try(var pool=Executors.newFixedThreadPool(2)) {
            var first=pool.submit(()->result(wire)); var second=pool.submit(()->result(wire));
            first.get(10,TimeUnit.SECONDS); second.get(10,TimeUnit.SECONDS);
        }
        assertThat(runs.findById(runId).orElseThrow().getStatus()).isEqualTo("SUCCEEDED");
        assertThat(messages.findByMessageId("mqtt:result:"+commandId)).isPresent();
        verify(wire,times(2)).publish(eq(settings.resultAcks()),anyString(),anyLong());
    }
    @Test void duplicateConflictDoesNotOverwriteResult() {
        dispatch(); var wire=mock(MqttWire.class); result(wire);
        String conflict=new String(payload("STEP_RESULT","SUCCEEDED"),StandardCharsets.UTF_8)
                .replace("\"SUCCEEDED\"","\"FAILED\"").replace("\"output\":{\"duration_seconds\":1},\"error\":null","\"output\":null,\"error\":\"Wait failed\"");
        assertThatThrownBy(()->inbound.accept(settings.results(),conflict.getBytes(StandardCharsets.UTF_8),false,1,wire)).hasMessageContaining("payload khác");
        assertThat(steps.findById(stepId).orElseThrow().getStatus()).isEqualTo("SUCCEEDED");
    }
    @Test void commitFailureRollsBackResultAndDoesNotAck() {
        dispatch(); var wire=mock(MqttWire.class);
        doAnswer(inv->{inv.callRealMethod();
            org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                new org.springframework.transaction.support.TransactionSynchronization() {
                    @Override public void beforeCommit(boolean readOnly) {throw new org.springframework.dao.DataIntegrityViolationException("test commit failure");}
                });return null;
        }).when(context).record(any());
        try {
            assertThatThrownBy(()->result(wire)).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
            verifyNoInteractions(wire);
            assertThat(steps.findById(stepId).orElseThrow().getStatus()).isEqualTo("DISPATCHED");
            assertThat(messages.findByMessageId("mqtt:result:"+commandId)).isEmpty();
        } finally {reset(context);}
        result(wire);
        assertThat(runs.findById(runId).orElseThrow().getStatus()).isEqualTo("SUCCEEDED");
    }
    @Test void mqttNetworkComponentsAreAbsentByDefault() {
        assertThat(applicationContext.getBeansOfType(PahoMqttWire.class)).isEmpty();
        assertThat(applicationContext.getBeansOfType(MqttOutbox.class)).isEmpty();
    }
    @Test void httpRequiresJwtAndHouseMembership() throws Exception {
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/workflows/"+workflowId+"/runs")
                .contentType("application/json").content("{\"robotId\":"+robotId+"}"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isUnauthorized());
        var a=new Account(); a.setEmail(UUID.randomUUID()+"@example.com");a.setFullName("Outsider");a.setStatus(AccountStatus.ACTIVE);a.setEmailVerifiedAt(Instant.now());a=accounts.saveAndFlush(a);
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/workflows/"+workflowId+"/runs")
                .header("Authorization","Bearer "+jwt.issue(a.getAccountId())).contentType("application/json").content("{\"robotId\":"+robotId+"}"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isForbidden());
    }
    @Test void unsupportedWaitDurationIsRejectedBeforeCreatingAnotherRun() {
        tx().executeWithoutResult(s->definitions.findById(steps.findById(stepId).orElseThrow().getTaskStep().getTaskStepId()).orElseThrow().setParamIn("{\"duration_seconds\":2}"));
        assertThatThrownBy(()->runService.create(accountId,workflowId,new Create(robotId))).hasMessageContaining("duration_seconds=1");
    }

    @Test void transactionRollbackNeverPublishesResultAck() {
        dispatch(); var wire=mock(MqttWire.class);
        assertThatThrownBy(()->tx().executeWithoutResult(s->{result(wire); s.setRollbackOnly();}))
                .isInstanceOf(org.springframework.transaction.IllegalTransactionStateException.class);
        // This test deliberately calls from an outer transaction: production entry has none.
        // Guarded by MqttInbound below so an accidental transactional caller cannot ACK uncommitted data.
        verifyNoInteractions(wire);
        assertThat(steps.findById(stepId).orElseThrow().getStatus()).isEqualTo("DISPATCHED");
    }
}
