package com.hsmibot.c7;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;
import java.nio.file.*;
import java.time.*;
import static org.assertj.core.api.Assertions.*;
import static com.hsmibot.c7.C7Support.*;
import static com.hsmibot.c7.C8SessionTest.*;

/** Native shapes from pinned source, simulated collection only. No live logs/journals are read. */
class C8NativeRobotSideTest {
    static final class Observed implements C8NativeRobotSide.Observations {
        final JsonNode h;
        ObjectNode report,event,row;
        Instant now=NOW,at=NOW,gateway=NOW,agent=NOW;
        String owner=C8NativeRobotSide.OWNER_STATUS;
        boolean exclusive=true,source=true,stopped;
        Observed(JsonNode h) {
            this.h=h;
            report=JSON.createObjectNode().put("mqtt_connected",true).put("ros_wait_graph_ready",true).put("mqtt_epoch",1)
                    .put("full_ready",false).put("minimal_ready",false);
            var ids=report.putArray("expected_command_ids");for(String key:java.util.List.of("commandId","workflowRunId","stepRunId"))ids.add(h.path(key).asLong());
            report.putObject("diagnostics");
        }
        public void verifySourceContract(){require(source,"UNVERIFIED_SOURCE");}
        public void verifyOwnedSession(){require(exclusive,"UNVERIFIED_NATIVE_OWNER");}
        public Instant gatewayStartedAt(){return gateway;}
        public Instant agentStartedAt(){return agent;}
        public String agentOwnerStatus(){return owner;}
        public C8NativeRobotSide.Sample latestReport(){return new C8NativeRobotSide.Sample(report.toString(),at);}
        public JsonNode acceptedRosResult(){return event;}
        public JsonNode commandJournalRow(){return row;}
        public void stopAndFence(){stopped=true;}
        Clock clock(){return new Clock(){public ZoneId getZone(){return ZoneOffset.UTC;}public Clock withZone(ZoneId z){return this;}public Instant instant(){return now;}};}
        void result(String state) {
            String workflow="mqtt-v1:"+C8NativeRobotSide.sha("hsmibot.tailefcec3.ts.net:8883/hsmibot/v1").substring(0,16)+":"+h.path("workflowRunId").asLong();
            String step="mqtt-v1:"+h.path("commandId").asLong()+":00000000000040008000000000000001";
            var result=JSON.createObjectNode().put("schemaVersion",1).put("type","STEP_RESULT").put("robotId","hsmibot")
                    .put("commandId",h.path("commandId").asLong()).put("workflowRunId",h.path("workflowRunId").asLong())
                    .put("stepRunId",h.path("stepRunId").asLong()).put("status","SUCCEEDED");
            result.putObject("output").put("duration_seconds",1);result.putNull("error");
            var expiry=Instant.parse(h.path("expiresAt").asText());
            row=JSON.createObjectNode().put("id",h.path("commandId").asLong()).put("workflow",h.path("workflowRunId").asLong()).put("step",h.path("stepRunId").asLong())
                    .put("command",h.path("command").toString()).put("fingerprint",C8NativeRobotSide.sha(C8NativeRobotSide.sorted(h.path("command")).toString()))
                    .put("deadline",java.math.BigDecimal.valueOf(expiry.getEpochSecond()).add(java.math.BigDecimal.valueOf(expiry.getNano(),9)).toPlainString())
                    .put("ros_workflow",workflow).put("ros_step",step).put("state",state).put("result",result.toString()).put("attempts",1).put("next_retry",0);
            event=JSON.createObjectNode().put("event","ROS_WAIT_RESULT_ACCEPTED").put("workflow_id",workflow).put("step_id",step).put("status","SUCCEEDED");
            event.set("output",JSON.readTree("{\"action\":\"WAIT\",\"duration_seconds\":1,\"reason\":\"DELAY\"}"));
        }
    }
    @Test void nativeReportAndOwnerBindToPermitAndAckRequiresCorrelatedJournalAndRosEvent() {
        var h=handoff();var io=new Observed(h);var side=new C8NativeRobotSide(io,io.clock());side.requireVerifiedContract();
        var permit=side.poll(h);side.healthy(permit);assertThat(side.resultAckPersisted(h)).isFalse();
        io.result("RESULT");assertThat(side.resultAckPersisted(h)).isFalse();
        // Independent vectors from Python hashlib + protocol.py's canonical JSON definition.
        assertThat(io.row.path("fingerprint").asText()).isEqualTo("213ac763a7f8397d7b553188d8fdf2e40e9e24c3ace8de63385c4f785c036af5");
        assertThat(io.row.path("ros_workflow").asText()).isEqualTo("mqtt-v1:c72153bad7841062:1");
        io.row.put("state","ACKED");assertThat(side.resultAckPersisted(h)).isTrue();assertThat(side.resultAckPersisted(h)).isTrue();
        side.stopAndFence();assertThat(io.stopped).isTrue();
    }
    @Test void waitingForNativeReadinessDoesNotAcceptWrongTypesOrWrongIds() {
        var h=handoff();var io=new Observed(h);var side=new C8NativeRobotSide(io,io.clock());
        io.report.put("ros_wait_graph_ready",false);assertThat(side.poll(h)).isNull();
        io.report.put("ros_wait_graph_ready",true).put("mqtt_connected","true");
        assertThatThrownBy(()->side.poll(h)).hasMessage("C8_NATIVE_REPORT_FIELDS");
        io.report.put("mqtt_connected",true);io.report.putArray("expected_command_ids").add(999).add(1).add(2);
        assertThatThrownBy(()->side.poll(h)).hasMessage("C8_NATIVE_SCOPE_MISMATCH");
        io.report.putArray("expected_command_ids").add(true).add(1).add(2);
        assertThatThrownBy(()->side.poll(h)).hasMessage("C8_NATIVE_INTEGER_REQUIRED");
    }
    @Test void nativeCorrelationPreservesIdsAboveJavascriptSafeIntegerWithoutCoercion() {
        var h=handoff();var command=(ObjectNode)h.path("command");
        h.put("commandId",Long.MAX_VALUE).put("workflowRunId",9007199254740993L).put("stepRunId",9007199254740995L);
        for(String key:java.util.List.of("commandId","workflowRunId","stepRunId"))command.put(key,h.path(key).asLong());
        var io=new Observed(h);var side=new C8NativeRobotSide(io,io.clock());side.poll(h);io.result("ACKED");
        assertThat(side.resultAckPersisted(h)).isTrue();
        io.report.putArray("expected_command_ids").add("9223372036854775807").add(9007199254740993L).add(9007199254740995L);
        assertThatThrownBy(()->side.poll(h)).hasMessage("C8_NATIVE_INTEGER_REQUIRED");
    }
    @Test void nativeReportDoesNotAcceptInventedTimestampSessionOrC7Fields() {
        var h=handoff();var io=new Observed(h);var side=new C8NativeRobotSide(io,io.clock());
        io.report.put("sessionId","mock");assertThatThrownBy(()->side.poll(h)).hasMessage("C8_NATIVE_REPORT_FIELDS");
        assertThatThrownBy(()->C8NativeRobotSide.parse("{\"mqtt_epoch\":1,\"mqtt_epoch\":2}")).hasMessage("C8_NATIVE_INVALID_JSON");
        assertThatThrownBy(()->C8NativeRobotSide.parse("{} {}")).hasMessage("C8_NATIVE_INVALID_JSON");
    }
    @Test void fiveSecondReportCadenceIsBoundedAndReconnectOrOwnershipLossFailsClosed() {
        var h=handoff();var io=new Observed(h);var side=new C8NativeRobotSide(io,io.clock());var permit=side.poll(h);
        io.now=NOW.plusSeconds(5);side.healthy(permit);
        io.now=NOW.plusSeconds(6);assertThatThrownBy(()->side.healthy(permit)).hasMessage("C8_NATIVE_REPORT_STALE");
        io.now=NOW;io.report.put("mqtt_epoch",2);assertThatThrownBy(()->side.healthy(permit)).hasMessage("C8_NATIVE_EPOCH_CHANGED");
        io.report.put("mqtt_epoch",1);io.exclusive=false;
        assertThatThrownBy(()->side.healthy(permit)).hasMessage("UNVERIFIED_NATIVE_OWNER");
    }
    @Test void sourceOwnerModeAndFutureReadinessCannotBeAutoAttested() {
        var h=handoff();var io=new Observed(h);var side=new C8NativeRobotSide(io,io.clock());
        io.source=false;assertThatThrownBy(side::requireVerifiedContract).hasMessage("UNVERIFIED_SOURCE");
        io.owner="NO_VERIFIED_WAIT_AGENT_OWNER";assertThatThrownBy(()->side.poll(h)).hasMessage("C8_NATIVE_AGENT_OWNER");
        io.owner=C8NativeRobotSide.OWNER_STATUS;io.at=NOW.plusSeconds(1);
        assertThatThrownBy(()->side.poll(h)).hasMessage("C8_NATIVE_REPORT_STALE");
        io.at=NOW;io.agent=NOW.plusSeconds(1);assertThatThrownBy(()->side.poll(h)).hasMessage("C8_NATIVE_START_TIME");
        io.agent=NOW;
        io.at=NOW;io.report.put("full_ready",true);assertThatThrownBy(()->side.poll(h)).hasMessage("C8_NATIVE_WRONG_MODE");
    }
    @Test void partialEvidenceWrongStepWrongFingerprintAndFailedResultNeverBecomeSuccess() {
        var h=handoff();var io=new Observed(h);var side=new C8NativeRobotSide(io,io.clock());side.poll(h);io.result("ACKED");
        io.event=null;assertThatThrownBy(()->side.resultAckPersisted(h)).hasMessage("C8_NATIVE_ROS_EVIDENCE_REQUIRED");
        io.result("ACKED");io.row.put("step",999);assertThatThrownBy(()->side.resultAckPersisted(h)).hasMessage("C8_NATIVE_JOURNAL_SCOPE");
        io.result("ACKED");io.row.put("fingerprint","wrong");assertThatThrownBy(()->side.resultAckPersisted(h)).hasMessage("C8_NATIVE_FINGERPRINT");
        io.result("ACKED");io.row.put("deadline","0");assertThatThrownBy(()->side.resultAckPersisted(h)).hasMessage("C8_NATIVE_JOURNAL_DEADLINE");
        io.result("ACKED");io.event.put("step_id","mqtt-v1:3:wrong");assertThatThrownBy(()->side.resultAckPersisted(h)).hasMessage("C8_NATIVE_ROS_RESULT");
        io.result("REVIEW");assertThatThrownBy(()->side.resultAckPersisted(h)).hasMessage("C8_NATIVE_RECONCILIATION_REQUIRED");
        io.result("ACKED");io.row.put("result",io.row.path("result").asText().replace("SUCCEEDED","FAILED"));
        assertThatThrownBy(()->side.resultAckPersisted(h)).hasMessage("C8_NATIVE_MQTT_RESULT");
    }
    @Test void nativeRunbookWindowsCannotBeExtendedByReadiness() {
        var h=handoff();var io=new Observed(h);io.gateway=NOW.minusSeconds(51);
        var side=new C8NativeRobotSide(io,io.clock());var s=new C8Session(io.clock());s.queued(h);
        assertThatThrownBy(()->s.start(side.poll(h),()->{throw new AssertionError("expired startup");})).hasMessage("C8_READINESS_EXPIRY");
    }
    @Test void nativeReconnectDuringCoordinationCancelsBackendAndFencesOwnedRobot() {
        var h=handoff();var io=new Observed(h);var side=new C8NativeRobotSide(io,io.clock());
        var backend=new Simulation(){public void start(){super.start();io.report.put("mqtt_epoch",2);}};
        assertThatThrownBy(()->new C8Session(io.clock()).run(backend,side,()->0,()->{})).hasMessage("C8_NATIVE_EPOCH_CHANGED");
        assertThat(backend.started&&backend.canceled&&io.stopped).isTrue();
    }
    @Test void unavailableSourceAndReadinessTimeoutNeverStartBackend() {
        var h=handoff();var io=new Observed(h);var side=new C8NativeRobotSide(io,io.clock());var backend=new Simulation();
        io.source=false;assertThatThrownBy(()->new C8Session(io.clock()).run(backend,side,()->0,()->{})).hasMessage("UNVERIFIED_SOURCE");
        assertThat(backend.creates).isZero();
        io.source=true;io.report.put("ros_wait_graph_ready",false);var time=new java.util.concurrent.atomic.AtomicLong();
        assertThatThrownBy(()->new C8Session(io.clock()).run(backend,side,time::get,()->time.addAndGet(Duration.ofSeconds(31).toNanos())))
                .hasMessage("C8_READINESS_TIMEOUT");
        assertThat(backend.started).isFalse();assertThat(backend.canceled&&io.stopped).isTrue();
    }
    @Test void disabledGatewayProjectionUsesActualHandoffOrderingAndReviewedExampleOnly() throws Exception {
        Path source=Path.of(System.getProperty("c8.robot-source",Path.of("..").toAbsolutePath().normalize().resolve("C8-robot-source-handoff/source").toString()));
        var template=JSON.readTree(Files.readString(source.resolve("ops/mqtt/gateway.c8.json.example")));
        var h=handoff();var config=C8NativeRobotSide.gatewayConfig(template,h);
        assertThat(config.path("enabled").asBoolean()).isFalse();assertThat(template.path("expected_command_ids").isNull()).isTrue();
        assertThat(config.path("expected_command_ids").toString()).isEqualTo("[3,1,2]");
        ((ObjectNode)template).put("enabled",true);assertThatThrownBy(()->C8NativeRobotSide.gatewayConfig(template,h)).hasMessage("C8_NATIVE_EXAMPLE_REQUIRED");
        ((ObjectNode)template).put("enabled",false).put("motor",true);assertThatThrownBy(()->C8NativeRobotSide.gatewayConfig(template,h)).hasMessage("C8_NATIVE_EXAMPLE_REQUIRED");
    }
}
