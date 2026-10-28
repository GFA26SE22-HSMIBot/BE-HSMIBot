package com.hsmibot.c7;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.*;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static com.hsmibot.c7.C7Support.*;
import static com.hsmibot.c7.C8SessionTest.*;
import static com.hsmibot.c7.C8BoundedLauncher.*;

/** Native artifacts and processes are simulated; only new temporary Backend export files are real. */
class C8BoundedLauncherTest {
    @TempDir Path temporary;
    static class Simulated implements Channel {
        final JsonNode h;final C8PayloadExports exports;final Launch launch;
        final List<String> operations=new ArrayList<>();
        List<String> launchArgs,readyArgs,inspectArgs,collectArgs;
        ObjectNode before,agent,owners,ready,fresh,run,collector;
        Instant now;long tick;
        String stdout=OWNED_READY;
        boolean source=true,custody=true,alive=true,noOwners,stopFailure,waitFailure,autoFresh,manual;
        int readyExit,launcherExit,inspectionExit,collectorExit,stopWrites,waits;
        long cleanupAdvance,readyAdvance;
        CollectionPaths mappedPaths;
        Simulated(JsonNode h,Instant at,C8PayloadExports exports,Path robotEvidence) {
            this.h=h;now=at;this.exports=exports;
            launch=new Launch("a".repeat(64),"b".repeat(64),robotEvidence.toString(),robotEvidence.getParent().resolve("simulated-journal-not-opened").toString());
            var ids=JSON.createArrayNode();for(String key:List.of("commandId","workflowRunId","stepRunId"))ids.add(h.path(key).asLong());
            before=JSON.createObjectNode();before.set("ids",ids);
            before.putObject("ros").put("id",launch.ros()).put("name","/gfa26se22-hsmibot-ros").put("started_at",at.minusSeconds(60).toString()).put("running",true);
            before.putObject("gateway").put("id",launch.gateway()).put("name","/hsmibot-c8-mqtt-gateway").put("started_at",at.minusSeconds(30).toString())
                    .put("status","exited").put("running",false).put("restart_count",0).put("restart_policy","no");
            agent=JSON.createObjectNode().put("event","OWNED_WAIT_AGENT_LAUNCHED").put("pid",123).put("start","456");
            owners=JSON.createObjectNode().put("ros_container",launch.ros()).put("gateway_container",launch.gateway())
                    .put("ros_started_at",at.minusSeconds(60).toString()).put("gateway_started_at",at.toString());owners.set("agent",agent);
            ready=JSON.createObjectNode().put("instance","c".repeat(32)).put("pid",1).put("start","789").put("observed_monotonic",100)
                    .put("lifecycle","running").put("mqtt_connected",true).put("ros_wait_graph_ready",true).put("authority_valid",true).put("clock_consistent",true)
                    .put("full_ready",false).put("minimal_ready",false).put("mqtt_epoch",1);ready.putObject("diagnostics");ready.set("expected_command_ids",ids);fresh=ready.deepCopy();
            run=JSON.createObjectNode().put("ros_container",launch.ros()).put("gateway_container",launch.gateway()).put("gateway_started_at",at.toString())
                    .put("gateway_instance","c".repeat(32)).putNull("primary_failure").put("execution_success_verified",false);
            run.set("ids",ids);run.set("agent",agent);run.putArray("cleanup_failures");
            collector=JSON.createObjectNode().put("event","C8_ROBOT_EVIDENCE_CORRELATED").put("robot_evidence_complete",true)
                    .put("backend_database_success_verified",false).put("c8_live_go",false);collector.set("ids",ids);
        }
        public boolean manualEvidence(){return manual;}
        public void verifySourceContract(){require(source,"UNVERIFIED_LAUNCHER_SOURCE");}
        public void verifyCustody(Launch launch){require(custody&&this.launch.equals(launch),"LOST_LAUNCHER_CUSTODY");}
        public void start(List<String> argv,Duration bound){operations.add("launch");launchArgs=argv;assertThat(bound).isEqualTo(Duration.ofSeconds(10));}
        public Capture capture(Duration bound){return new Capture(alive,stdout,before.toString(),agent.toString(),noOwners?null:owners.toString(),ready.toString(),now);}
        public Reply ready(List<String> argv,Duration bound){operations.add("ready");readyArgs=argv;assertThat(bound).isEqualTo(Duration.ofSeconds(3));advance(readyAdvance);if(autoFresh)fresh.put("observed_monotonic",100+tick/1_000_000_000L);return new Reply(readyExit,fresh.toString());}
        public void stop(String ownedDirectory,byte[] bytes,Duration bound){
            stopWrites++;operations.add("STOP");assertThat(ownedDirectory).isEqualTo(launch.evidence());assertThat(bytes).isEqualTo(new byte[]{'S','T','O','P','\n'});
            if(stopFailure)throw new IllegalStateException("AMBIGUOUS_STOP_WRITE");
        }
        public Reply awaitStopped(Duration bound){waits++;operations.add("await");advance(cleanupAdvance);assertThat(bound).isEqualTo(Duration.ofSeconds(70));if(waitFailure)throw new IllegalStateException("C8_PROCESS_TIMEOUT");return new Reply(launcherExit,run.toString());}
        public CollectionPaths collectionPaths(Launch launch,C8PayloadExports exports) {
            return mappedPaths!=null?mappedPaths:new CollectionPaths(launch.evidence(),exports.command().toString(),exports.result().toString(),exports.ack().toString(),launch.evidence()+"/journal-inspection.json");
        }
        public Completion complete(List<String> inspection,List<String> collect,Duration cleanup,Duration inspectBound){
            if(manual)return new Completion(launcherExit,run.toString(),-1,-1,null);
            operations.add("collect");inspectArgs=inspection;collectArgs=collect;return new Completion(launcherExit,run.toString(),inspectionExit,collectorExit,collector.toString());
        }
        void advance(long seconds){now=now.plusSeconds(seconds);tick+=Duration.ofSeconds(seconds).toNanos();}
        Clock clock(){return new Clock(){public ZoneId getZone(){return ZoneOffset.UTC;}public Clock withZone(ZoneId z){return this;}public Instant instant(){return now;}};}
        C8BoundedLauncher side(){return new C8BoundedLauncher(launch,this,exports,clock(),()->tick);}
        void exchange() {
            exports.commandPublished(h.path("command").toString());
            var old=new C8NativeRobotSideTest.Observed(h);old.result("ACKED");
            var result=exports.inbound(old.row.path("result").asText().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            var ack=JSON.createObjectNode().put("schemaVersion",1).put("type","RESULT_ACK").put("robotId","hsmibot").put("status","ACCEPTED");
            for(String key:List.of("commandId","workflowRunId","stepRunId"))ack.set(key,h.path(key));
            exports.acknowledged(result,ack.toString());
        }
    }
    C8PayloadExports exports(JsonNode h,String suffix) throws Exception {
        var state=Files.createDirectory(temporary.resolve("hsmibot-c8-"+suffix),PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        var out=new C8PayloadExports(C8Attempt.reserve(state));out.bind(h);return out;
    }
    Simulated fixture(String suffix) throws Exception {var h=handoff();return new Simulated(h,NOW,exports(h,suffix),temporary.resolve("robot-"+suffix));}
    @Test void collectorUsesExplicitVerifiedHostPathsInsteadOfAssumingMacAndPiPathsMatch() throws Exception {
        var io=fixture("mapped");io.exchange();io.mappedPaths=new CollectionPaths("/owned/copied-robot","/owned/backend/c.json","/owned/backend/r.json","/owned/backend/a.json","/owned/inspect.json");
        var side=io.side();side.begin(io.h);side.poll(io.h);side.acceptAfterStop(io.h);
        assertThat(io.collectArgs).contains("/owned/copied-robot","/owned/backend/c.json","/owned/backend/r.json","/owned/backend/a.json","/owned/inspect.json");
        assertThat(io.collectArgs).doesNotContain(io.exports.command().toString());
        assertThatThrownBy(()->new CollectionPaths("relative","/c","/r","/a","/j")).hasMessageContaining("ABSOLUTE");
        assertThatThrownBy(()->new CollectionPaths("/d","/c","/c","/a","/j")).hasMessageContaining("COLLISION");
    }
    @Test void nativeOwnedReadyThenOneStopAndActualExportsFeedExactCollectorArguments() throws Exception {
        var io=fixture("success");var side=io.side();io.exchange();var backend=new Simulation();
        new C8Session(io.clock()).run(backend,side,()->io.tick,()->{});
        assertThat(backend.started).isTrue();assertThat(backend.canceled).isFalse();assertThat(side.resultAckPersisted(io.h)).isTrue();
        assertThat(io.launchArgs).containsExactly("python3","-B","ops/mqtt/c8_run.py","run","--live-approved","--ros-container",io.launch.ros(),"--gateway-container",io.launch.gateway(),"--ids","3","1","2","--evidence-dir",io.launch.evidence());
        assertThat(io.readyArgs).contains("/usr/local/bin/c8-observe.py","--instance","c".repeat(32));
        assertThat(io.readyArgs).doesNotContain("/tmp/c8-observe.py");
        assertThat(io.collectArgs).containsExactly("python3","-B","ops/mqtt/c8_run.py","collect","--evidence-dir",io.launch.evidence(),"--backend-command",io.exports.command().toString(),"--backend-result",io.exports.result().toString(),"--backend-ack",io.exports.ack().toString(),"--journal-inspection",io.launch.evidence()+"/journal-inspection.json");
        assertThat(io.stopWrites).isEqualTo(1);assertThat(io.waits).isEqualTo(1);side.stopAndFence();assertThat(io.stopWrites).isEqualTo(1);
        assertThat(io.operations).doesNotContain("docker-stop","down");
    }
    @Test void manualEvidencePendingNeverClaimsPassOrCancelsAnAlreadyVerifiedTerminalRun() throws Exception {
        var io=fixture("manual");io.exchange();var backend=new Simulation();
        io.manual=true;var side=io.side();
        new C8Session(io.clock()).run(backend,side,()->io.tick,()->{});
        assertThat(side.acceptancePending()).isTrue();assertThat(side.resultAckPersisted(io.h)).isFalse();
        assertThat(backend.canceled).isFalse();assertThat(io.stopWrites).isEqualTo(1);
    }
    @Test void manualModeStillRejectsMissingAckCleanupFailureAndWrongRunIdentity() throws Exception {
        for(String condition:List.of("missing-ack","cleanup","wrong-id")) {
            var io=fixture("manual-"+condition);io.manual=true;
            if(!condition.equals("missing-ack"))io.exchange();
            if(condition.equals("cleanup"))io.run.putArray("cleanup_failures").add("UNCONFIRMED_EXIT");
            if(condition.equals("wrong-id"))io.run.put("gateway_instance","d".repeat(32));
            var side=io.side();side.begin(io.h);side.poll(io.h);
            assertThatThrownBy(()->side.acceptAfterStop(io.h)).isInstanceOf(IllegalStateException.class);
            assertThat(side.acceptancePending()).isFalse();assertThat(side.resultAckPersisted(io.h)).isFalse();
            side.stopAndFence();assertThat(io.stopWrites).isEqualTo(1);
        }
    }
    @Test void defaultChannelAndMissingSourceFailBeforeAnyBackendCreation() throws Exception {
        var io=fixture("blocked");io.source=false;var backend=new Simulation();
        assertThatThrownBy(()->new C8Session(io.clock()).run(backend,io.side(),()->io.tick,()->{})).hasMessage("UNVERIFIED_LAUNCHER_SOURCE");
        assertThat(backend.creates).isZero();assertThat(io.operations).isEmpty();
        assertThatThrownBy(()->new C8BoundedLauncher(io.launch,new Channel(){},io.exports,io.clock(),()->0).requireVerifiedContract()).hasMessage("C8_LIVE_OPERATIONS_BLOCKED");
    }
    @Test void startupWindowsAndTotalDeadlineCannotResetOnReadiness() throws Exception {
        var io=fixture("windows");io.stdout="";io.noOwners=true;var side=io.side();side.begin(io.h);
        io.advance(5);assertThat(side.poll(io.h)).isNull();io.noOwners=false;assertThat(side.poll(io.h)).isNull();
        io.advance(6);io.stdout=OWNED_READY;var permit=side.poll(io.h);
        assertThat(permit.validUntil()).isEqualTo(NOW.plusSeconds(60));assertThat(side.observationDeadlineNanos()).isEqualTo(Duration.ofSeconds(60).toNanos());
        io.advance(50);assertThatThrownBy(side::observationActive).hasMessage("C8_LAUNCHER_OBSERVATION_DEADLINE");side.stopAndFence();
        var expired=fixture("startup");expired.stdout="";expired.noOwners=true;var other=expired.side();other.begin(expired.h);expired.advance(11);
        assertThatThrownBy(()->other.poll(expired.h)).hasMessage("C8_LAUNCHER_STARTUP_TIMEOUT");other.stopAndFence();
    }
    @Test void signalAloneMismatchedFileTupleInstanceAndUnsafeReadinessCannotStart() throws Exception {
        for(String key:List.of("ready","ids","instance","clock","graph","overflow","duplicate")) {
            var io=fixture(key);var side=io.side();
            switch(key){
                case "ready" -> io.ready.remove("authority_valid");
                case "ids" -> io.ready.putArray("expected_command_ids").add(99).add(1).add(2);
                case "instance" -> io.fresh.put("instance","d".repeat(32));
                case "clock" -> io.ready.put("clock_consistent",false);
                case "graph" -> io.ready.put("ros_wait_graph_ready",false);
                case "overflow" -> io.ready.set("diagnostics",JSON.readTree("{\"bad\":18446744073709551616}"));
                default -> io.stdout=OWNED_READY+"\n"+OWNED_READY;
            }
            var backend=new Simulation();assertThatThrownBy(()->new C8Session(io.clock()).run(backend,side,()->io.tick,()->{})).isInstanceOf(IllegalStateException.class);
            assertThat(backend.started).isFalse();assertThat(backend.canceled).isTrue();assertThat(io.stopWrites).isEqualTo(1);
        }
    }
    @Test void nativeInspectionProvesFreshnessWithoutCrossHostClockArithmeticAndReplayCannotRefresh() throws Exception {
        var io=fixture("clock-domain");io.ready.put("observed_monotonic",1_000_000_000_000L);io.fresh=io.ready.deepCopy();var side=io.side();side.begin(io.h);var p=side.poll(io.h);
        io.advance(5);side.healthy(p);io.advance(1);assertThatThrownBy(()->side.healthy(p)).hasMessage("C8_LAUNCHER_SNAPSHOT_STALE");side.stopAndFence();
        var stale=fixture("stale-file");stale.fresh.put("observed_monotonic",105);var other=stale.side();other.begin(stale.h);
        assertThatThrownBy(()->other.poll(stale.h)).hasMessage("C8_LAUNCHER_INITIAL_READY_STALE");other.stopAndFence();
    }
    @Test void lostProcessReadinessEpochAndCustodyFenceAnActiveRun() throws Exception {
        for(String key:List.of("process","signal","inspection","epoch","custody")) {
            var io=fixture("lost-"+key);var side=io.side();side.begin(io.h);var p=side.poll(io.h);
            switch(key){case "process" -> io.alive=false;case "signal" -> io.stdout="";case "inspection" -> io.readyExit=2;case "epoch" -> io.fresh.put("mqtt_epoch",2);default -> io.custody=false;}
            assertThatThrownBy(()->side.healthy(p)).isInstanceOf(IllegalStateException.class);
            assertThatThrownBy(side::observationActive).hasMessage("C8_LAUNCHER_OBSERVATION_DEADLINE");
            try{side.stopAndFence();}catch(IllegalStateException expected){assertThat(key).isEqualTo("custody");}
        }
    }
    @Test void incompleteExportsNeverStopForSuccessAndFailedCollectorCannotAccept() throws Exception {
        var io=fixture("incomplete");var side=io.side();side.begin(io.h);side.poll(io.h);assertThat(side.exchangeReady(io.h)).isFalse();
        assertThatThrownBy(()->side.acceptAfterStop(io.h)).hasMessage("C8_LAUNCHER_INCOMPLETE_EXCHANGE");assertThat(io.stopWrites).isZero();side.stopAndFence();
        for(String key:List.of("collector","inspection","scope","run","live")) {
            var bad=fixture("collect-"+key);bad.exchange();var binding=bad.side();binding.begin(bad.h);binding.poll(bad.h);
            switch(key){case "collector" -> bad.collectorExit=2;case "inspection" -> bad.inspectionExit=2;case "scope" -> bad.collector.putArray("ids").add(3).add(1).add(99);case "run" -> bad.run.put("primary_failure","OBSERVATION_DEADLINE");default -> bad.collector.put("c8_live_go",true);}
            assertThatThrownBy(()->binding.acceptAfterStop(bad.h)).isInstanceOf(IllegalStateException.class);assertThat(binding.resultAckPersisted(bad.h)).isFalse();binding.stopAndFence();assertThat(bad.stopWrites).isEqualTo(1);
        }
    }
    @Test void cleanupFailurePreservesOriginalErrorAndNeverRetriesOrCreatesSecondOwner() throws Exception {
        var io=fixture("stop-failed");io.readyExit=2;io.stopFailure=true;var backend=new Simulation();
        var error=catchThrowable(()->new C8Session(io.clock()).run(backend,io.side(),()->io.tick,()->{}));
        assertThat(error).hasMessage("C8_LAUNCHER_FRESHNESS_UNVERIFIED");assertThat(error.getSuppressed()).hasSize(1);
        assertThat(io.stopWrites).isEqualTo(1);assertThat(io.waits).isEqualTo(1);assertThat(backend.canceled).isTrue();
    }
    @Test void repeatedStopPreservesCustodyRequestWaitAndExitFailuresWithoutRetry() throws Exception {
        for(String stage:List.of("custody","request","wait","exit")) {
            var io=fixture("stop-stage-"+stage);var side=io.side();side.begin(io.h);
            switch(stage){case "custody"->io.custody=false;case "request"->io.stopFailure=true;
                case "wait"->io.waitFailure=true;default->io.launcherExit=2;}
            var error=catchThrowable(side::stopAndFence);
            assertThat(error).hasMessage("C8_LAUNCHER_STOP_UNCONFIRMED");
            String expected=stage.equals("custody")?"C8_STOP_CUSTODY_FAILED":stage.equals("request")?"C8_STOP_REQUEST_FAILED":"C8_STOP_AWAIT_FAILED";
            assertThat(error.getCause()).hasMessage(expected);
            if(stage.equals("exit"))assertThat(error.getCause().getCause()).hasMessage("C8_LAUNCHER_EXIT_UNCONFIRMED");
            assertThat(catchThrowable(side::stopAndFence)).isSameAs(error);
            assertThat(io.stopWrites).isEqualTo(stage.equals("custody")?0:1);assertThat(io.waits).isEqualTo(1);
            assertThat(side.resultAckPersisted(io.h)).isFalse();assertThat(side.acceptancePending()).isFalse();
        }
    }
    @Test void runtimeFinallyCannotReplaceReadinessFailureWithRepeatedStopFailure() throws Exception {
        var io=fixture("outer-finally");io.readyExit=2;io.launcherExit=2;
        var side=io.side();var backend=new Simulation();
        var primary=catchThrowable(()->new C8Session(io.clock()).run(backend,side,()->io.tick,()->{}));
        assertThat(primary).hasMessage("C8_LAUNCHER_FRESHNESS_UNVERIFIED");
        var suppressed=primary.getSuppressed();assertThat(suppressed).hasSize(1);
        C8Runtime.cleanup(primary,()->{},side::stopAndFence,()->{});
        assertThat(primary.getSuppressed()).containsExactly(suppressed);
        assertThat(io.stopWrites).isEqualTo(1);assertThat(io.waits).isEqualTo(1);
    }
    @Test void stopFailureDuringAcceptanceNeverSelfSuppressesOrBecomesSuccess() throws Exception {
        var io=fixture("stop-in-acceptance");io.exchange();io.launcherExit=2;
        var side=io.side();var backend=new Simulation();
        var error=catchThrowable(()->new C8Session(io.clock()).run(backend,side,()->io.tick,()->{}));
        assertThat(error).hasMessage("C8_LAUNCHER_STOP_UNCONFIRMED");
        assertThat(error.getCause().getCause()).hasMessage("C8_LAUNCHER_EXIT_UNCONFIRMED");
        assertThat(io.stopWrites).isEqualTo(1);assertThat(io.waits).isEqualTo(1);
        assertThat(backend.canceled).isTrue();assertThat(side.resultAckPersisted(io.h)).isFalse();
    }
    @Test void postStopCollectionMayFinishAfterObservationDeadlineWithoutPermittingMoreDispatch() throws Exception {
        var io=fixture("post-stop");io.exchange();io.cleanupAdvance=65;var session=new C8Session(io.clock());var backend=new Simulation();
        new C8Session(io.clock()).run(backend,io.side(),()->io.tick,()->{});
        assertThat(io.tick).isGreaterThan(Duration.ofSeconds(60).toNanos());assertThat(io.collectArgs).isNotNull();assertThat(backend.canceled).isFalse();
    }
    @Test void threeSecondObserverBudgetCannotExtendStartupOrTotalDeadline() throws Exception {
        var io=fixture("probe-budget");io.readyAdvance=2;var side=io.side();side.begin(io.h);
        assertThat(side.poll(io.h)).isNotNull();assertThat(side.observationDeadlineNanos()).isEqualTo(Duration.ofSeconds(60).toNanos());
        io.advance(58);assertThatThrownBy(side::observationActive).hasMessage("C8_LAUNCHER_OBSERVATION_DEADLINE");side.stopAndFence();
        var late=fixture("probe-startup-expired");late.readyAdvance=3;late.stdout="";var other=late.side();other.begin(late.h);
        assertThat(other.poll(late.h)).isNull();late.stdout=OWNED_READY;late.advance(7);
        assertThatThrownBy(()->other.poll(late.h)).hasMessage("C8_LAUNCHER_STARTUP_TIMEOUT");
        assertThat(other.resultAckPersisted(late.h)).isFalse();other.stopAndFence();assertThat(late.stopWrites).isEqualTo(1);
    }
    @Test void concreteStopFileIsExactPrivateOneShotAndNeverOverwrites() throws Exception {
        var dir=Files.createDirectory(temporary.resolve("owned-robot"),PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))).toRealPath();
        writeStop(dir);assertThat(Files.readString(dir.resolve("request-stop"))).isEqualTo("STOP\n");
        assertThat(Files.getPosixFilePermissions(dir.resolve("request-stop"))).isEqualTo(PosixFilePermissions.fromString("rw-------"));
        assertThatThrownBy(()->writeStop(dir)).isInstanceOf(FileAlreadyExistsException.class);
    }
}
