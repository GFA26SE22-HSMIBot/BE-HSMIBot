package com.hsmibot.c7;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.sql.*;
import java.util.*;
import static com.hsmibot.c7.C7Support.*;
import static org.assertj.core.api.Assertions.*;

class C7HistoryTest {
    @TempDir Path dir;
    Connection db;
    C7History.Prior prior=new C7History.Prior(1,1,1,new Fixture(4,3,3));
    @BeforeEach void isolatedGateDatabase() throws Exception {
        db=DriverManager.getConnection("jdbc:h2:mem:history_"+UUID.randomUUID());
        try(var s=db.createStatement()) {
            s.execute("create table workflow_run(run_id bigint,workflow_id bigint,robot_id bigint,requested_by_account_id bigint,status varchar,started_at timestamp)");
            s.execute("create table task_run(task_run_id bigint,workflow_run_id bigint,status varchar)");
            s.execute("create table step_run(step_run_id bigint,task_run_id bigint,status varchar,step_type varchar,dispatched_at timestamp,started_at timestamp)");
            s.execute("create table gateway_command(command_id bigint,step_run_id bigint,status varchar,attempts int,transport varchar,action varchar,delivered_at timestamp,acked_at timestamp)");
            s.execute("create table gateway_message(step_run_id bigint)");
            s.execute("insert into workflow_run values(1,3,3,4,'CANCELED',null)");
            s.execute("insert into task_run values(1,1,'CANCELED')");
            s.execute("insert into step_run values(1,1,'CANCELED','CONDITION',null,null)");
            s.execute("insert into gateway_command values(1,1,'CANCELED',0,'MQTT','WAIT',null,null)");
        }
    }
    @AfterEach void close() throws Exception {db.close();}
    @Test void c7ContextsCannotPublishOrMutateHistoricalSseNotifications() {
        var events=org.mockito.Mockito.mock(com.hsmibot.workflow.repository.WorkflowEventOutboxRepository.class);
        var hub=org.mockito.Mockito.mock(com.hsmibot.workflow.service.WorkflowSseHub.class);
        var original=new com.hsmibot.workflow.service.WorkflowEventPublisher(events,hub);
        var guarded=(com.hsmibot.workflow.service.WorkflowEventPublisher)C7Backend.preserveHistoricalEvents(original);
        guarded.publishPending();org.mockito.Mockito.verifyNoInteractions(events,hub);
    }
    @Test void nonemptyDatabaseStillRejectsUnreviewedHistory() {
        assertThatThrownBy(()->C7History.runtime(db,List.of(),0,0,0)).hasMessage("EXISTING_RUNTIME_REQUIRES_REVIEW");
    }
    @Test void canceledUnsentHistoryAllowsExactlyOneFreshScopeAndRemainsPreserved() throws Exception {
        C7History.runtime(db,List.of(prior),0,0,0);
        try(var s=db.createStatement()) {
            s.execute("insert into workflow_run values(2,4,4,5,'QUEUED',null)");s.execute("insert into task_run values(2,2,'QUEUED')");
            s.execute("insert into step_run values(2,2,'QUEUED','CONDITION',null,null)");s.execute("insert into gateway_command values(2,2,'QUEUED',0,'MQTT','WAIT',null,null)");
        }
        C7History.runtime(db,List.of(prior),2,2,2);C7History.canceled(db,prior);
        assertThatThrownBy(()->C7History.runtime(db,List.of(prior),1,2,2)).hasMessage("CURRENT_IDS_NOT_FRESH");
        assertThatThrownBy(()->C7History.runtime(db,List.of(prior),0,0,0)).hasMessage("EXISTING_RUNTIME_REQUIRES_REVIEW");
    }
    @Test void pendingActiveDispatchedOrReceiptBearingHistoryIsRejected() throws Exception {
        try(var s=db.createStatement()) {
            for(String status:List.of("QUEUED","RUNNING","RECONCILING","SUCCEEDED")) {
                s.executeUpdate("update workflow_run set status='"+status+"'");
                assertThatThrownBy(()->C7History.runtime(db,List.of(prior),0,0,0)).hasMessage("PREVIOUS_ATTEMPT_NOT_CANCELED");
            }
            s.executeUpdate("update workflow_run set status='CANCELED'");s.executeUpdate("update gateway_command set attempts=1");
            assertThatThrownBy(()->C7History.runtime(db,List.of(prior),0,0,0)).hasMessage("PREVIOUS_ATTEMPT_NOT_UNSENT_WAIT");
            s.executeUpdate("update gateway_command set attempts=0,delivered_at=current_timestamp");
            assertThatThrownBy(()->C7History.runtime(db,List.of(prior),0,0,0)).hasMessage("PREVIOUS_ATTEMPT_WAS_STARTED");
            s.executeUpdate("update gateway_command set delivered_at=null");s.executeUpdate("insert into gateway_message values(1)");
            assertThatThrownBy(()->C7History.runtime(db,List.of(prior),0,0,0)).hasMessage("PREVIOUS_RECEIPTS_OR_AMBIGUITY");
        }
    }
    private Config artifacts() throws Exception {
        dir=dir.toRealPath();var old=Files.createDirectory(dir.resolve("attempt-01"));var state=Files.createDirectory(dir.resolve("attempt-02"));
        Files.setPosixFilePermissions(state,PosixFilePermissions.fromString("rwx------"));
        var scope=JSON.createObjectNode().put("workflowRunId",1).put("stepRunId",1).put("commandId",1).put("ownerAccountId",4).put("robotDatabaseId",3).put("workflowId",3);
        write(old.resolve("attempt.json"),scope.deepCopy().put("state","WAITING_FOR_MOCK"));write(old.resolve("dispatch.json"),scope);
        write(old.resolve("cleanup.json"),JSON.createObjectNode().put("state","CANCELED_OR_ALREADY_TERMINAL"));
        Files.writeString(old.resolve("backend.log"),"NO_GO MOCK_READINESS_TIMEOUT\n");Files.setPosixFilePermissions(old.resolve("backend.log"),PosixFilePermissions.fromString("rw-------"));
        var config=JSON.createObjectNode().put("stateDirectory",state.toString()).put("dbProperties",dir.resolve("db.env").toString())
                .put("mockReadyFile",state.resolve("mock-ready.json").toString()).put("mockEvidenceFile",state.resolve("mock-evidence.json").toString());
        var entry=config.putArray("previousAttempts").addObject().put("stateDirectory",old.toString());var files=entry.putObject("files");
        for(String name:List.of("attempt.json","dispatch.json","cleanup.json","backend.log"))files.put(name,HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(old.resolve(name)))));
        Files.writeString(dir.resolve("db.env"),"DB_URL="+URL+"\nDB_USERNAME=hsmibot_mqtt_c41\nDB_PASSWORD=test-only\n");Files.setPosixFilePermissions(dir.resolve("db.env"),PosixFilePermissions.fromString("rw-------"));
        write(state.resolve("c7.json"),config);return new Config(state.resolve("c7.json"));
    }
    @Test void artifactHashesAndSeparatePathsAreMandatory() throws Exception {
        var cfg=artifacts();assertThat(C7History.previous(cfg)).containsExactly(prior);
        ((tools.jackson.databind.node.ObjectNode)cfg.n).put("mockReadyFile",dir.resolve("attempt-01/mock-ready.json").toString());
        assertThatThrownBy(()->C7History.previous(cfg)).hasMessage("CROSS_ATTEMPT_OUTPUT_PATH");
    }
    @Test void changedEvidenceOrLeftoverPidCannotAuthorizeReuse() throws Exception {
        var cfg=artifacts();var old=dir.resolve("attempt-01");Files.writeString(old.resolve("backend.pid"),"999");
        assertThatThrownBy(()->C7History.previous(cfg)).hasMessage("PREVIOUS_ATTEMPT_AMBIGUOUS");
        Files.delete(old.resolve("backend.pid"));Files.writeString(old.resolve("backend.log"),"changed");
        assertThatThrownBy(()->C7History.previous(cfg)).hasMessage("PREVIOUS_EVIDENCE_CHANGED");
    }
}
