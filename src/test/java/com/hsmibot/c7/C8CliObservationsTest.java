package com.hsmibot.c7;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import static org.assertj.core.api.Assertions.*;
import static com.hsmibot.c7.C7Support.*;
import static com.hsmibot.c7.C8SessionTest.*;

/** Simulated owned capture/CLI replies only. No subprocess, journal, ROS or Docker access. */
class C8CliObservationsTest {
    @Test void disconnectedEpochZeroWaitsForFirstNativeConnectionWithoutGrantingReadiness() {
        var h=handoff();var owner=new C8NativeRobotSideTest.Observed(h);
        var stream=new C8CliObservations(h,owner,owner.clock());var side=new C8NativeRobotSide(stream,owner.clock());
        owner.report.put("mqtt_connected",false).put("mqtt_epoch",0);
        stream.accept(1,NOW,owner.report.toString());assertThat(side.poll(h)).isNull();
        owner.report.put("mqtt_connected",true).put("mqtt_epoch",1);
        stream.accept(2,NOW,owner.report.toString());assertThat(side.poll(h)).isNotNull();
    }
    @Test void replayedCaptureCannotRefreshReadinessButNewFiveSecondNativeReportCan() {
        var h=handoff();var owner=new C8NativeRobotSideTest.Observed(h);
        var stream=new C8CliObservations(h,owner,owner.clock());var side=new C8NativeRobotSide(stream,owner.clock());
        assertThat(stream.accept(1,NOW,owner.report.toString())).isTrue();var permit=side.poll(h);
        owner.now=NOW.plusSeconds(5);assertThat(stream.accept(1,NOW,owner.report.toString())).isFalse();side.healthy(permit);
        owner.now=NOW.plusSeconds(6);assertThatThrownBy(()->side.healthy(permit)).hasMessage("C8_NATIVE_REPORT_STALE");
        assertThat(stream.latestReport().collectedAt()).isEqualTo(NOW);
        assertThat(stream.accept(2,owner.now,owner.report.toString())).isTrue();side.healthy(permit);
    }
    @Test void retimestampedCaptureOutOfOrderSequenceAndChangedEpochAreLatched() {
        for(int scenario=0;scenario<3;scenario++) {
            var h=handoff();var owner=new C8NativeRobotSideTest.Observed(h);var stream=new C8CliObservations(h,owner,owner.clock());
            stream.accept(2,NOW,owner.report.toString());owner.now=NOW.plusSeconds(1);
            if(scenario==0)assertThatThrownBy(()->stream.accept(2,owner.now,owner.report.toString())).hasMessage("C8_OBSERVATION_SEQUENCE_REUSE");
            if(scenario==1)assertThatThrownBy(()->stream.accept(1,NOW,owner.report.toString())).hasMessage("C8_OBSERVATION_OUT_OF_ORDER");
            if(scenario==2){owner.report.put("mqtt_epoch",2);assertThatThrownBy(()->stream.accept(3,owner.now,owner.report.toString())).hasMessage("C8_OBSERVATION_EPOCH_CHANGED");}
            assertThatThrownBy(stream::verifyOwnedSession).hasMessage("C8_OBSERVATION_REQUIRES_REVIEW");
        }
    }
    @Test void wrongIdsAndUnownedCaptureNeverGrantReadiness() {
        var h=handoff();var owner=new C8NativeRobotSideTest.Observed(h);var stream=new C8CliObservations(h,owner,owner.clock());
        owner.report.putArray("expected_command_ids").add(999).add(1).add(2);
        assertThatThrownBy(()->stream.accept(1,NOW,owner.report.toString())).hasMessage("C8_NATIVE_SCOPE_MISMATCH");
        var other=new C8CliObservations(h,owner,owner.clock());owner.exclusive=false;
        assertThatThrownBy(()->other.accept(1,NOW,owner.report.toString())).hasMessage("UNVERIFIED_NATIVE_OWNER");
    }
    @Test void duplicateNativeResultIsImmutableAndStdoutCannotProveAcked() {
        var h=handoff();var owner=new C8NativeRobotSideTest.Observed(h);owner.result("ACKED");
        var stream=new C8CliObservations(h,owner,owner.clock());var side=new C8NativeRobotSide(stream,owner.clock());
        stream.accept(1,NOW,owner.report.toString());side.poll(h);stream.accept(2,NOW,owner.event.toString());
        stream.accept(3,NOW,owner.event.toString());
        assertThat(stream.acceptedRosResult()).isEqualTo(owner.event);assertThat(stream.commandJournalRow()).isNull();
        assertThat(side.resultAckPersisted(h)).isFalse(); // even the delegated owner fixture's ACKED row is NOT read
        owner.event.put("status","FAILED").putNull("output");
        assertThatThrownBy(()->stream.accept(4,NOW,owner.event.toString())).hasMessage("C8_OBSERVATION_RESULT_CONFLICT");
        assertThat(stream.acceptedRosResult().path("status").asText()).isEqualTo("SUCCEEDED");
    }
    @Test void mismatchedRosEventCannotReachAcceptedEvidence() {
        var h=handoff();var owner=new C8NativeRobotSideTest.Observed(h);owner.result("RESULT");
        var stream=new C8CliObservations(h,owner,owner.clock());stream.accept(1,NOW,owner.report.toString());
        owner.event.put("step_id","mqtt-v1:999:00000000000040008000000000000001");
        assertThatThrownBy(()->stream.accept(2,NOW,owner.event.toString())).hasMessage("C8_OBSERVATION_ROS_SCOPE");
        assertThat(stream.acceptedRosResult()).isNull();
    }
    @Test void cleanupIsBoundedOrderedOneShotAndUnverifiedOwnerIsNotExitProof() {
        var h=handoff();var owner=new C8NativeRobotSideTest.Observed(h);var commands=new ArrayList<List<String>>();var limits=new ArrayList<Duration>();
        var stream=new C8CliObservations(h,owner,owner.clock(),(command,timeout)->{
            commands.add(command);limits.add(timeout);
            if(command.equals(C8CliObservations.DOWN_AGENT))return new C8CliObservations.Reply(0,"OWNED_WAIT_AGENT_STOP_REQUESTED\n","");
            if(command.equals(C8CliObservations.STATUS_AGENT))return new C8CliObservations.Reply(2,"","NO_VERIFIED_WAIT_AGENT_OWNER\n");
            return new C8CliObservations.Reply(0,"","");
        });
        assertThatThrownBy(stream::stopAndFence).hasMessage("C8_NATIVE_CLEANUP_UNCONFIRMED");
        assertThat(commands).containsExactly(C8CliObservations.STOP_GATEWAY,C8CliObservations.DOWN_AGENT,C8CliObservations.STATUS_AGENT);
        assertThat(limits).containsExactly(Duration.ofSeconds(20),Duration.ofSeconds(10),Duration.ofSeconds(10));
        assertThat(stream.recovery()).isEqualTo(new C8CliObservations.Recovery(true,true,true));
        assertThatThrownBy(stream::stopAndFence).hasMessage("C8_NATIVE_CLEANUP_UNCONFIRMED");assertThat(commands).hasSize(3);
    }
    @Test void uncertainGatewayStopDoesNotSignalAgentAndDefaultRunnerCannotExecuteAnything() {
        var h=handoff();var owner=new C8NativeRobotSideTest.Observed(h);var commands=new ArrayList<List<String>>();
        var stream=new C8CliObservations(h,owner,owner.clock(),(command,timeout)->{
            commands.add(command);throw new IllegalStateException("SIMULATED_TIMEOUT");
        });
        assertThatThrownBy(stream::stopAndFence).hasMessage("C8_NATIVE_CLEANUP_UNCONFIRMED");
        assertThat(commands).containsExactly(C8CliObservations.STOP_GATEWAY,C8CliObservations.STATUS_AGENT);
        assertThat(stream.recovery().agentStopRequested()).isFalse();
        var blocked=new C8CliObservations(h,owner,owner.clock());
        assertThatThrownBy(blocked::stopAndFence).hasMessage("C8_NATIVE_CLEANUP_UNCONFIRMED");
        assertThat(blocked.recovery()).isEqualTo(new C8CliObservations.Recovery(false,false,false));
    }
    @Test void missingReadinessTimesOutCancelsBackendEvenWhenNativeCleanupIsUnconfirmed() {
        var h=handoff();var owner=new C8NativeRobotSideTest.Observed(h);owner.report.put("ros_wait_graph_ready",false);
        var stream=new C8CliObservations(h,owner,owner.clock());stream.accept(1,NOW,owner.report.toString());
        var side=new C8NativeRobotSide(stream,owner.clock());var backend=new Simulation();var nanos=new AtomicLong();
        assertThatThrownBy(()->new C8Session(owner.clock()).run(backend,side,nanos::get,()->nanos.addAndGet(Duration.ofSeconds(31).toNanos())))
                .hasMessage("C8_READINESS_TIMEOUT").hasSuppressedException(new IllegalStateException("C8_NATIVE_CLEANUP_UNCONFIRMED"));
        assertThat(backend.started).isFalse();assertThat(backend.canceled).isTrue();
    }
    @Test void commandsAreExactlyThoseInPinnedRunbookAndOwnerHelper() throws Exception {
        Path source=Path.of(System.getProperty("c8.robot-source"));
        String runbook=Files.readString(source.resolve("ops/mqtt/C8-WAIT-GATEWAY.md"));
        for(var command:List.of(C8CliObservations.STOP_GATEWAY,C8CliObservations.DOWN_AGENT,C8CliObservations.STATUS_AGENT))
            assertThat(runbook).contains(String.join(" ",command));
        String helper=Files.readString(source.resolve("ops/mqtt/c8_agent_owner.py"));
        assertThat(helper).contains("OWNED_WAIT_AGENT_STOP_REQUESTED","NO_VERIFIED_WAIT_AGENT_OWNER","STALE_OR_UNRELATED_OWNER","UNSAFE_OWNER_FILE");
    }
}
