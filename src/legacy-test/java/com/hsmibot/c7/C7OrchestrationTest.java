package com.hsmibot.c7;

import com.hsmibot.auth.service.JwtService;
import com.hsmibot.workflow.mqtt.*;
import com.hsmibot.workflow.repository.*;
import com.hsmibot.workflow.service.WorkflowRunService;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.JsonNode;
import java.time.*;
import static com.hsmibot.c7.C7Support.*;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties={"app.robot.mqtt.enabled=false","app.workflow.backend-executor-delay=3600000","app.workflow.reconciliation-delay=3600000","app.schedule.enabled=false"})
@AutoConfigureMockMvc
@ActiveProfiles("test")
class C7OrchestrationTest {
    @Autowired ApplicationContext app;
    @Autowired org.springframework.test.web.servlet.MockMvc mvc;
    @Autowired MqttSettings settings;
    @Autowired MqttCommandService service;
    @Autowired GatewayCommandRepository commands;
    @Autowired WorkflowRunRepository runs;
    Fixture fixture;long run,step,command;String token;
    @BeforeEach void prepareOnlySyntheticFixtureAndQueuedApiRun() throws Exception {
        fixture=C7Fixtures.create(app);settings.setRobotDatabaseId(fixture.robot());settings.setEnabled(true);
        token=app.getBean(JwtService.class).issue(fixture.owner());
        JsonNode created=JSON.readTree(mvc.perform(post("/api/workflows/"+fixture.workflow()+"/runs").header("Authorization","Bearer "+token).contentType("application/json").content("{\"robotId\":"+fixture.robot()+"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).path("data");
        run=created.path("runId").asLong();step=created.path("tasks").get(0).path("steps").get(0).path("stepRunId").asLong();command=commands.findByStepRunStepRunId(step).orElseThrow().getCommandId();
    }
    @AfterEach void close(){settings.setEnabled(false);}
    void startApi() throws Exception {mvc.perform(post("/api/workflow-runs/"+run+"/start").header("Authorization","Bearer "+token)).andExpect(status().isOk());}
    void cancelApi() throws Exception {mvc.perform(post("/api/workflow-runs/"+run+"/cancel").header("Authorization","Bearer "+token)).andExpect(status().isOk());}
    @Test void secondCanceledAttemptCannotReplayTheFirstCommand() throws Exception {
        long oldRun=run,oldStep=step,oldCommand=command;var oldFixture=fixture;
        cancelApi();
        prepareOnlySyntheticFixtureAndQueuedApiRun();
        assertThat(run).isGreaterThan(oldRun);assertThat(step).isGreaterThan(oldStep);assertThat(command).isGreaterThan(oldCommand);
        assertThat(service.prepare(oldCommand,true)).isNull();
        startApi();assertThat(service.prepare(command,true)).isNotNull();cancelApi();
        assertThat(service.prepare(oldCommand,true)).isNull();assertThat(service.prepare(command,true)).isNull();
        try(var c=app.getBean(javax.sql.DataSource.class).getConnection()) {
            c.setReadOnly(true);C7History.canceled(c,new C7History.Prior(oldRun,oldStep,oldCommand,oldFixture));
        }
    }
    @Test void committedQueuedRunHasRealIdsButCannotDispatchUntilStart() throws Exception {
        assertThat(run).isPositive();assertThat(step).isPositive();assertThat(command).isPositive();
        try(var c=app.getBean(javax.sql.DataSource.class).getConnection()) {
            c.setReadOnly(true);var h=handoff(c,fixture,run,step);
            assertThat(h.path("commandId").asLong()).isEqualTo(command);assertThat(h.path("expiresAt").asText()).isNotBlank();
        }
        assertThat(runs.findById(run).orElseThrow().getStatus()).isEqualTo("QUEUED");
        assertThat(service.prepare(command,true)).isNull();assertThat(commands.findById(command).orElseThrow().getAttempts()).isZero();
        startApi();assertThat(service.prepare(command,true)).isNotNull();cancelApi();
    }
    @Test void timeoutCancellationIsDurableAndCannotDispatchOrStartAfterward() throws Exception {
        var phases=new C7Phases();phases.queued(C7PhasesTest.handoff());
        phases.close(()->app.getBean(WorkflowRunService.class).cancel(fixture.owner(),run));
        assertThat(commands.findById(command).orElseThrow().getStatus()).isEqualTo("CANCELED");
        assertThat(service.prepare(command,true)).isNull();
        mvc.perform(post("/api/workflow-runs/"+run+"/start").header("Authorization","Bearer "+token)).andExpect(status().isConflict());
    }
    @Test void ambiguousCommittedStartIsCancelledAndDuplicateStartIsFenced() throws Exception {
        var phases=new C7Phases();var h=C7PhasesTest.handoff();phases.queued(h);
        assertThatThrownBy(()->phases.start(C7PhasesTest.ready(h),Instant.now(),()->{app.getBean(WorkflowRunService.class).start(fixture.owner(),run);throw new IllegalStateException("lost response");})).hasMessage("lost response");
        phases.close(()->app.getBean(WorkflowRunService.class).cancel(fixture.owner(),run));
        assertThat(service.prepare(command,true)).isNull();assertThat(runs.findById(run).orElseThrow().getStatus()).isEqualTo("CANCELED");
    }
    @Test void acceptedResultUsesExistingStateMachineAndDuplicateResultIsIdempotent() throws Exception {
        startApi();service.prepare(command,true);
        var common=JSON.createObjectNode().put("schemaVersion",1).put("robotId","hsmibot").put("commandId",command).put("workflowRunId",run).put("stepRunId",step);
        var receipt=common.deepCopy().put("type","COMMAND_ACK").put("status","RECEIVED");service.receive(receipt);
        var result=common.deepCopy().put("type","STEP_RESULT").put("status","SUCCEEDED");result.putObject("output").put("duration_seconds",1);result.putNull("error");
        String ack=service.receive(result);assertThat(service.receive(result)).isEqualTo(ack);
        assertThat(runs.findById(run).orElseThrow().getStatus()).isEqualTo("SUCCEEDED");
        assertThat(commands.findById(command).orElseThrow().getStatus()).isEqualTo("ACKED");
    }
    @Test void draftWaitCompletesThroughProductionOutboxAndInboxWithoutActivation() throws Exception {
        var workflows=app.getBean(WorkflowRepository.class);
        assertThat(workflows.findById(fixture.workflow()).orElseThrow().getStatus()).isEqualTo(com.hsmibot.workflow.entity.WorkflowStatus.DRAFT);
        assertThat(app.getBean(com.hsmibot.workflow.service.WorkflowService.class).validate(fixture.owner(),
                app.getBean(com.hsmibot.robot.repository.RobotRepository.class).findById(fixture.robot()).orElseThrow().getHouse().getHouseId(),fixture.workflow()).issues())
                .anyMatch(issue->issue.path().endsWith("stepType")&&issue.code().equals("WORKFLOW_STATIC_CONFIG_INVALID"));
        var publications=new java.util.ArrayList<JsonNode>();var acks=new java.util.ArrayList<JsonNode>();
        MqttWire observed=new MqttWire(){
            public boolean ready(){return true;}
            public void publish(String topic,String payload,long expiry){
                assertThat(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
                try(var c=app.getBean(javax.sql.DataSource.class).getConnection();var s=c.prepareStatement("select r.status,t.status,s.status,g.status,g.attempts from gateway_command g join step_run s on s.step_run_id=g.step_run_id join task_run t on t.task_run_id=s.task_run_id join workflow_run r on r.run_id=t.workflow_run_id where g.command_id=?")) {
                    c.setReadOnly(true);s.setLong(1,command);
                    try(var r=s.executeQuery()) {
                        assertThat(r.next()).isTrue();assertThat(r.getInt(5)).isEqualTo(1);
                        if(topic.equals(PREFIX+"commands")) {
                            assertThat(r.getString(1)).isEqualTo("RUNNING");assertThat(r.getString(3)).isEqualTo("DISPATCHED");assertThat(r.getString(4)).isEqualTo("DELIVERED");publications.add(JSON.readTree(payload));
                        }else {
                            assertThat(topic).isEqualTo(PREFIX+"result-acks");
                            assertThat(r.getString(1)).isEqualTo("SUCCEEDED");assertThat(r.getString(2)).isEqualTo("SUCCEEDED");assertThat(r.getString(3)).isEqualTo("SUCCEEDED");assertThat(r.getString(4)).isEqualTo("ACKED");acks.add(JSON.readTree(payload));
                        }
                    }
                }catch(Exception e){throw new AssertionError("committed state must precede publication",e);}
            }
        };
        var probe=new C7Backend.Probe(null);var gated=(MqttWire)probe.postProcessAfterInitialization(observed,"offline-wire");
        var outbox=new MqttOutbox(service,gated,settings);
        outbox.drain();assertThat(publications).isEmpty();
        tools.jackson.databind.node.ObjectNode h;
        try(var c=app.getBean(javax.sql.DataSource.class).getConnection()){c.setReadOnly(true);h=handoff(c,fixture,run,step);}
        probe.phases.queued(h);probe.phases.start(C7PhasesTest.ready(h),Instant.now(),()->{try{startApi();}catch(Exception e){throw new AssertionError(e);}});
        outbox.drain();assertThat(publications).hasSize(1);var cmd=publications.getFirst();
        assertThat(cmd.path("stepType").asText()).isEqualTo("CONDITION");assertThat(cmd.path("action").asText()).isEqualTo("WAIT");
        assertThat(cmd.path("input").path("duration_seconds").isIntegralNumber()).isTrue();assertThat(cmd.path("input").toString()).isEqualTo("{\"duration_seconds\":1}");
        var common=JSON.createObjectNode().put("schemaVersion",1).put("robotId","hsmibot").put("commandId",command).put("workflowRunId",run).put("stepRunId",step);
        var inbox=app.getBean(MqttInbound.class);
        inbox.accept(PREFIX+"command-acks",JSON.writeValueAsBytes(common.deepCopy().put("type","COMMAND_ACK").put("status","RECEIVED")),false,1,gated);
        var result=common.deepCopy().put("type","STEP_RESULT").put("status","SUCCEEDED");result.putObject("output").put("duration_seconds",1);result.putNull("error");
        inbox.accept(PREFIX+"step-results",JSON.writeValueAsBytes(result),false,1,gated);
        assertThat(acks).hasSize(1);assertThat(acks.getFirst().path("status").asText()).isEqualTo("ACCEPTED");
        assertThat(service.pending()).doesNotContain(command);outbox.drain();assertThat(publications).hasSize(1);
        assertThat(workflows.findById(fixture.workflow()).orElseThrow().getStatus()).isEqualTo(com.hsmibot.workflow.entity.WorkflowStatus.DRAFT);
        mvc.perform(get("/api/workflow-runs/"+run).header("Authorization","Bearer "+token)).andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("SUCCEEDED"));
    }
}
