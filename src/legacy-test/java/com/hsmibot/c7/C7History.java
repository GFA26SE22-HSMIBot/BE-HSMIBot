package com.hsmibot.c7;

import tools.jackson.databind.JsonNode;
import java.nio.file.*;
import java.security.MessageDigest;
import java.sql.Connection;
import java.util.*;
import static com.hsmibot.c7.C7Support.*;

/** Explicit, hash-pinned history of canceled, never-dispatched C7 attempts. Test harness only. */
final class C7History {
    record Prior(long run,long step,long command,Fixture fixture) {}
    static List<Prior> previous(Config cfg) throws Exception {
        var entries=cfg.n.path("previousAttempts");
        if(entries.isMissingNode())return List.of();
        require(entries.isArray(),"INVALID_PREVIOUS_ATTEMPTS");
        var result=new ArrayList<Prior>();var directories=new HashSet<Path>();
        for(var entry:entries) {
            var dir=Path.of(entry.path("stateDirectory").asText()).toRealPath();
            require(!dir.equals(cfg.state)&&directories.add(dir)&&!Files.exists(dir.resolve("backend.pid")),"PREVIOUS_ATTEMPT_AMBIGUOUS");
            for(String key:List.of("mockReadyFile","mockEvidenceFile"))
                require(cfg.path(key).toAbsolutePath().normalize().getParent().equals(cfg.state),"CROSS_ATTEMPT_OUTPUT_PATH");
            var files=entry.path("files");require(files.isObject(),"PREVIOUS_EVIDENCE_REQUIRED");
            for(String required:List.of("attempt.json","dispatch.json","cleanup.json","backend.log"))require(files.has(required),"PREVIOUS_EVIDENCE_REQUIRED");
            for(var file:files.properties()) {
                require(Set.of("attempt.json","dispatch.json","cleanup.json","backend.log","mock-ready.json").contains(file.getKey()),"INVALID_PREVIOUS_EVIDENCE_PATH");
                String digest=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(privateFile(dir.resolve(file.getKey())))));
                require(digest.equals(file.getValue().asText()),"PREVIOUS_EVIDENCE_CHANGED");
            }
            var h=readJson(privateFile(dir.resolve("dispatch.json")));var a=readJson(privateFile(dir.resolve("attempt.json")));
            require("CANCELED_OR_ALREADY_TERMINAL".equals(readJson(privateFile(dir.resolve("cleanup.json"))).path("state").asText()),"PREVIOUS_CLEANUP_UNPROVEN");
            var f=C7Backend.fixtureFrom(a);
            for(String key:List.of("workflowRunId","stepRunId","commandId","ownerAccountId","robotDatabaseId","workflowId"))
                require(h.path(key).isIntegralNumber()&&h.path(key).canConvertToLong()&&h.path(key).asLong()>0&&h.path(key).equals(a.path(key)),"PREVIOUS_SCOPE_MISMATCH");
            var prior=new Prior(h.path("workflowRunId").asLong(),h.path("stepRunId").asLong(),h.path("commandId").asLong(),f);
            require(result.stream().noneMatch(p->p.run==prior.run||p.step==prior.step||p.command==prior.command),"DUPLICATE_PREVIOUS_ATTEMPT");result.add(prior);
        }
        return result;
    }
    static void canceled(Connection db,Prior p) throws Exception {
        try(var s=db.prepareStatement("select r.status,t.status,s.status,g.status,g.attempts,g.transport,s.step_type,g.action,r.started_at,s.dispatched_at,s.started_at,g.delivered_at,g.acked_at,(select count(*) from gateway_message m where m.step_run_id=s.step_run_id) from gateway_command g join step_run s on s.step_run_id=g.step_run_id join task_run t on t.task_run_id=s.task_run_id join workflow_run r on r.run_id=t.workflow_run_id where r.run_id=? and s.step_run_id=? and g.command_id=? and r.workflow_id=? and r.robot_id=? and r.requested_by_account_id=?")) {
            s.setLong(1,p.run);s.setLong(2,p.step);s.setLong(3,p.command);s.setLong(4,p.fixture.workflow());s.setLong(5,p.fixture.robot());s.setLong(6,p.fixture.owner());
            try(var r=s.executeQuery()) {
                require(r.next(),"PREVIOUS_SCOPE_NOT_FOUND");
                for(int i=1;i<=4;i++)require("CANCELED".equals(r.getString(i)),"PREVIOUS_ATTEMPT_NOT_CANCELED");
                require(r.getInt(5)==0&&"MQTT".equals(r.getString(6))&&"CONDITION".equals(r.getString(7))&&"WAIT".equals(r.getString(8)),"PREVIOUS_ATTEMPT_NOT_UNSENT_WAIT");
                for(int i=9;i<=13;i++)require(r.getObject(i)==null,"PREVIOUS_ATTEMPT_WAS_STARTED");
                require(r.getLong(14)==0&&!r.next(),"PREVIOUS_RECEIPTS_OR_AMBIGUITY");
            }
        }
    }
    static void runtime(Config cfg,Connection db,long run,long step,long command) throws Exception {
        runtime(db,previous(cfg),run,step,command);
    }
    static void runtime(Connection db,List<Prior> history,long run,long step,long command) throws Exception {
        boolean current=run>0&&step>0&&command>0;
        require(current||(run==0&&step==0&&command==0),"INVALID_CURRENT_SCOPE");
        for(var p:history) {
            canceled(db,p);
            if(current)require(run>p.run&&step>p.step&&command>p.command,"CURRENT_IDS_NOT_FRESH");
        }
        long expected=history.size()+(current?1:0);
        for(String table:List.of("workflow_run","task_run","step_run","gateway_command"))
            require(count(db,"select count(*) from "+table)==expected,"EXISTING_RUNTIME_REQUIRES_REVIEW");
        if(!current)require(count(db,"select count(*) from gateway_message")==0,"UNEXPECTED_HISTORICAL_RECEIPTS");
    }
    static void fenced(Config cfg) throws Exception {
        var a=readJson(privateFile(cfg.state.resolve("attempt.json")));var f=C7Backend.fixtureFrom(a);
        try(var db=connect(cfg)) {
            db.setReadOnly(true);db.setAutoCommit(false);
            for(var p:previous(cfg))canceled(db,p);
            for(long id:scopedRuns(cfg,f)) {
                try(var s=db.prepareStatement("select status from workflow_run where run_id=?")) {
                    s.setLong(1,id);try(var r=s.executeQuery()){require(r.next()&&Set.of("CANCELED","SUCCEEDED","FAILED").contains(r.getString(1)),"CLEANUP_REQUIRED");}
                }
            }
            require(count(db,"select count(*) from gateway_command where status in ('QUEUED','DELIVERED')")==0,"CLEANUP_REQUIRED");
            db.rollback();
        }
    }
}
