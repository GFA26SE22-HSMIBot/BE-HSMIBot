package com.hsmibot.c7;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.*;
import java.util.*;
import static com.hsmibot.c7.C7Support.*;
import static com.hsmibot.c7.C8BoundedLauncher.*;
import static org.assertj.core.api.Assertions.*;

/** All external execution is injected. No process, socket, SSH, live journal or service is used. */
class C8RuntimeTest {
    @TempDir Path temporary;
    static class FakeExec implements C8Processes.Exec {
        final List<List<String>> calls=new ArrayList<>();final List<byte[]> inputs=new ArrayList<>();
        final Deque<Reply> replies=new ArrayDeque<>();boolean timeout;
        public C8Processes.Child start(List<String> argv,byte[] input) {
            calls.add(argv);inputs.add(input);var reply=replies.remove();
            return new C8Processes.Child(){boolean running=argv.getLast().contains("'ops/mqtt/c8_run.py' 'run'");public boolean alive(){return running;}public byte[] output(){return reply.stdout().getBytes(java.nio.charset.StandardCharsets.UTF_8);}
                public int await(Duration d){if(timeout)throw new IllegalStateException("C8_PROCESS_TIMEOUT");running=false;return reply.exit();}public void closeClient(){running=false;}};
        }
    }
    C8SshChannel channel(FakeExec exec) throws Exception {
        return new C8SshChannel(new Launch("a".repeat(64),"b".repeat(64),"/home/hsmibot/c8-test","/var/lib/c8-test"),C8Runtime.sourceHashes(),exec);
    }
    void verified(FakeExec exec,C8SshChannel channel) {
        exec.replies.add(new Reply(0,"{\"utc\":"+Instant.now().toEpochMilli()/1000.0+"}"));exec.replies.add(new Reply(0,""));channel.verifySourceContract();
    }

