package com.hsmibot.c7;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import static org.assertj.core.api.Assertions.*;
import static com.hsmibot.c7.C7Support.*;
import static com.hsmibot.c7.C8SessionTest.*;
import static com.hsmibot.c7.C8ObservationCoordinator.*;
import static com.hsmibot.c7.C8NativeRobotSide.*;

/** Simulated native CLI observations only. No Docker/process, journal or robot I/O. */
class C8ObservationCoordinatorTest {
    static final class Simulated implements Port {
        final ObjectNode h;
        final C8NativeRobotSideTest.Observed old;
        final Owners owners;
        ObjectNode snapshot,observed,exit,metadata,ack;
        final List<List<String>> calls=new ArrayList<>();final List<Duration> budgets=new ArrayList<>();
        Instant now;
        int readyExit,inspectorExit,launchExit,observerExit,downExit;
        String fail="";
        boolean source=true,custody=true,observerActive=true,missingRos;
        int observerWaits,launchWaits;
        Simulated(){this(handoff(),NOW);}
        Simulated(JsonNode h,Instant at) {
            this.h=(ObjectNode)h.deepCopy();now=at;old=new C8NativeRobotSideTest.Observed(this.h);
            owners=new Owners("a".repeat(64),at.toString(),"b".repeat(64),at,123,"456","/offline/c8-simulated-state");
            old.result("ACKED");
            snapshot=old.report.deepCopy().put("lifecycle","running").put("authority_valid",true).put("clock_consistent",true)
                    .put("instance","c".repeat(32)).put("pid",321).put("start","654").put("observed_monotonic",100);
            observed=JSON.createObjectNode().put("event","OWNED_WAIT_AGENT_OBSERVED").put("pid",123).put("start","456").put("readiness_verified",false);
            exit=JSON.createObjectNode().put("event","OWNED_WAIT_AGENT_EXIT_CONFIRMED").put("pid",123).put("start","456").putNull("exit_code");
            metadata=JSON.createObjectNode().put("id",owners.gatewayId()).put("name","/hsmibot-c8-mqtt-gateway")
                    .put("started_at",owners.gatewayStartedAt()).put("finished_at",at.toString()).put("status","exited")
                    .put("running",false).put("pid",0).put("exit_code",0).put("oom_killed",false).put("error","").put("restart_count",0);
            ack=JSON.createObjectNode().put("event","C8_JOURNAL_INSPECTED").put("namespace",NAMESPACE).put("state","ACKED")
                    .put("acked",true).put("result_status","SUCCEEDED").put("live_execution_verified",false)
                    .put("result_sha256",sha(sorted(expectedResult(h)).toString()))
                    .put("command_fingerprint",old.row.path("fingerprint").asText())
                    .put("ros_workflow",old.row.path("ros_workflow").asText()).put("ros_step",old.row.path("ros_step").asText());
            ack.set("expected_command_ids",snapshot.path("expected_command_ids"));
        }
        public void verifySourceContract(){require(source,"SOURCE_UNVERIFIED");}
        public Owners ownership(JsonNode h){require(this.h.equals(h),"WRONG_HANDOFF");return owners;}
        public void verifyCustody(Owners o){require(custody&&owners.equals(o),"CUSTODY_LOST");}
        public void verifyAgentObserverActive(Owners o){require(observerActive,"AGENT_OBSERVER_LOST");}
        public Sample agentObserved(){return new Sample(observed.toString(),owners.agentStartedAt());}
        public Sample rosResult(){return missingRos?null:new Sample(old.event.toString(),now);}
        Reply ok(String raw){return new Reply(0,raw,"");}
        String agentLines(){return observed+"\n"+exit+"\n";}
        public Reply request(List<String> argv,Duration timeout) {
            calls.add(List.copyOf(argv));budgets.add(timeout);
            if(argv.contains(fail))throw new IllegalStateException("REQUEST_TIMED_OUT");
            if(argv.contains("ready"))return new Reply(readyExit,snapshot.toString(),readyExit==0?"":"C8_OBSERVATION_UNVERIFIED");
            if(argv.contains("down"))return new Reply(downExit,downExit==0?agentLines():"",downExit==2?"NO_VERIFIED_WAIT_AGENT_OWNER":"");
            if(argv.contains("acked"))return new Reply(inspectorExit,ack.toString(),inspectorExit==0?"":"C8_OBSERVATION_UNVERIFIED");
            if(argv.contains("inspect"))return ok(metadata.toString());
            if(argv.contains("wait"))return ok("0\n");
            if(argv.contains("stop"))return ok(owners.gatewayId());
            throw new AssertionError("Unverified argv: "+argv);
        }
        public Reply awaitAgentObserver(Duration timeout){observerWaits++;return new Reply(observerExit,agentLines(),"");}
        public Reply awaitAgentLaunch(Duration timeout){launchWaits++;return new Reply(launchExit,"","");}
        Clock clock(){return new Clock(){public ZoneId getZone(){return ZoneOffset.UTC;}public Clock withZone(ZoneId zone){return this;}public Instant instant(){return now;}};}
        C8ObservationCoordinator side(){return new C8ObservationCoordinator(this,clock());}
        long count(String action){return calls.stream().filter(a->a.contains(action)).count();}
    }
    @Test void simulatedSessionStopsOwnedProcessesThenInspectsAckAndNeverRepeatsCommands() {
        var io=new Simulated();var side=io.side();var backend=new Simulation();
        assertThat(io.ack.path("result_sha256").asText()).isEqualTo("ee44a31e26ddd6a42f75242a4f447f25e57b197b2cac8c7810157b1a45fbcb7b");
        new C8Session(io.clock()).run(backend,side,()->0,()->{});
        assertThat(backend.started).isTrue();assertThat(backend.canceled).isFalse();
        assertThat(io.count("stop")).isEqualTo(1);assertThat(io.count("wait")).isEqualTo(1);assertThat(io.count("down")).isEqualTo(1);assertThat(io.count("acked")).isEqualTo(1);
        assertThat(io.calls.getLast()).containsExactly("python3","-B","ops/mqtt/c8_observe.py","acked","--directory",io.owners.stateDirectory(),"--namespace",NAMESPACE,"--ids","3","1","2");
        assertThat(io.calls.stream().filter(a->a.contains("down")).findFirst().orElseThrow())
                .containsExactly("docker","exec","-u","ubuntu",io.owners.rosId(),"python3","-B","/tmp/hsmibot-c8-agent-owner.py","down","--pid","123","--start","456","--timeout","10");
        assertThat(io.calls.stream().filter(a->a.contains("ready")).skip(1).findFirst().orElseThrow()).contains("--instance","c".repeat(32));
        assertThat(io.calls.stream().filter(a->a.contains("inspect")).findFirst().orElseThrow()).contains(INSPECT_TEMPLATE,io.owners.gatewayId());
        assertThat(io.budgets).allMatch(d->!d.isNegative()&&d.compareTo(Duration.ofSeconds(20))<=0);
        int calls=io.calls.size();side.stopAndFence();assertThat(side.resultAckPersisted(io.h)).isTrue();assertThat(io.calls).hasSize(calls);
    }
    @Test void sourceMissingAndDefaultPortFailBeforeCreatingAnyBackendFixture() {
        var backend=new Simulation();var io=new Simulated();io.source=false;
        assertThatThrownBy(()->new C8Session(io.clock()).run(backend,io.side(),()->0,()->{})).hasMessage("SOURCE_UNVERIFIED");
        assertThat(backend.creates).isZero();assertThat(io.calls).isEmpty();
        assertThatThrownBy(()->new C8ObservationCoordinator(new Port(){},io.clock()).requireVerifiedContract()).hasMessage("C8_LIVE_OPERATIONS_BLOCKED");
    }
    @Test void unavailableReadinessTimesOutWithoutStartingAndStillCleansUp() {
        var io=new Simulated();io.readyExit=2;var backend=new Simulation();var nanos=new AtomicLong();
        assertThatThrownBy(()->new C8Session(io.clock()).run(backend,io.side(),nanos::get,()->nanos.addAndGet(Duration.ofSeconds(31).toNanos())))
                .hasMessage("C8_READINESS_TIMEOUT");
        assertThat(backend.started).isFalse();assertThat(backend.canceled).isTrue();assertThat(io.count("stop")).isEqualTo(1);
    }
    @Test void wrongIdsAndInvalidReadinessNeverStartEvenWithSuccessfulHelperExit() {
        for(String key:List.of("authority_valid","clock_consistent","full_ready","pid","instance","expected_command_ids")) {
            var io=new Simulated();
            switch(key) {
                case "pid" -> io.snapshot.put(key,true);
                case "instance" -> io.snapshot.put(key,"bad");
                case "expected_command_ids" -> io.snapshot.putArray(key).add(99).add(1).add(2);
                case "full_ready" -> io.snapshot.put(key,true);
                default -> io.snapshot.put(key,false);
            }
            var backend=new Simulation();
            assertThatThrownBy(()->new C8Session(io.clock()).run(backend,io.side(),()->0,()->{})).isInstanceOf(IllegalStateException.class);
            assertThat(backend.started).isFalse();assertThat(backend.canceled).isTrue();
        }
    }
    @Test void duplicateSnapshotNeverRefreshesAgeAndChangedReplayOrInstanceLatchesReview() {
        var io=new Simulated();var side=io.side();var p=side.poll(io.h);
        assertThat(p.owner()).isEqualTo(io.observed.toString());
        io.now=NOW.plusSeconds(5);side.healthy(p);io.now=NOW.plusSeconds(6);
        assertThatThrownBy(()->side.healthy(p)).hasMessage("C8_NATIVE_REPORT_STALE");
        for(String key:List.of("instance","observed_monotonic","mqtt_epoch")) {
            var changed=new Simulated();var binding=changed.side();var permit=binding.poll(changed.h);
            if(key.equals("instance"))changed.snapshot.put(key,"d".repeat(32));else changed.snapshot.put(key,key.equals("mqtt_epoch")?2:99);
            assertThatThrownBy(()->binding.healthy(permit)).isInstanceOf(IllegalStateException.class);
            assertThatThrownBy(()->binding.poll(changed.h)).hasMessage("C8_OBSERVATION_REQUIRES_REVIEW");
        }
    }
    @Test void newSnapshotCanRefreshButChangedEpochObserverLossAndCustodyLossFailClosed() {
        var io=new Simulated();var side=io.side();var p=side.poll(io.h);io.now=NOW.plusSeconds(5);io.snapshot.put("observed_monotonic",105);side.healthy(p);
        io.snapshot.put("observed_monotonic",106).put("mqtt_epoch",2);
        assertThatThrownBy(()->side.healthy(p)).hasMessage("C8_NATIVE_EPOCH_CHANGED");
        var observer=new Simulated();var observerSide=observer.side();var observerPermit=observerSide.poll(observer.h);observer.observerActive=false;
        assertThatThrownBy(()->observerSide.healthy(observerPermit)).hasMessage("AGENT_OBSERVER_LOST");
        var lost=new Simulated();var custodySide=lost.side();var custodyPermit=custodySide.poll(lost.h);lost.custody=false;
        assertThatThrownBy(()->custodySide.healthy(custodyPermit)).hasMessage("CUSTODY_LOST");
    }
    @Test void inspectorRejectsWrongIdsHashesMappingAndFalseReadinessClaims() {
        for(String key:List.of("expected_command_ids","result_sha256","command_fingerprint","ros_step","live_execution_verified","state")) {
            var io=new Simulated();var side=io.side();side.poll(io.h);
            if(key.equals("expected_command_ids"))io.ack.putArray(key).add(3).add(1).add(99);
            else if(key.equals("live_execution_verified"))io.ack.put(key,true);else io.ack.put(key,"wrong");
            assertThatThrownBy(()->side.resultAckPersisted(io.h)).isInstanceOf(IllegalStateException.class);
            assertThatThrownBy(()->side.resultAckPersisted(io.h)).hasMessage("C8_OBSERVATION_REQUIRES_REVIEW");
            assertThat(io.count("acked")).isEqualTo(1);side.stopAndFence();
        }
    }
    @Test void walOrNonAckInspectorFailureNeverRetriesAndMissingRosWaitsBeforeStop() {
        var io=new Simulated();var side=io.side();side.poll(io.h);io.missingRos=true;
        assertThat(side.resultAckPersisted(io.h)).isFalse();assertThat(io.count("stop")).isZero();
        io.missingRos=false;io.inspectorExit=2;
        assertThatThrownBy(()->side.resultAckPersisted(io.h)).hasMessage("C8_ACK_INSPECTION_UNVERIFIED");
        side.stopAndFence();assertThat(io.count("acked")).isEqualTo(1);
    }
    @Test void badGatewayExitOrStopTimeoutStillAttemptsAgentCleanupAndBlocksInspection() {
        for(String key:List.of("id","exit_code","restart_count","oom_killed","stop")) {
            var io=new Simulated();var side=io.side();side.poll(io.h);
            switch(key) {
                case "id" -> io.metadata.put(key,"d".repeat(64));
                case "oom_killed" -> io.metadata.put(key,true);
                case "stop" -> io.fail="stop";
                default -> io.metadata.put(key,137);
            }
            assertThatThrownBy(()->side.resultAckPersisted(io.h)).hasMessage("C8_NATIVE_CLEANUP_UNCONFIRMED");
            assertThat(io.count("down")).isEqualTo(1);assertThat(io.observerWaits).isEqualTo(1);assertThat(io.launchWaits).isEqualTo(1);
            assertThat(io.count("acked")).isZero();int count=io.calls.size();
            assertThatThrownBy(side::stopAndFence).hasMessage("C8_NATIVE_CLEANUP_UNCONFIRMED");assertThat(io.calls).hasSize(count);
        }
    }
    @Test void retainedObserverCanResolveNaturalExitButNeverPidMismatchMissingExitOrLaunchTimeout() {
        var natural=new Simulated();natural.downExit=2;var binding=natural.side();binding.poll(natural.h);
        assertThat(binding.resultAckPersisted(natural.h)).isTrue();
        for(String key:List.of("pid","exit_code","observer","launch")) {
            var io=new Simulated();var side=io.side();side.poll(io.h);
            switch(key) {
                case "pid" -> io.exit.put(key,999);
                case "exit_code" -> io.exit.put(key,0); // Native pidfd explicitly cannot obtain an exit code.
                case "observer" -> io.observerExit=2;
                default -> io.launchExit=124;
            }
            assertThatThrownBy(()->side.resultAckPersisted(io.h)).hasMessage("C8_NATIVE_CLEANUP_UNCONFIRMED");
        }
    }
    @Test void failedAcceptancePreservesPrimaryAndCleanupErrorsWithoutRepeatingOrDispatching() {
        var io=new Simulated();io.snapshot.put("authority_valid",false);io.fail="stop";var backend=new Simulation();
        var error=catchThrowable(()->new C8Session(io.clock()).run(backend,io.side(),()->0,()->{}));
        assertThat(error).hasMessage("C8_SNAPSHOT_AUTHORITY_OR_CLOCK");assertThat(error.getSuppressed()).hasSize(1);
        assertThat(backend.canceled).isTrue();assertThat(backend.started).isFalse();assertThat(io.count("down")).isEqualTo(1);
    }
    @Test void inspectionCannotExtendAcceptanceDeadlineAndCommitSealsDispatch() {
        var clock=Clock.fixed(NOW,ZoneOffset.UTC);var session=new C8Session(clock);var nanos=new AtomicLong();
        var io=new Simulation(){public boolean resultAckPersisted(JsonNode h){
            assertThat(session.prepare(3,true)).isFalse();
            assertThatThrownBy(()->session.publication(h.path("command").toString())).hasMessage("C8_DISPATCH_CLOSED");
            nanos.set(Duration.ofSeconds(21).toNanos());return true;
        }};
        assertThatThrownBy(()->session.run(io,io,nanos::get,()->{})).hasMessage("C8_RESULT_TIMEOUT");assertThat(io.canceled&&io.stopped).isTrue();
    }
}
