package com.hsmibot.workflow;

import com.hsmibot.account.entity.*;
import com.hsmibot.account.repository.AccountRepository;
import com.hsmibot.house.entity.*;
import com.hsmibot.house.repository.*;
import com.hsmibot.robot.entity.Robot;
import com.hsmibot.robot.repository.RobotRepository;
import com.hsmibot.workflow.dto.GatewayDtos.Ack;
import com.hsmibot.workflow.dto.WorkflowRunDtos.Create;
import com.hsmibot.workflow.entity.*;
import com.hsmibot.workflow.repository.*;
import com.hsmibot.workflow.service.*;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.*;
import org.springframework.transaction.annotation.Transactional;
import java.sql.*;
import java.time.*;
import java.util.*;
import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@ActiveProfiles(value="postgres-test", inheritProfiles=false)
@EnabledIfEnvironmentVariable(named="PG_AUTH_TEST_URL", matches=".+")
class PostgresWorkflowGraphIntegrationTest {
    private static final String SCHEMA="workflow_graph_test_"+UUID.randomUUID().toString().replace("-","");
    private static String env(String key,String fallback){return System.getenv().getOrDefault(key,fallback);}
    private static String dbUrl(){return env("PG_AUTH_TEST_URL",env("SUPABASE_DB_URL",""));}
    private static String dbUser(){return env("PG_AUTH_TEST_USERNAME",env("SUPABASE_DB_USERNAME","postgres"));}
    private static String dbPassword(){return env("PG_AUTH_TEST_PASSWORD",env("SUPABASE_DB_PASSWORD",""));}
    private static Connection connect() throws SQLException {return DriverManager.getConnection(dbUrl(),dbUser(),dbPassword());}
    @DynamicPropertySource static void database(DynamicPropertyRegistry p) throws SQLException {
        try(var c=connect();var s=c.createStatement()){s.execute("CREATE SCHEMA "+SCHEMA);}
        com.hsmibot.support.PostgresMigrationCompatibility.prepare(dbUrl(), dbUser(), dbPassword(), SCHEMA);
        String u=dbUrl();
        p.add("spring.datasource.url",()->u+(u.contains("?")?"&":"?")+"currentSchema="+SCHEMA);
        p.add("spring.datasource.username",PostgresWorkflowGraphIntegrationTest::dbUser);
        p.add("spring.datasource.password",PostgresWorkflowGraphIntegrationTest::dbPassword);
        p.add("spring.datasource.driver-class-name",()->"org.postgresql.Driver");
        p.add("spring.datasource.hikari.connection-init-sql",()->"SET search_path TO \""+SCHEMA+"\"");
        p.add("spring.flyway.schemas",()->SCHEMA); p.add("spring.flyway.default-schema",()->SCHEMA); p.add("spring.flyway.init-sql",()->"SET search_path TO \""+SCHEMA+"\""); p.add("spring.flyway.enabled",()->true);
        p.add("spring.jpa.hibernate.ddl-auto",()->"validate"); p.add("spring.jpa.properties.hibernate.default_schema",()->SCHEMA);
        p.add("app.auth.jwt-secret",()->"dGVzdC1vbmx5LWtleS0zMi1ieXRlcy1ub3QtZm9yLXByb2R1Y3Rpb24=");
        p.add("app.identity.otp-secret",()->"dGVzdC1vb3QtZm9yLXJldGFpbC10ZXN0LW9ubHk=");
        p.add("app.auth.cookie-secure",()->false); p.add("app.identity.mail-from",()->"test@example.com");
        p.add("app.face.cleanup-enabled",()->false); p.add("app.mapping.cleanup-enabled",()->false);
        p.add("app.robot.gateway.shared-secret",()->"test-gateway-secret"); p.add("logging.level.root",()->"WARN");
        p.add("app.workflow.sse-publish-delay",()->"3600000"); p.add("app.workflow.reconciliation-delay",()->"3600000"); p.add("app.workflow.backend-executor-delay",()->"3600000");
    }
    @AfterAll static void cleanup() throws SQLException {try(var c=connect();var s=c.createStatement()){s.execute("DROP SCHEMA "+SCHEMA+" CASCADE");}}

    @Autowired AccountRepository accounts; @Autowired HouseRepository houses; @Autowired HouseMemberRepository members;
    @Autowired RobotRepository robots; @Autowired WorkflowRepository workflows; @Autowired WorkflowTaskRepository tasks;
    @Autowired TaskStepRepository steps; @Autowired StepRunRepository stepRuns; @Autowired TaskRunRepository taskRuns;
    @Autowired WorkflowRunRepository runs; @Autowired GatewayMessageRepository messages;
    @Autowired WorkflowRunService runService; @Autowired RobotGatewayService gateway; @Autowired WorkflowExecutorService executor;

