package com.hsmibot.c7;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;
import java.time.*;
import java.util.concurrent.atomic.*;
import static org.assertj.core.api.Assertions.*;
import static com.hsmibot.c7.C7Support.*;

/** All permits/results here are explicitly simulated. No native evidence is constructed. */
class C8SessionTest {
    static final Instant NOW=Instant.parse("2026-10-26T00:00:00Z");
    static ObjectNode handoff() {
        var h=JSON.createObjectNode().put("sessionId","offline-only").put("at",NOW.toString())
                .put("expiresAt",NOW.plusSeconds(120).toString()).put("brokerUri",URI).put("robotId","hsmibot")
                .put("commandId",3).put("workflowRunId",1).put("stepRunId",2);
        var c=h.deepCopy();c.remove(java.util.List.of("sessionId","at","brokerUri"));
        c.put("schemaVersion",1).put("type","COMMAND").put("stepType","CONDITION").put("action","WAIT");
        c.putObject("input").put("duration_seconds",1);h.set("command",c);return h;
    }
    static C8Session.Permit permit(JsonNode h){return new C8Session.Permit(h,NOW,NOW.plusSeconds(60),"simulated-owner");}
    static class Simulation implements C8Session.Backend,C8Session.RobotSide {
        final ObjectNode h=handoff();boolean started,canceled,stopped,done=true,ack=true;int creates;
        public void requireVerifiedContract(){}
        public JsonNode createQueued(){creates++;return h;}
        public void assertQueued(){}
        public void start(){started=true;}
        public void healthy(){}
        public boolean committed(){return done;}
        public void cancelAndFence(){canceled=true;}
        public C8Session.Permit poll(JsonNode value){return permit(value);}
        public void healthy(C8Session.Permit value){}
        public boolean resultAckPersisted(JsonNode value){return ack;}
        public void stopAndFence(){stopped=true;}
    }
    @Test void successfulSimulatedLifecycleIsOneShotAndClosesRobot() {
        var s=new C8Session(Clock.fixed(NOW,ZoneOffset.UTC));var io=new Simulation();
        s.run(io,io,()->0,()->{});
        assertThat(io.started&&io.stopped).isTrue();assertThat(io.canceled).isFalse();
        assertThatThrownBy(()->s.run(io,io,()->0,()->{})).hasMessage("C8_ATTEMPT_ALREADY_USED");assertThat(io.creates).isEqualTo(1);
    }
    @Test void unavailableNativeContractDoesNotCreateOrStartAnything() {
        var io=new Simulation(){public void requireVerifiedContract(){throw new IllegalStateException("UNAVAILABLE");}};
        assertThatThrownBy(()->new C8Session(Clock.fixed(NOW,ZoneOffset.UTC)).run(io,io,()->0,()->{})).hasMessage("UNAVAILABLE");
        assertThat(io.creates).isZero();assertThat(io.started||io.canceled||io.stopped).isFalse();
    }
    @Test void staleWrongOwnerScopeFutureAndExpiringReadinessNeverStarts() {
        var h=handoff();var wrong=h.deepCopy().put("commandId",99);
        for(var p:java.util.List.of(new C8Session.Permit(h,NOW.minusSeconds(3),NOW.plusSeconds(60),"owner"),
                new C8Session.Permit(h,NOW.plusSeconds(1),NOW.plusSeconds(60),"owner"),
                new C8Session.Permit(h,NOW,NOW.plusSeconds(10),"owner"),
                new C8Session.Permit(h,NOW,NOW.plusSeconds(60),""),permit(wrong))) {
            var s=new C8Session(Clock.fixed(NOW,ZoneOffset.UTC));s.queued(h);var invoked=new AtomicBoolean();
            assertThatThrownBy(()->s.start(p,()->invoked.set(true))).isInstanceOf(IllegalStateException.class);
            assertThat(invoked).isFalse();
        }
    }
    @Test void rejectsEveryNonWaitShapeAndNonIntegerDuration() {
        for(String action:java.util.List.of("MOVE_TO_POINT","DOCK","CAMERA","SENSOR","MOTOR")) {
            var h=handoff();((ObjectNode)h.path("command")).put("action",action);
            assertThatThrownBy(()->C8Session.validateCommand(h)).hasMessage("C8_WAIT_ONLY");
        }
        for(String input:java.util.List.of("{\"duration_seconds\":1.0}","{\"duration_seconds\":\"1\"}","{\"duration_seconds\":true}","{\"duration_seconds\":2}","{\"duration_seconds\":1,\"motor\":0}")) {
            var h=handoff();((ObjectNode)h.path("command")).set("input",JSON.readTree(input));
            assertThatThrownBy(()->C8Session.validateCommand(h)).hasMessage("C8_WAIT_ONLY");
        }
    }
    @Test void duplicatePublicationIsBlockedEvenAfterAmbiguousPrepare() {
        var s=new C8Session(Clock.fixed(NOW,ZoneOffset.UTC));var h=handoff();s.queued(h);
        assertThat(s.prepare(3,true)).isFalse();s.start(permit(h),()->{});
        assertThat(s.prepare(3,false)).isFalse();assertThat(s.prepare(3,true)).isTrue();
        assertThat(s.prepare(3,true)).isFalse();s.publication(h.path("command").toString());
        assertThatThrownBy(()->s.publication(h.path("command").toString())).hasMessage("C8_NO_BLIND_RETRY");
        s.inbound(h.path("command"));s.inbound(h.path("command")); // duplicate IDs are left to the production inbox
        assertThatThrownBy(()->s.inbound(h.deepCopy().put("stepRunId",999))).hasMessage("C8_INBOUND_SCOPE");
    }
    @Test void readinessTimeoutAndBackendTerminationCancelAndStopIndependently() {
        var nanos=new AtomicLong();var io=new Simulation(){public C8Session.Permit poll(JsonNode h){return null;}};
        assertThatThrownBy(()->new C8Session(Clock.fixed(NOW,ZoneOffset.UTC)).run(io,io,nanos::get,()->nanos.addAndGet(Duration.ofSeconds(31).toNanos())))
                .hasMessage("C8_READINESS_TIMEOUT");
        assertThat(io.canceled&&io.stopped).isTrue();assertThat(io.started).isFalse();
        var killed=new Simulation(){public void healthy(){throw new IllegalStateException("BACKEND_TERMINATED");}};
        assertThatThrownBy(()->new C8Session(Clock.fixed(NOW,ZoneOffset.UTC)).run(killed,killed,()->0,()->{})).hasMessage("BACKEND_TERMINATED");
        assertThat(killed.canceled&&killed.stopped).isTrue();
        var calls=new AtomicInteger();var terminatedAfterStart=new Simulation(){public void healthy(){if(calls.incrementAndGet()>1)throw new IllegalStateException("BACKEND_TERMINATED");}};
        assertThatThrownBy(()->new C8Session(Clock.fixed(NOW,ZoneOffset.UTC)).run(terminatedAfterStart,terminatedAfterStart,()->0,()->{})).hasMessage("BACKEND_TERMINATED");
        assertThat(terminatedAfterStart.started&&terminatedAfterStart.canceled&&terminatedAfterStart.stopped).isTrue();
    }
    @Test void missingRobotAckIsNotSuccessAndAmbiguousStartIsNeverRetried() {
        var nanos=new AtomicLong();var io=new Simulation();io.ack=false;
        assertThatThrownBy(()->new C8Session(Clock.fixed(NOW,ZoneOffset.UTC)).run(io,io,nanos::get,()->nanos.addAndGet(Duration.ofSeconds(21).toNanos())))
                .hasMessage("C8_RESULT_TIMEOUT");assertThat(io.canceled&&io.stopped).isTrue();
        var lost=new Simulation(){public void start(){super.start();throw new IllegalStateException("LOST_RESPONSE");}};
        assertThatThrownBy(()->new C8Session(Clock.fixed(NOW,ZoneOffset.UTC)).run(lost,lost,()->0,()->{})).hasMessage("LOST_RESPONSE");
        assertThat(lost.started&&lost.canceled&&lost.stopped).isTrue();assertThat(lost.creates).isEqualTo(1);
    }
    @Test void failedCleanupCanBeRetriedButCannotPublishAndDoesNotSkipRobotFence() {
        var s=new C8Session(Clock.fixed(NOW,ZoneOffset.UTC));var io=new Simulation(){
            public C8Session.Permit poll(JsonNode h){throw new IllegalStateException("NOT_READY");}
            public void cancelAndFence(){throw new IllegalStateException("DB_UNAVAILABLE");}
        };
        assertThatThrownBy(()->s.run(io,io,()->0,()->{})).hasMessage("NOT_READY")
                .hasSuppressedException(new IllegalStateException("DB_UNAVAILABLE"));assertThat(io.stopped).isTrue();
        assertThat(s.prepare(3,true)).isFalse();var fenced=new AtomicInteger();s.close(fenced::incrementAndGet);s.close(fenced::incrementAndGet);
        assertThat(fenced).hasValue(1);
    }
    @Test void primaryFailureAndBothUnconfirmedCleanupBranchesAreRetained() {
        var io=new Simulation(){
            public C8Session.Permit poll(JsonNode h){throw new IllegalStateException("READINESS_FAILED");}
            public void cancelAndFence(){throw new IllegalStateException("BACKEND_FENCE_UNCONFIRMED");}
            public void stopAndFence(){throw new IllegalStateException("NATIVE_CLEANUP_UNCONFIRMED");}
        };
        var error=catchThrowable(()->new C8Session(Clock.fixed(NOW,ZoneOffset.UTC)).run(io,io,()->0,()->{}));
        assertThat(error).hasMessage("READINESS_FAILED");assertThat(error.getSuppressed()).hasSize(1);
        assertThat(error.getSuppressed()[0]).hasMessage("BACKEND_FENCE_UNCONFIRMED")
                .hasSuppressedException(new IllegalStateException("NATIVE_CLEANUP_UNCONFIRMED"));
    }
    @Test void leaseExpiryBlocksDispatch() {
        var time=new AtomicReference<>(NOW);
        var clock=new Clock(){public ZoneId getZone(){return ZoneOffset.UTC;}public Clock withZone(ZoneId z){return this;}public Instant instant(){return time.get();}};
        var s=new C8Session(clock);var h=handoff();s.queued(h);s.start(permit(h),()->{});
        time.set(NOW.plusSeconds(59));assertThatThrownBy(()->s.prepare(3,true)).hasMessage("C8_DEADLINE");
    }
}
