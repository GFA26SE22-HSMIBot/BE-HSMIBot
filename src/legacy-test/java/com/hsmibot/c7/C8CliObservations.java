package com.hsmibot.c7;

import tools.jackson.databind.JsonNode;
import java.time.*;
import java.util.*;
import static com.hsmibot.c7.C7Support.*;

/** Owned native stdout buffering and cleanup requests only. No journal reader or runtime runner.
 * Sequence/capture time are internal stream metadata, never added to Robot JSON.
 */
final class C8CliObservations implements C8NativeRobotSide.Observations {
    static final List<String> STOP_GATEWAY=List.of("docker","compose","-p","hsmibot-c8","-f","ops/mqtt/compose.c8.yaml",
            "--profile","c8-wait","stop","-t","15","robot-mqtt-gateway");
    static final List<String> DOWN_AGENT=List.of("docker","exec","-u","ubuntu","gfa26se22-hsmibot-ros",
            "python3","-B","/tmp/hsmibot-c8-agent-owner.py","down");
    static final List<String> STATUS_AGENT=List.of("docker","exec","-u","ubuntu","gfa26se22-hsmibot-ros",
            "python3","-B","/tmp/hsmibot-c8-agent-owner.py","status");
    record Reply(int exit,String stdout,String stderr) {}
    interface Cli { Reply request(List<String> command,Duration timeout); }
    static final Cli BLOCKED=(command,timeout)->{throw new IllegalStateException("C8_LIVE_OPERATIONS_BLOCKED");};
    record Recovery(boolean gatewayStopRequested,boolean agentStopRequested,boolean ownerUnverified) {}
    private final JsonNode handoff;
    private final C8NativeRobotSide.Observations owner;
    private final Clock clock;
    private final Cli cli;
    private long sequence,epoch;
    private String lastFrame,failure;
    private Instant captured;
    private C8NativeRobotSide.Sample report;
    private JsonNode ros;
    private boolean cleanupAttempted;
    private Recovery recovery=new Recovery(false,false,false);
    C8CliObservations(JsonNode h,C8NativeRobotSide.Observations owner,Clock clock){this(h,owner,clock,BLOCKED);}
    C8CliObservations(JsonNode h,C8NativeRobotSide.Observations owner,Clock clock,Cli cli){
        C8Session.validateCommand(h);this.handoff=h.deepCopy();this.owner=owner;this.clock=clock;this.cli=cli;
    }
    synchronized boolean accept(long number,Instant at,String nativeJson) {
        try {
            verifyOwnedSession();
            var value=C8NativeRobotSide.parse(nativeJson);String canonical=C8NativeRobotSide.sorted(value).toString();
            require(number>0&&at!=null,"C8_OBSERVATION_METADATA");
            if(number==sequence) {
                require(canonical.equals(lastFrame)&&at.equals(captured),"C8_OBSERVATION_SEQUENCE_REUSE");return false;
            }
            require(number>sequence,"C8_OBSERVATION_OUT_OF_ORDER");
            require(!at.isAfter(clock.instant())&&!at.isBefore(Instant.parse(handoff.path("at").asText()))
                    &&(captured==null||!at.isBefore(captured)),"C8_OBSERVATION_CAPTURE_TIME");
            if(value.isObject()&&value.propertyNames().equals(C8NativeRobotSide.REPORT_FIELDS)) {
                C8NativeRobotSide.ids(value,handoff);
                var n=value.path("mqtt_epoch");require(n.isIntegralNumber()&&n.canConvertToLong()&&n.asLong()>=0,"C8_NATIVE_INTEGER_REQUIRED");
                long next=n.asLong(); // Native transport starts at epoch 0 before its first connection.
                require(epoch==0||epoch==next,"C8_OBSERVATION_EPOCH_CHANGED");
                epoch=next;report=new C8NativeRobotSide.Sample(nativeJson,at);
            } else {
                require(report!=null,"C8_OBSERVATION_RESULT_BEFORE_REPORT");
                require(value.isObject()&&value.propertyNames().equals(Set.of("event","workflow_id","step_id","status","output"))
                        &&"ROS_WAIT_RESULT_ACCEPTED".equals(value.path("event").asText()),"C8_OBSERVATION_EVENT_FIELDS");
                String workflow="mqtt-v1:"+C8NativeRobotSide.sha("hsmibot.tailefcec3.ts.net:8883/hsmibot/v1").substring(0,16)+":"+handoff.path("workflowRunId").asLong();
                require(workflow.equals(value.path("workflow_id").asText())&&value.path("step_id").asText().matches(
                        "mqtt-v1:"+handoff.path("commandId").asLong()+":[0-9a-f]{32}"),"C8_OBSERVATION_ROS_SCOPE");
                require(("SUCCEEDED".equals(value.path("status").asText())&&value.path("output").equals(JSON.readTree(
                        "{\"action\":\"WAIT\",\"duration_seconds\":1,\"reason\":\"DELAY\"}")))
                        ||("FAILED".equals(value.path("status").asText())&&value.path("output").isNull()),"C8_OBSERVATION_ROS_RESULT");
                require(ros==null||ros.equals(value),"C8_OBSERVATION_RESULT_CONFLICT");ros=value.deepCopy();
            }
            sequence=number;captured=at;lastFrame=canonical;return true;
        }catch(RuntimeException e){failure="C8_OBSERVATION_REQUIRES_REVIEW";throw e;}
    }
    public void verifySourceContract(){owner.verifySourceContract();}
    public synchronized void verifyOwnedSession(){
        require(failure==null&&!cleanupAttempted,"C8_OBSERVATION_REQUIRES_REVIEW");owner.verifyOwnedSession();
    }
    public Instant gatewayStartedAt(){return owner.gatewayStartedAt();}
    public Instant agentStartedAt(){return owner.agentStartedAt();}
    public String agentOwnerStatus(){return owner.agentOwnerStatus();}
    public synchronized C8NativeRobotSide.Sample latestReport(){return report;}
    public synchronized JsonNode acceptedRosResult(){return ros==null?null:ros.deepCopy();}
    public JsonNode commandJournalRow(){return null;} // Existing CLI/stdout does not expose durable RESULT_ACK.
    Recovery recovery(){return recovery;}
    public synchronized void stopAndFence() {
        if(cleanupAttempted)throw new IllegalStateException("C8_NATIVE_CLEANUP_UNCONFIRMED");
        cleanupAttempted=true;
        boolean gateway=false,agent=false,unverified=false;
        // Never signal anything if current process/container custody cannot be established.
        try {
            owner.verifyOwnedSession();
            try {gateway=cli.request(STOP_GATEWAY,Duration.ofSeconds(20)).exit()==0;}catch(RuntimeException ignored){}
            if(gateway)try {
                var reply=cli.request(DOWN_AGENT,Duration.ofSeconds(10));
                agent=reply.exit()==0&&"OWNED_WAIT_AGENT_STOP_REQUESTED".equals(reply.stdout().strip());
            }catch(RuntimeException ignored){}
            try {
                var reply=cli.request(STATUS_AGENT,Duration.ofSeconds(10));
                unverified=reply.exit()==2&&"NO_VERIFIED_WAIT_AGENT_OWNER".equals(reply.stderr().strip());
            }catch(RuntimeException ignored){}
        }finally{recovery=new Recovery(gateway,agent,unverified);}
        // Exit 2 also means unsafe/stale records or permission/pidfd errors, NOT proof of exit.
        // Compose stop exit 0 is not an independently observed container identity/state either.
        throw new IllegalStateException("C8_NATIVE_CLEANUP_UNCONFIRMED");
    }
}