    @Test void explicitApprovalAndDisabledConfigFailBeforeSecretsOrExternalExecution() throws Exception {
        Path cfg=Files.createFile(temporary.resolve("disabled.json"),PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        Files.writeString(cfg,"{\"enabled\":false}");
        assertThatThrownBy(()->C8Runtime.plan(cfg,false)).hasMessage("C8_EXPLICIT_LIVE_APPROVAL_REQUIRED");
        assertThatThrownBy(()->C8Runtime.plan(cfg,true)).hasMessage("C8_RUNTIME_DISABLED");
    }
    @Test void failedAttemptEvidenceIsPrivateAndNeverReplacedByAnotherFailure() throws Exception {
        C8Runtime.failure(temporary,"ORIGINAL_FAILURE",2);var path=temporary.resolve("c8-runtime-failure.json");var bytes=Files.readAllBytes(path);
        assertThat(Files.getPosixFilePermissions(path)).isEqualTo(PosixFilePermissions.fromString("rw-------"));
        assertThatThrownBy(()->C8Runtime.failure(temporary,"LATER_FAILURE",0)).isInstanceOf(FileAlreadyExistsException.class);
        assertThat(Files.readAllBytes(path)).isEqualTo(bytes);
    }
    @Test void readOnlyPreflightRejectsUsedDefinitionsIncludingCanceledWithoutChangingHistory() throws Exception {
        try(var db=java.sql.DriverManager.getConnection("jdbc:h2:mem:c8_preflight_"+UUID.randomUUID())) {
            try(var statement=db.createStatement()) {
                statement.execute("create table workflow_run(run_id bigint,workflow_id bigint,status varchar(32))");
                statement.execute("insert into workflow_run values(1,7,'CANCELED'),(2,8,'SUCCEEDED')");
            }
            db.setReadOnly(true);
            for(long workflow:List.of(7L,8L))
                assertThatThrownBy(()->C8Runtime.unusedWorkflow(db,new Fixture(6,5,workflow)))
                        .hasMessage("C8_FRESH_WORKFLOW_SCOPE_REQUIRED");
            C8Runtime.unusedWorkflow(db,new Fixture(6,5,9));
            try(var statement=db.createStatement();var rows=statement.executeQuery("select count(*) from workflow_run")) {
                assertThat(rows.next()).isTrue();assertThat(rows.getInt(1)).isEqualTo(2);
            }
        }
    }
    @Test void unavailableDefinitionHistoryNeverPermitsPreflight() throws Exception {
        try(var db=java.sql.DriverManager.getConnection("jdbc:h2:mem:c8_missing_history_"+UUID.randomUUID())) {
            assertThatThrownBy(()->C8Runtime.unusedWorkflow(db,new Fixture(6,5,9)))
                    .isInstanceOf(java.sql.SQLException.class);
        }
    }
    @Test void cleanupAlwaysRunsWithoutReplacingOriginalOrSelfSuppressing() {
        var events=new ArrayList<String>();var original=new IllegalStateException("C8_READINESS_TIMEOUT");
        var stop=new IllegalStateException("C8_LAUNCHER_STOP_UNCONFIRMED");
        C8Runtime.cleanup(original,()->events.add("cancel"),()->{events.add("stop");throw stop;},()->events.add("hook"));
        assertThat(events).containsExactly("cancel","stop","hook");assertThat(original.getSuppressed()).containsExactly(stop);
        C8Runtime.cleanup(original,()->{throw stop;});assertThat(original.getSuppressed()).containsExactly(stop);
        C8Runtime.cleanup(original,()->{throw original;});assertThat(original.getSuppressed()).containsExactly(stop);
        assertThat(catchThrowable(()->C8Runtime.cleanup(null,()->{throw stop;},()->events.add("hook2")))).isSameAs(stop);
        assertThat(events).contains("hook2");
    }
    @Test void failureEvidenceKeepsBoundedSanitizedCauseAndSuppressedCodesOnly() throws Exception {
        var original=new IllegalStateException("C8_LAUNCHER_FRESHNESS_UNVERIFIED",new RuntimeException("private-exception-detail"));
        var stop=new IllegalStateException("C8_LAUNCHER_STOP_UNCONFIRMED",
                new IllegalStateException("C8_STOP_AWAIT_FAILED",new IllegalStateException("C8_LAUNCHER_EXIT_UNCONFIRMED")));
        original.addSuppressed(stop);stop.addSuppressed(original); // Cycles cannot make diagnostics unbounded.
        C8Runtime.failure(temporary,original);var raw=Files.readString(temporary.resolve("c8-runtime-failure.json"));
        assertThat(raw).doesNotContain("private-exception-detail","java.lang.");
        var row=JSON.readTree(raw);assertThat(row.path("primary").asText()).isEqualTo("C8_LAUNCHER_FRESHNESS_UNVERIFIED");
        assertThat(row.path("outcome").asText()).isEqualTo("UNVERIFIED");assertThat(row.path("failureCodes").size()).isEqualTo(5);
        assertThat(raw).contains("C8_STOP_AWAIT_FAILED","C8_LAUNCHER_EXIT_UNCONFIRMED","RUNTIME_FAILED_OR_UNVERIFIED");
        var longChain=new IllegalStateException("C8_TEST_ONLY");Throwable cursor=longChain;
        for(int i=0;i<30;i++){var next=new IllegalStateException("C8_TEST_ONLY");cursor.initCause(next);cursor=next;}
        var trace=JSON.createArrayNode();C8Runtime.failureTrace(longChain,"primary",-1,trace,Collections.newSetFromMap(new IdentityHashMap<>()));
        assertThat(trace.size()).isEqualTo(16);
    }
    @Test void approvalIsTimeBoundScopeBoundAndRequiresEveryOwnerGate() {
        var now=Instant.now();var a=JSON.createObjectNode().put("scope","C8_WAIT_ONLY_ONCE").put("sourceFingerprint","source").put("configSha256","config")
                .put("at",now.minusSeconds(1).toString()).put("expiresAt",now.plusSeconds(600).toString());
        for(String key:List.of("exclusiveBackend","exclusiveMqttPrincipal","mqttPublishAclReviewed","robotOwnerReady","backendOwnerReady","authorityValid","imageAndDdsReviewed","coverageReviewed"))a.put(key,true);
        C8Runtime.validateApproval(a,"source","config",now);
        assertThatThrownBy(()->C8Runtime.validateApproval(a,"other","config",now)).hasMessage("C8_APPROVAL_SCOPE_MISMATCH");
        a.put("expiresAt",now.plusSeconds(1).toString());assertThatThrownBy(()->C8Runtime.validateApproval(a,"source","config",now)).hasMessage("C8_APPROVAL_EXPIRED");
        a.put("expiresAt",now.plusSeconds(600).toString()).put("exclusiveMqttPrincipal",false);
        assertThatThrownBy(()->C8Runtime.validateApproval(a,"source","config",now)).hasMessage("C8_OWNER_PREFLIGHT_REQUIRED");
    }
    @Test void launchReleaseUsesActualTupleAndRejectsStaleOrCrossAttemptRequests() throws Exception {
        var h=C8SessionTest.handoff();Path path=Files.createFile(temporary.resolve("request.json"),PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        var a=JSON.createObjectNode().put("action","LAUNCH_ONCE").put("at",C8SessionTest.NOW.toString());
        for(String key:List.of("sessionId","commandId","workflowRunId","stepRunId"))a.set(key,h.path(key));Files.writeString(path,a.toString());
        C8Runtime.launchApproval(path,h,C8SessionTest.NOW);
        assertThatThrownBy(()->C8Runtime.launchApproval(path,h,C8SessionTest.NOW.plusSeconds(11))).hasMessage("C8_LAUNCH_APPROVAL_STALE");
        a.put("commandId",99);Files.writeString(path,a.toString());assertThatThrownBy(()->C8Runtime.launchApproval(path,h,C8SessionTest.NOW)).hasMessage("C8_LAUNCH_SCOPE_MISMATCH");
    }
    @Test void realChannelUsesStandardStrictSshAndVerifiesSourceStageWithoutInspector() throws Exception {
        var exec=new FakeExec();var channel=channel(exec);verified(exec,channel);
        assertThat(exec.calls).hasSize(2);assertThat(exec.calls.getFirst()).contains("StrictHostKeyChecking=yes","BatchMode=yes","hsmibot","hsmibot.tailefcec3.ts.net");
        assertThat(JSON.readTree(exec.inputs.get(0)).path("files").size()).isEqualTo(46);
        assertThat(JSON.readTree(exec.inputs.get(0)).path("commit"))
                .isEqualTo(readJson(Path.of("docs/c8-launcher-source-lock.json")).path("commit"));
        assertThat(JSON.readTree(exec.inputs.get(1)).size()).isEqualTo(13);
        assertThat(exec.calls.stream().flatMap(Collection::stream)).noneMatch(x->x.contains("ssh-keygen")||x.contains("UserKnownHostsFile")||x.contains("INSPECTOR")||x.contains("acked"));
        assertThat(C8SshChannel.quote("a'$(touch /never)" )).isEqualTo("'a'\\''$(touch /never)'");
        assertThat(exec.calls.stream().flatMap(Collection::stream)).noneMatch(x->x.contains("StrictHostKeyChecking=no")||x.contains("sudo"));
    }
    @Test void badClockStageAndProcessTimeoutCannotVerifySource() throws Exception {
        for(String condition:List.of("clock","stage","timeout")) {
            var exec=new FakeExec();var channel=channel(exec);
            exec.replies.add(new Reply(0,"{\"utc\":"+(condition.equals("clock")?0:Instant.now().toEpochMilli()/1000.0)+"}"));
            exec.replies.add(new Reply(condition.equals("stage")?2:0,""));exec.timeout=condition.equals("timeout");
            assertThatThrownBy(channel::verifySourceContract).isInstanceOf(IllegalStateException.class);
        }
    }
    @Test void ambiguousLauncherStartStopAndMissingExportsNeverRetryOrCollect() throws Exception {
        var exec=new FakeExec();var channel=channel(exec);verified(exec,channel);
        exec.replies.add(new Reply(2,""));channel.start(List.of("python3","-B","ops/mqtt/c8_run.py","run"),Duration.ofSeconds(10));
        assertThatThrownBy(()->channel.start(List.of("again"),Duration.ofSeconds(10))).hasMessage("C8_NO_LAUNCH_RETRY");
        exec.replies.add(new Reply(2,""));assertThatThrownBy(()->channel.stop("/home/hsmibot/c8-test",new byte[]{'S','T','O','P','\n'},Duration.ofSeconds(1))).hasMessage("C8_REMOTE_OPERATION_UNVERIFIED");
        int calls=exec.calls.size();assertThatThrownBy(()->channel.stop("/home/hsmibot/c8-test",new byte[]{'S','T','O','P','\n'},Duration.ofSeconds(1))).hasMessage("C8_NO_STOP_RETRY");assertThat(exec.calls).hasSize(calls);
        assertThatThrownBy(()->channel.complete(List.of(),List.of(),Duration.ofSeconds(70),Duration.ofSeconds(10))).hasMessage("C8_LAUNCHER_EXIT_UNCONFIRMED");
    }
    @Test void launcherWaitAndRunEvidenceFailuresRemainDistinctAndNeverProveStop() throws Exception {
        for(String stage:List.of("wait","read")) {
            var exec=new FakeExec();var channel=channel(exec);verified(exec,channel);
            exec.replies.add(new Reply(0,""));channel.start(List.of("python3","-B","ops/mqtt/c8_run.py","run"),Duration.ofSeconds(10));
            exec.timeout=stage.equals("wait");
            if(stage.equals("read"))exec.replies.add(new Reply(2,""));
            var error=catchThrowable(()->channel.awaitStopped(Duration.ofSeconds(70)));
            assertThat(error).hasMessage(stage.equals("wait")?"C8_LAUNCHER_PROCESS_WAIT_FAILED":"C8_LAUNCHER_RUN_EVIDENCE_UNVERIFIED");
            assertThat(error.getCause()).hasMessage(stage.equals("wait")?"C8_PROCESS_TIMEOUT":"C8_REMOTE_OPERATION_UNVERIFIED");
            assertThatThrownBy(()->channel.complete(List.of(),List.of(),Duration.ofSeconds(70),Duration.ofSeconds(10)))
                    .hasMessage("C8_LAUNCHER_EXIT_UNCONFIRMED");
        }
    }
    @Test void authorizationRevocationFencesActualPublicationWithoutRetry() {
        var session=new C8Session(Clock.fixed(C8SessionTest.NOW,ZoneOffset.UTC));var allowed=new java.util.concurrent.atomic.AtomicBoolean(true);
        session.authorizationFence(()->require(allowed.get(),"REVOKED"));var h=C8SessionTest.handoff();session.queued(h);
        session.start(new C8Session.Permit(h,C8SessionTest.NOW,C8SessionTest.NOW.plusSeconds(60),"owned"),()->{});
        assertThat(session.prepare(3,true)).isTrue();allowed.set(false);
        assertThatThrownBy(()->session.publication(h.path("command").toString())).hasMessage("REVOKED");
    }
    @Test void httpPortUsesOnlyExistingAuthenticatedEndpointsAndRejectsWrongOwnerBeforeCreate() {
        var paths=new ArrayList<String>();C8Runtime.HttpAccess.Exchange exchange=(method,path,body)->{paths.add(method+" "+path);return path.endsWith("/me")?JSON.createObjectNode().put("accountId",7):JSON.createObjectNode();};
        var access=new C8Runtime.HttpAccess(exchange,7);access.create(new Fixture(7,8,9));access.start(10);access.get(10);access.cancel(10);
        assertThat(paths).contains("POST /api/workflows/9/runs","POST /api/workflow-runs/10/start","GET /api/workflow-runs/10","POST /api/workflow-runs/10/cancel");
        paths.clear();assertThatThrownBy(()->new C8Runtime.HttpAccess(exchange,8).create(new Fixture(8,8,9))).hasMessage("C8_AUTHENTICATED_OWNER_MISMATCH");assertThat(paths).containsExactly("GET /api/accounts/me");
    }
    @Test void concreteChannelTransfersOnlyActualBodiesAndLeavesMandatoryManualInspectionPending() throws Exception {
        var state=Files.createDirectory(temporary.resolve("hsmibot-c8-exchange"),PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        var exports=new C8PayloadExports(C8Attempt.reserve(state));var h=C8SessionTest.handoff();
        for(String key:List.of("commandId","workflowRunId","stepRunId"))h.put(key,h.path(key).asLong());
        exports.bind(h);
        var nativeFixture=new C8BoundedLauncherTest.Simulated(h,Instant.now(),exports,temporary.resolve("robot"));nativeFixture.exchange();
        var exec=new FakeExec();
        var channel=new C8SshChannel(nativeFixture.launch,C8Runtime.sourceHashes(),exec);verified(exec,channel);
        var side=new C8BoundedLauncher(nativeFixture.launch,channel,exports,Clock.systemUTC(),System::nanoTime);
        var artifacts=JSON.createObjectNode().put("before.json",nativeFixture.before.toString()).put("agent-owner.json",nativeFixture.agent.toString())
                .put("owners.json",nativeFixture.owners.toString()).put("ready.json",nativeFixture.ready.toString()).put("run.json",nativeFixture.run.toString());
        exec.replies.add(new Reply(0,OWNED_READY+"\n"));side.begin(h);
        exec.replies.add(new Reply(0,artifacts.toString()));exec.replies.add(new Reply(0,nativeFixture.ready.toString()));side.poll(h);
        exec.replies.add(new Reply(0,""));exec.replies.add(new Reply(0,artifacts.toString()));
        exec.replies.add(new Reply(0,""));
        side.acceptAfterStop(h);assertThat(side.resultAckPersisted(h)).isFalse();assertThat(side.acceptancePending()).isTrue();
        Path handoffFile=Files.createFile(state.resolve("c8-handoff.json"),PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        Files.writeString(handoffFile,h.toString());var reread=readJson(handoffFile);
        assertThat(h.path("commandId").isLong()).isTrue();assertThat(reread.path("commandId").isInt()).isTrue();
        assertThat(h.equals(reread)).isFalse();
        assertThat(side.resultAckPersisted(reread)).isFalse();assertThat(side.acceptancePending()).isTrue();
        for(String key:List.of("commandId","workflowRunId","stepRunId")) {
            var changed=reread.deepCopy();((tools.jackson.databind.node.ObjectNode)changed).put(key,99);
            ((tools.jackson.databind.node.ObjectNode)changed.path("command")).put(key,99);
            assertThatThrownBy(()->side.resultAckPersisted(changed)).hasMessage("C8_NATIVE_SCOPE_MISMATCH");
        }
        var changedSession=reread.deepCopy();((tools.jackson.databind.node.ObjectNode)changedSession).put("sessionId","foreign-session");
        assertThatThrownBy(()->side.resultAckPersisted(changedSession)).hasMessage("C8_NATIVE_SCOPE_MISMATCH");
        var fractionalId=reread.deepCopy();((tools.jackson.databind.node.ObjectNode)fractionalId).put("commandId",3.0);
        ((tools.jackson.databind.node.ObjectNode)fractionalId.path("command")).put("commandId",3.0);
        assertThatThrownBy(()->side.resultAckPersisted(fractionalId)).hasMessage("C8_COMMAND_IDENTITY");
        var transfer=JSON.readTree(exec.inputs.getLast()).path("files");
        assertThat(transfer.propertyNames()).isEqualTo(Set.of("backend-command.json","backend-result.json","backend-ack.json"));
        assertThat(transfer.path("backend-command.json").asText()).isEqualTo(Files.readString(exports.command()));
        assertThat(transfer.path("backend-result.json").asText()).isEqualTo(Files.readString(exports.result()));
        assertThat(transfer.path("backend-ack.json").asText()).isEqualTo(Files.readString(exports.ack()));
        assertThat(exec.calls.stream().flatMap(Collection::stream)).noneMatch(x->x.contains("'collect'")||x.contains("'acked'"));
        assertThat(exec.calls.stream().flatMap(Collection::stream)).noneMatch(s->s.contains("docker stop")||s.contains("'down'"));
    }
}
