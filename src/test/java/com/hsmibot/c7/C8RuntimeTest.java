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
        Path known=Files.createFile(temporary.resolve("known-"+UUID.randomUUID()),PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        return new C8SshChannel(known,"existing_inspector",new Launch("a".repeat(64),"b".repeat(64),"/home/hsmibot/c8-test","/var/lib/c8-test"),C8Runtime.sourceHashes(),exec);
    }
    void verified(FakeExec exec,C8SshChannel channel) {
        exec.replies.add(new Reply(0,"256 "+C8SshChannel.PIN+" pinned-host (ED25519)\n"));
        exec.replies.add(new Reply(0,"{\"utc\":"+Instant.now().toEpochMilli()/1000.0+"}"));exec.replies.add(new Reply(0,""));exec.replies.add(new Reply(0,"10001\n"));channel.verifySourceContract();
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
    @Test void realChannelPinsSshSourceStageAndInspectionUidWithoutShellInterpolation() throws Exception {
        var exec=new FakeExec();var channel=channel(exec);verified(exec,channel);
        assertThat(exec.calls).hasSize(4);assertThat(exec.calls.get(1)).contains("StrictHostKeyChecking=yes","BatchMode=yes","HostKeyAlgorithms=ssh-ed25519","hsmibot.tailefcec3.ts.net");
        assertThat(JSON.readTree(exec.inputs.get(1)).path("files").size()).isEqualTo(43);
        assertThat(JSON.readTree(exec.inputs.get(2)).size()).isEqualTo(13);
        assertThat(exec.calls.get(3)).contains("existing_inspector");
        assertThat(C8SshChannel.quote("a'$(touch /never)" )).isEqualTo("'a'\\''$(touch /never)'");
        assertThat(exec.calls.stream().flatMap(Collection::stream)).noneMatch(x->x.contains("StrictHostKeyChecking=no")||x.contains("sudo"));
    }
    @Test void badPinClockUidAndProcessTimeoutCannotVerifySource() throws Exception {
        for(String condition:List.of("pin","clock","uid","timeout")) {
            var exec=new FakeExec();var channel=channel(exec);
            exec.replies.add(new Reply(0,"256 "+(condition.equals("pin")?"wrong":C8SshChannel.PIN)+" host (ED25519)"));
            exec.replies.add(new Reply(0,"{\"utc\":"+(condition.equals("clock")?0:Instant.now().toEpochMilli()/1000.0)+"}"));
            exec.replies.add(new Reply(0,""));exec.replies.add(new Reply(0,"0"));exec.timeout=condition.equals("timeout");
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
    @Test void concreteChannelTransfersOnlyActualBodiesAndUsesNativeCollectorAfterOwnedStop() throws Exception {
        var state=Files.createDirectory(temporary.resolve("hsmibot-c8-exchange"),PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        var exports=new C8PayloadExports(C8Attempt.reserve(state));var h=C8SessionTest.handoff();exports.bind(h);
        var nativeFixture=new C8BoundedLauncherTest.Simulated(h,Instant.now(),exports,temporary.resolve("robot"));nativeFixture.exchange();
        var exec=new FakeExec();Path known=Files.createFile(temporary.resolve("known"),PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        var channel=new C8SshChannel(known,"existing_inspector",nativeFixture.launch,C8Runtime.sourceHashes(),exec);verified(exec,channel);
        var side=new C8BoundedLauncher(nativeFixture.launch,channel,exports,Clock.systemUTC(),System::nanoTime);
        var artifacts=JSON.createObjectNode().put("before.json",nativeFixture.before.toString()).put("agent-owner.json",nativeFixture.agent.toString())
                .put("owners.json",nativeFixture.owners.toString()).put("ready.json",nativeFixture.ready.toString()).put("run.json",nativeFixture.run.toString());
        exec.replies.add(new Reply(0,OWNED_READY+"\n"));side.begin(h);
        exec.replies.add(new Reply(0,artifacts.toString()));exec.replies.add(new Reply(0,nativeFixture.ready.toString()));side.poll(h);
        exec.replies.add(new Reply(0,""));exec.replies.add(new Reply(0,artifacts.toString()));
        exec.replies.add(new Reply(0,"{\"event\":\"explicit-simulated-inspection\"}"));exec.replies.add(new Reply(0,""));exec.replies.add(new Reply(0,nativeFixture.collector.toString()));
        side.acceptAfterStop(h);assertThat(side.resultAckPersisted(h)).isTrue();
        var transfer=JSON.readTree(exec.inputs.get(exec.inputs.size()-2)).path("files");
        assertThat(transfer.propertyNames()).isEqualTo(Set.of("backend-command.json","backend-result.json","backend-ack.json","journal-inspection.json"));
        assertThat(transfer.path("backend-command.json").asText()).isEqualTo(Files.readString(exports.command()));
        assertThat(transfer.path("backend-result.json").asText()).isEqualTo(Files.readString(exports.result()));
        assertThat(transfer.path("backend-ack.json").asText()).isEqualTo(Files.readString(exports.ack()));
        assertThat(exec.calls.getLast().getLast()).contains("'collect'","'--backend-command'","'--journal-inspection'");
        assertThat(exec.calls.stream().flatMap(Collection::stream)).noneMatch(s->s.contains("docker stop")||s.contains("'down'"));
    }
}
