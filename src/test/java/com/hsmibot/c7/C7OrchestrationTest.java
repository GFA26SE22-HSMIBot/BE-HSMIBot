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
}
