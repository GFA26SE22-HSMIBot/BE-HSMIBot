package com.hsmibot.workflow.mqtt;

import com.hsmibot.HsmibotApplication;
import com.hsmibot.account.entity.*;
import com.hsmibot.account.repository.AccountRepository;
import com.hsmibot.house.dto.HouseDtos.HouseWrite;
import com.hsmibot.house.repository.HouseRepository;
import com.hsmibot.house.service.HouseService;
import com.hsmibot.robot.entity.Robot;
import com.hsmibot.robot.repository.RobotRepository;
import com.hsmibot.workflow.dto.WorkflowRunDtos.Create;
import com.hsmibot.workflow.entity.*;
import com.hsmibot.workflow.repository.*;
import com.hsmibot.workflow.service.WorkflowRunService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import java.nio.file.Path;
import java.time.Instant;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Closes the whole application context/connection pool, then recovers from an on-disk DB. */
class MqttRestartTest {
    private ConfigurableApplicationContext start(Path db, String ddl) {
        return new SpringApplicationBuilder(HsmibotApplication.class).profiles("test").run(
                "--server.port=0","--spring.datasource.url=jdbc:h2:file:"+db+";MODE=PostgreSQL",
                "--spring.jpa.hibernate.ddl-auto="+ddl,"--app.robot.mqtt.enabled=false",
                "--app.workflow.backend-executor-delay=3600000","--app.workflow.reconciliation-delay=3600000",
                "--spring.main.banner-mode=off","--logging.level.root=ERROR");
    }
    @Test void committedOutboxAndResultSurviveCompleteBackendRestart(@TempDir Path directory) {
        Long robotId,runId,stepId,commandId;
        var db=directory.resolve("restart");
        try(var first=start(db,"create")) {
            var accounts=first.getBean(AccountRepository.class);
            var a=new Account();a.setEmail("restart@example.com");a.setFullName("Restart test");a.setStatus(AccountStatus.ACTIVE);a.setEmailVerifiedAt(Instant.now());a=accounts.saveAndFlush(a);
            Long houseId=first.getBean(HouseService.class).create(a.getAccountId(),new HouseWrite("Restart fixture",null,null)).house().houseId();
            var robot=new Robot();robot.setHouse(first.getBean(HouseRepository.class).findById(houseId).orElseThrow());robot.setRobotName("hsmibot");robot.setSerialNumber("restart-test");robot.setStatus("OFFLINE");robot=first.getBean(RobotRepository.class).saveAndFlush(robot);robotId=robot.getRobotId();
            var settings=first.getBean(MqttSettings.class);settings.setRobotDatabaseId(robotId);settings.setEnabled(true);
            var w=new Workflow();w.setHouse(robot.getHouse());w.setWorkflowKey(UUID.randomUUID());w.setVersionNo(1);w.setWorkflowName("Restart WAIT");w.setVariableContract(Map.of());w.setStatus(WorkflowStatus.ACTIVE);w=first.getBean(WorkflowRepository.class).saveAndFlush(w);
            var t=new WorkflowTask();t.setWorkflow(w);t.setTaskName("Wait");t.setSequenceNo(1);t.setStatus(DefinitionStatus.ENABLED);t=first.getBean(WorkflowTaskRepository.class).saveAndFlush(t);
            var s=new TaskStep();s.setWorkflowTask(t);s.setStepName("Wait");s.setStepType("CONDITION");s.setAction("WAIT");s.setSequenceNo(1);s.setParamIn("{\"duration_seconds\":1}");s.setTimeoutSeconds(120);s.setStatus(DefinitionStatus.ENABLED);s.setStaticConfig(Map.of());s.setInputContract(Map.of());s.setOutputMapping(Map.of());first.getBean(TaskStepRepository.class).saveAndFlush(s);
            var runService=first.getBean(WorkflowRunService.class);var created=runService.create(a.getAccountId(),w.getWorkflowId(),new Create(robotId));runId=created.runId();stepId=created.tasks().getFirst().steps().getFirst().stepRunId();
            runService.start(a.getAccountId(),runId);
            commandId=first.getBean(GatewayCommandRepository.class).findByStepRunStepRunId(stepId).orElseThrow().getCommandId();
            // Simulate crash window after dispatch commit, before publication to broker.
            assertThat(first.getBean(MqttCommandService.class).prepare(commandId)).isNotNull();
        }
        try(var second=start(db,"validate")) {
            var settings=second.getBean(MqttSettings.class);settings.setRobotDatabaseId(robotId);
            var tx=new org.springframework.transaction.support.TransactionTemplate(second.getBean(org.springframework.transaction.PlatformTransactionManager.class));
            tx.executeWithoutResult(s->second.getBean(GatewayCommandRepository.class).findById(commandId).orElseThrow().setDeliveredAt(java.time.LocalDateTime.now().minusSeconds(10)));
            var wire=mock(MqttWire.class);when(wire.ready()).thenReturn(true);
            new MqttOutbox(second.getBean(MqttCommandService.class),wire,settings).drain();
            verify(wire).publish(eq(settings.commands()),contains("\"commandId\":"+commandId),anyLong());
            String result="{\"schemaVersion\":1,\"type\":\"STEP_RESULT\",\"robotId\":\"hsmibot\",\"commandId\":"+commandId+",\"workflowRunId\":"+runId+",\"stepRunId\":"+stepId+",\"status\":\"SUCCEEDED\",\"output\":{\"duration_seconds\":1},\"error\":null}";
            second.getBean(MqttInbound.class).accept(settings.results(),result.getBytes(java.nio.charset.StandardCharsets.UTF_8),false,1,wire);
            assertThat(second.getBean(WorkflowRunRepository.class).findById(runId).orElseThrow().getStatus()).isEqualTo("SUCCEEDED");
        }
        try(var third=start(db,"validate")) {
            assertThat(third.getBean(WorkflowRunRepository.class).findById(runId).orElseThrow().getStatus()).isEqualTo("SUCCEEDED");
            assertThat(third.getBean(StepRunRepository.class).findById(stepId).orElseThrow().getStatus()).isEqualTo("SUCCEEDED");
            assertThat(third.getBean(GatewayMessageRepository.class).findByMessageId("mqtt:result:"+commandId)).isPresent();
        }
    }
}