    @Test @Transactional
    void robotAckActivatesBackendStepAndCompletesTaskAndWorkflow() {
        Account account = new Account(); account.setEmail("workflow-"+UUID.randomUUID()+"@example.test"); account.setFullName("Workflow Test"); account.setStatus(AccountStatus.ACTIVE); account.setEmailVerifiedAt(Instant.now()); account=accounts.save(account);
        House house = new House(); house.setOwnerAccount(account); house.setHouseName("Workflow House"); house.setStatus("ACTIVE"); house=houses.save(house);
        HouseMember member = new HouseMember(); member.setHouse(house); member.setAccount(account); member.setRole(MemberRole.OWNER); member.setStatus(MemberStatus.ACTIVE); member.setDisplayName(account.getFullName()); member.setJoinedAt(LocalDateTime.now()); members.save(member);
        Robot robot = new Robot(); robot.setHouse(house); robot.setRobotName("Gateway Robot"); robot.setStatus("ONLINE"); robot=robots.save(robot);
        Workflow workflow = new Workflow(); workflow.setHouse(house); workflow.setWorkflowKey(UUID.randomUUID()); workflow.setVersionNo(1); workflow.setWorkflowName("Gateway graph"); workflow.setWorkflowType("PATROL"); workflow.setStatus(WorkflowStatus.ACTIVE); workflow.setTemplate(false); workflow.setVariableContract(Map.of()); workflow.setCreatedBy(account); workflow.setUpdatedBy(account); workflow=workflows.save(workflow);
        WorkflowTask task = new WorkflowTask(); task.setWorkflow(workflow); task.setTaskName("One task"); task.setTaskType("SEQUENCE"); task.setSequenceNo(1); task.setRequired(true); task.setStatus(DefinitionStatus.ENABLED); task=tasks.save(task);
        TaskStep robotStep = new TaskStep(); robotStep.setWorkflowTask(task); robotStep.setStepName("receive"); robotStep.setStepType("COMMUNICATE"); robotStep.setAction("RECEIVE_COMMAND"); robotStep.setSequenceNo(1); robotStep.setParamIn("{\"input_type\":\"TEXT\"}"); robotStep.setStaticConfig(Map.of()); robotStep.setInputContract(Map.of()); robotStep.setOutputMapping(Map.of()); robotStep.setTimeoutSeconds(60); robotStep.setRetryCount(0); robotStep.setRetryDelaySeconds(0); robotStep.setStatus(DefinitionStatus.ENABLED); robotStep=steps.save(robotStep);
        TaskStep backendStep = new TaskStep(); backendStep.setWorkflowTask(task); backendStep.setStepName("log"); backendStep.setStepType("NOTIFY"); backendStep.setAction("LOG_EVENT"); backendStep.setSequenceNo(2); backendStep.setParamIn("{\"event_type\":\"ROBOT_ACKED\",\"severity\":\"INFO\",\"description\":\"Gateway result received\"}"); backendStep.setStaticConfig(Map.of()); backendStep.setInputContract(Map.of()); backendStep.setOutputMapping(Map.of()); backendStep.setTimeoutSeconds(60); backendStep.setRetryCount(0); backendStep.setRetryDelaySeconds(0); backendStep.setStatus(DefinitionStatus.ENABLED); backendStep=steps.save(backendStep);

        var created=runService.create(account.getAccountId(),workflow.getWorkflowId(),new Create(robot.getRobotId()));
        assertThat(created.status()).isEqualTo("QUEUED");
        var first=stepRuns.findByTaskRunWorkflowRunRunIdOrderByCreatedAtAsc(created.runId()).getFirst();
        var second=stepRuns.findByTaskRunWorkflowRunRunIdOrderByCreatedAtAsc(created.runId()).get(1);
        assertThat(first.getStatus()).isEqualTo("QUEUED"); assertThat(second.getStatus()).isEqualTo("CREATED");
        runService.start(account.getAccountId(),created.runId());
        var command=gateway.poll(robot.getRobotId(),10,"test-gateway-secret").getFirst();
        assertThat(command.stepRunId()).isEqualTo(first.getStepRunId()); assertThat(first.getStatus()).isEqualTo("DISPATCHED");
        gateway.ack(robot.getRobotId(),first.getStepRunId(),new Ack("received-"+UUID.randomUUID(),"DISPATCHED",null,null),"test-gateway-secret","RECEIVED");
        assertThat(stepRuns.findById(first.getStepRunId()).orElseThrow().getStatus()).isEqualTo("DISPATCHED");
        gateway.ack(robot.getRobotId(),first.getStepRunId(),new Ack("result-"+UUID.randomUUID(),"SUCCEEDED","{\"accepted\":true}",null),"test-gateway-secret","RESULT");
        assertThat(stepRuns.findById(second.getStepRunId()).orElseThrow().getStatus()).isEqualTo("QUEUED");
        executor.execute(second.getStepRunId());
        assertThat(stepRuns.findById(second.getStepRunId()).orElseThrow().getStatus()).isEqualTo("SUCCEEDED");
        assertThat(taskRuns.findByWorkflowRunRunIdOrderBySequenceNoAsc(created.runId()).getFirst().getStatus()).isEqualTo("SUCCEEDED");
        assertThat(runs.findById(created.runId()).orElseThrow().getStatus()).isEqualTo("SUCCEEDED");
        assertThat(messages.findByMessageId(command.commandKey()).isEmpty()).isTrue();
    }
}
