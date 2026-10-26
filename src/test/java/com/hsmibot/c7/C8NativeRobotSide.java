package com.hsmibot.c7;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.*;
import java.util.*;
import static com.hsmibot.c7.C7Support.*;

/** Binds C8Session to d4bb654's actual report/log/journal fields, never to C7 Mock evidence.
 * Observation metadata below is INTERNAL collector state, not a new Robot event/schema.
 * No live collector is provided: report text alone cannot establish process ownership/freshness.
 */
final class C8NativeRobotSide implements C8Session.RobotSide {
    static final String OWNER_STATUS="OWNED_WAIT_AGENT_RUNNING; READINESS_UNVERIFIED";
    static final Set<String> REPORT_FIELDS=Set.of("mqtt_connected","ros_wait_graph_ready","mqtt_epoch",
            "expected_command_ids","diagnostics","full_ready","minimal_ready");
    record Sample(String raw,Instant collectedAt) {}
    interface Observations {
        void verifySourceContract();
        /** Must verify sole Gateway/Agent identity, stream origin and authority, not just a status string. */
        void verifyOwnedSession();
        Instant gatewayStartedAt();
        Instant agentStartedAt();
        String agentOwnerStatus();
        default boolean agentOwnerVerified(){return OWNER_STATUS.equals(agentOwnerStatus());}
        Sample latestReport();
        JsonNode acceptedRosResult();
        /** Actual commands table row; only an independently authorized collector may read live state. */
        JsonNode commandJournalRow();
        void stopAndFence();
    }
    private final Observations observations;
    private final Clock clock;
    private JsonNode handoff;
    private long epoch;
    C8NativeRobotSide(Observations observations,Clock clock){this.observations=observations;this.clock=clock;}
    public void requireVerifiedContract(){observations.verifySourceContract();}
    static JsonNode parse(String raw) {
        require(raw!=null&&raw.getBytes(StandardCharsets.UTF_8).length<=16384,"C8_NATIVE_PAYLOAD_LIMIT");
        try {
            return JsonMapper.builder().enable(tools.jackson.core.StreamReadFeature.STRICT_DUPLICATE_DETECTION)
                    .enable(tools.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build().readTree(raw);
        }catch(Exception e){throw new IllegalStateException("C8_NATIVE_INVALID_JSON");}
    }
    static long integer(JsonNode n) {
        require(n.isIntegralNumber()&&n.canConvertToLong()&&n.asLong()>0,"C8_NATIVE_INTEGER_REQUIRED");return n.asLong();
    }
    static void ids(JsonNode report,JsonNode h) {
        var ids=report.path("expected_command_ids");require(ids.isArray()&&ids.size()==3,"C8_NATIVE_IDS_REQUIRED");
        int i=0;for(String key:List.of("commandId","workflowRunId","stepRunId"))
            require(integer(ids.get(i++))==integer(h.path(key)),"C8_NATIVE_SCOPE_MISMATCH");
    }
    JsonNode report(JsonNode h,Sample sample) {
        observations.verifyOwnedSession();
        require(observations.agentOwnerVerified(),"C8_NATIVE_AGENT_OWNER");
        require(sample!=null&&sample.collectedAt()!=null,"C8_NATIVE_REPORT_MISSING");
        Instant now=clock.instant();
        Instant queuedAt=Instant.parse(h.path("at").asText());
        require(observations.gatewayStartedAt()!=null&&observations.agentStartedAt()!=null
                &&!observations.gatewayStartedAt().isAfter(now)&&!observations.agentStartedAt().isAfter(now),"C8_NATIVE_START_TIME");
        require(!sample.collectedAt().isAfter(now)&&sample.collectedAt().isAfter(now.minusSeconds(6))
                &&!sample.collectedAt().isBefore(queuedAt)
                &&!sample.collectedAt().isBefore(observations.gatewayStartedAt()),"C8_NATIVE_REPORT_STALE");
        var r=parse(sample.raw());require(r.isObject()&&r.propertyNames().equals(REPORT_FIELDS),"C8_NATIVE_REPORT_FIELDS");ids(r,h);
        for(String key:List.of("mqtt_connected","ros_wait_graph_ready"))
            require(r.path(key).isBoolean()&&r.path(key).asBoolean(),"C8_NATIVE_NOT_READY");
        for(String key:List.of("full_ready","minimal_ready"))
            require(r.path(key).isBoolean()&&!r.path(key).asBoolean(),"C8_NATIVE_WRONG_MODE");
        integer(r.path("mqtt_epoch"));require(r.path("diagnostics").isObject(),"C8_NATIVE_DIAGNOSTICS");
        for(var entry:r.path("diagnostics").properties())
            require(entry.getValue().isIntegralNumber()&&entry.getValue().canConvertToInt()&&entry.getValue().asInt()==0,"C8_NATIVE_DIAGNOSTICS");
        return r;
    }
    public C8Session.Permit poll(JsonNode h) {
        C8Session.validateCommand(h);
        if(handoff==null)handoff=h.deepCopy();else require(handoff.equals(h),"C8_NATIVE_HANDOFF_CHANGED");
        // A not-yet-ready native report is a bounded wait, not permission to start.
        var sample=observations.latestReport();if(sample==null)return null;
        var r=parse(sample.raw());
        require(r.isObject()&&r.propertyNames().equals(REPORT_FIELDS),"C8_NATIVE_REPORT_FIELDS");ids(r,h);
        for(String key:List.of("mqtt_connected","ros_wait_graph_ready")) {
            require(r.path(key).isBoolean(),"C8_NATIVE_REPORT_FIELDS");if(!r.path(key).asBoolean())return null;
        }
        r=report(h,sample);
        if(!sample.collectedAt().isAfter(clock.instant().minusSeconds(2)))return null;
        epoch=integer(r.path("mqtt_epoch"));
        Instant until=observations.gatewayStartedAt().plusSeconds(60);
        if(observations.agentStartedAt().plusSeconds(90).isBefore(until))until=observations.agentStartedAt().plusSeconds(90);
        // These are Backend acceptance bounds from the Robot runbook, not a native distributed lease.
        return new C8Session.Permit(handoff.deepCopy(),sample.collectedAt(),until,observations.agentOwnerStatus());
    }
    public void healthy(C8Session.Permit permit) {
        require(handoff!=null&&handoff.equals(permit.handoff()),"C8_NATIVE_SCOPE_MISMATCH");
        require(epoch==integer(report(handoff,observations.latestReport()).path("mqtt_epoch")),"C8_NATIVE_EPOCH_CHANGED");
        require(clock.instant().isBefore(permit.validUntil()),"C8_NATIVE_WINDOW_EXPIRED");
    }
    static String sha(String text) {
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));}
        catch(Exception e){throw new IllegalStateException("C8_NATIVE_HASH_FAILURE");}
    }
    static JsonNode sorted(JsonNode n) {
        if(n.isObject()) {
            var result=JSON.createObjectNode();var keys=new TreeSet<>(n.propertyNames());
            for(String key:keys)result.set(key,sorted(n.path(key)));return result;
        }
        if(n.isArray()){var result=JSON.createArrayNode();for(var child:n)result.add(sorted(child));return result;}
        return n;
    }
    public boolean resultAckPersisted(JsonNode h) {
        require(handoff!=null&&handoff.equals(h),"C8_NATIVE_SCOPE_MISMATCH");
        var row=observations.commandJournalRow();if(row==null)return false;
        String[] columns={"id","workflow","step"}, keys={"commandId","workflowRunId","stepRunId"};
        for(int i=0;i<3;i++)require(integer(row.path(columns[i]))==integer(h.path(keys[i])),"C8_NATIVE_JOURNAL_SCOPE");
        require(parse(row.path("command").asText()).equals(h.path("command"))
                &&sha(sorted(h.path("command")).toString()).equals(row.path("fingerprint").asText()),"C8_NATIVE_FINGERPRINT");
        var deadline=Instant.parse(h.path("expiresAt").asText());
        try {
            require(new java.math.BigDecimal(row.path("deadline").asText()).compareTo(java.math.BigDecimal.valueOf(deadline.getEpochSecond())
                    .add(java.math.BigDecimal.valueOf(deadline.getNano(),9)))==0,"C8_NATIVE_JOURNAL_DEADLINE");
        }catch(NumberFormatException e){throw new IllegalStateException("C8_NATIVE_JOURNAL_DEADLINE");}
        String workflow="mqtt-v1:"+sha("hsmibot.tailefcec3.ts.net:8883/hsmibot/v1").substring(0,16)+":"+h.path("workflowRunId").asLong();
        require(workflow.equals(row.path("ros_workflow").asText())&&row.path("ros_step").asText().matches(
                "mqtt-v1:"+h.path("commandId").asLong()+":[0-9a-f]{32}"),"C8_NATIVE_ROS_MAPPING");
        String state=row.path("state").asText();
        require(Set.of("RECEIVED","IN_FLIGHT","RESULT","ACKED").contains(state),"C8_NATIVE_RECONCILIATION_REQUIRED");
        if(!"ACKED".equals(state))return false;
        var result=parse(row.path("result").asText());
        var event=observations.acceptedRosResult();require(event!=null&&event.isObject()&&event.propertyNames().equals(
                Set.of("event","workflow_id","step_id","status","output")),"C8_NATIVE_ROS_EVIDENCE_REQUIRED");
        require("ROS_WAIT_RESULT_ACCEPTED".equals(event.path("event").asText())&&workflow.equals(event.path("workflow_id").asText())
                &&row.path("ros_step").equals(event.path("step_id"))&&"SUCCEEDED".equals(event.path("status").asText())
                &&event.path("output").equals(JSON.readTree("{\"action\":\"WAIT\",\"duration_seconds\":1,\"reason\":\"DELAY\"}")),"C8_NATIVE_ROS_RESULT");
        require(sorted(result).toString().equals(sorted(expectedResult(h)).toString()),"C8_NATIVE_MQTT_RESULT");return true;
    }
    static JsonNode expectedResult(JsonNode h) {
        var expected=JSON.createObjectNode().put("schemaVersion",1).put("type","STEP_RESULT").put("robotId","hsmibot")
                .put("commandId",h.path("commandId").asLong()).put("workflowRunId",h.path("workflowRunId").asLong())
                .put("stepRunId",h.path("stepRunId").asLong()).put("status","SUCCEEDED");
        expected.putObject("output").put("duration_seconds",1);expected.putNull("error");
        return expected;
    }
    /** Produces a disabled projection of the reviewed example; never reads/writes a private live config. */
    static JsonNode gatewayConfig(JsonNode example,JsonNode h) {
        C8Session.validateCommand(h);require(example.isObject()&&example.propertyNames().equals(Set.of("enabled","expected_command_ids","broker_host","broker_port",
                "ca_file","username","password_file","client_id","topic_prefix","state_dir","authority_review_file","transit_margin_seconds","max_records","max_state_bytes"))
                &&example.path("enabled").isBoolean()&&!example.path("enabled").asBoolean()
                &&example.path("expected_command_ids").isNull()&&"hsmibot.tailefcec3.ts.net".equals(example.path("broker_host").asText())
                &&example.path("broker_port").isIntegralNumber()&&example.path("broker_port").canConvertToInt()&&example.path("broker_port").asInt()==8883
                &&"hsmibot/v1".equals(example.path("topic_prefix").asText())&&"hsmibot-robot".equals(example.path("username").asText()),"C8_NATIVE_EXAMPLE_REQUIRED");
        ObjectNode result=(ObjectNode)example.deepCopy();var ids=result.putArray("expected_command_ids");
        for(String key:List.of("commandId","workflowRunId","stepRunId"))ids.add(integer(h.path(key)));return result;
    }
    public void stopAndFence(){observations.stopAndFence();}
}
