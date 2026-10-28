package com.hsmibot.c7;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;
import java.time.*;
import java.util.*;
import static com.hsmibot.c7.C7Support.*;
import static com.hsmibot.c7.C8NativeRobotSide.*;

/** Robot 3785029 observation binding only. Port has no live implementation or shell execution. */
final class C8ObservationCoordinator implements C8Session.RobotSide {
    static final String NAMESPACE="hsmibot.tailefcec3.ts.net:8883/hsmibot/v1";
    static final String INSPECT_TEMPLATE="{\"id\":{{json .Id}},\"name\":{{json .Name}},\"started_at\":{{json .State.StartedAt}},\"finished_at\":{{json .State.FinishedAt}},\"status\":{{json .State.Status}},\"running\":{{json .State.Running}},\"pid\":{{json .State.Pid}},\"exit_code\":{{json .State.ExitCode}},\"oom_killed\":{{json .State.OOMKilled}},\"error\":{{json .State.Error}},\"restart_count\":{{json .RestartCount}}}";
    static final Set<String> SNAPSHOT_FIELDS=Set.of("mqtt_connected","ros_wait_graph_ready","mqtt_epoch",
            "expected_command_ids","diagnostics","full_ready","minimal_ready","lifecycle","authority_valid",
            "clock_consistent","instance","pid","start","observed_monotonic");
    record Owners(String gatewayId,String gatewayStartedAt,String rosId,Instant agentStartedAt,
                  long agentPid,String agentStart,String stateDirectory) {}
    record Reply(int exit,String stdout,String stderr) {}
    interface Port {
        default void verifySourceContract(){throw blocked();}
        /** New handoff already committed. Establish and retain original launch/container custody. */
        default Owners ownership(JsonNode handoff){throw blocked();}
        /** Same original container IDs, namespace, authority and exclusive participant custody. */
        default void verifyCustody(Owners owners){throw blocked();}
        default void verifyAgentObserverActive(Owners owners){throw blocked();}
        default Sample agentObserved(){throw blocked();}
        default Sample rosResult(){throw blocked();}
        /** Enforce timeout; exact argv only, never a shell; host inspector runs as authorized uid 10001. */
        default Reply request(List<String> argv,Duration timeout){throw blocked();}
        default Reply awaitAgentObserver(Duration timeout){throw blocked();}
        default Reply awaitAgentLaunch(Duration timeout){throw blocked();}
    }
    static IllegalStateException blocked(){return new IllegalStateException("C8_LIVE_OPERATIONS_BLOCKED");}
    private final Port port;
    private final Clock clock;
    private final C8NativeRobotSide readiness;
    private Owners owners;
    private JsonNode handoff,snapshot,agent,ros;
    private Sample report;
    private boolean failed,cleanupAttempted,cleaned,inspected,inspectionAttempted;
    C8ObservationCoordinator(Port port,Clock clock) {
        this.port=port;this.clock=clock;
        readiness=new C8NativeRobotSide(new Observations(){
            public void verifySourceContract(){port.verifySourceContract();}
            public void verifyOwnedSession(){custody();port.verifyAgentObserverActive(owners);}
            public Instant gatewayStartedAt(){return Instant.parse(owners.gatewayStartedAt());}
            public Instant agentStartedAt(){return owners.agentStartedAt();}
            public String agentOwnerStatus(){return agent.toString();} // Internal Permit label, not status stdout.
            public boolean agentOwnerVerified(){return agent!=null;}
            public Sample latestReport(){return report;}
            public JsonNode acceptedRosResult(){return ros;}
            public JsonNode commandJournalRow(){return null;} // Never fabricate a row from an inspection summary.
            public void stopAndFence(){C8ObservationCoordinator.this.stopAndFence();}
        },clock);
    }
    public void requireVerifiedContract(){port.verifySourceContract();}
    private void custody(){require(!failed,"C8_OBSERVATION_REQUIRES_REVIEW");port.verifyCustody(owners);}
    private static void fields(JsonNode value,Set<String> keys){require(value.isObject()&&value.propertyNames().equals(keys),"C8_OBSERVATION_FIELDS");}
    private static boolean text(JsonNode n){return n.isTextual()&&!n.asText().isBlank();}
    private void initialize(JsonNode h) {
        C8Session.validateCommand(h);
        if(handoff!=null){require(handoff.equals(h),"C8_NATIVE_HANDOFF_CHANGED");return;}
        handoff=h.deepCopy();owners=port.ownership(h.deepCopy());
        require(owners!=null&&owners.gatewayId().matches("[0-9a-f]{64}")&&owners.rosId().matches("[0-9a-f]{64}")
                &&!owners.gatewayId().equals(owners.rosId())&&owners.agentPid()>1&&owners.agentPid()<=Integer.MAX_VALUE
                &&owners.agentStart().matches("[0-9]+"),"C8_OBSERVATION_OWNER");
        var queued=Instant.parse(h.path("at").asText());var gateway=Instant.parse(owners.gatewayStartedAt());
        require(!gateway.isBefore(queued)&&!gateway.isAfter(clock.instant())&&owners.agentStartedAt()!=null
                &&!owners.agentStartedAt().isBefore(queued)&&!owners.agentStartedAt().isAfter(clock.instant()),"C8_NATIVE_START_TIME");
        var directory=java.nio.file.Path.of(owners.stateDirectory());
        require(directory.isAbsolute()&&directory.normalize().equals(directory),"C8_OBSERVATION_STATE_PATH");
    }
    private JsonNode captured(Sample sample) {
        require(sample!=null&&sample.collectedAt()!=null&&!sample.collectedAt().isAfter(clock.instant())
                &&!sample.collectedAt().isBefore(Instant.parse(handoff.path("at").asText())),"C8_OBSERVATION_CAPTURE_TIME");
        return parse(sample.raw());
    }
    private void bindAgent() {
        if(agent!=null)return;
        var value=captured(port.agentObserved());
        fields(value,Set.of("event","pid","start","readiness_verified"));
        require("OWNED_WAIT_AGENT_OBSERVED".equals(value.path("event").asText())
                &&integer(value.path("pid"))==owners.agentPid()&&value.path("start").isTextual()
                &&owners.agentStart().equals(value.path("start").asText())
                &&value.path("readiness_verified").isBoolean()&&!value.path("readiness_verified").asBoolean(),"C8_AGENT_OBSERVER_IDENTITY");
        agent=value.deepCopy();
    }
    List<String> readyCommand() {
        var argv=new ArrayList<>(List.of("docker","exec","-u","10001",owners.gatewayId(),"python3","-B",
                "/tmp/c8-observe.py","ready","--directory","/tmp/c8-observation","--ids"));
        addIds(argv);
        if(snapshot!=null)argv.addAll(List.of("--instance",snapshot.path("instance").asText()));
        return List.copyOf(argv);
    }
    private void addIds(List<String> argv){for(String key:List.of("commandId","workflowRunId","stepRunId"))argv.add(Long.toString(integer(handoff.path(key))));}
    private boolean refresh() {
        custody();bindAgent();port.verifyAgentObserverActive(owners);
        var reply=port.request(readyCommand(),Duration.ofSeconds(5));
        if(reply.exit()==2)return false; // Bounded startup wait; healthy() treats this as owner/readiness loss.
        require(reply.exit()==0&&reply.stderr().isBlank(),"C8_SNAPSHOT_UNVERIFIED");
        var value=parse(reply.stdout());fields(value,SNAPSHOT_FIELDS);ids(value,handoff);
        require(value.path("instance").isTextual()&&value.path("instance").asText().matches("[0-9a-f]{32}")
                &&integer(value.path("pid"))<=Integer.MAX_VALUE&&text(value.path("start"))
                &&value.path("start").asText().matches("[0-9]+"),"C8_SNAPSHOT_IDENTITY");
        require("running".equals(value.path("lifecycle").asText()),"C8_SNAPSHOT_LIFECYCLE");
        for(String key:List.of("authority_valid","clock_consistent"))
            require(value.path(key).isBoolean()&&value.path(key).asBoolean(),"C8_SNAPSHOT_AUTHORITY_OR_CLOCK");
        var monotonic=value.path("observed_monotonic");
        require(monotonic.isNumber()&&Double.isFinite(monotonic.asDouble())&&monotonic.asDouble()>=0,"C8_SNAPSHOT_MONOTONIC");
        boolean newer=snapshot==null;
        if(snapshot!=null) {
            for(String key:List.of("instance","pid","start"))require(snapshot.path(key).equals(value.path(key)),"C8_SNAPSHOT_OWNER_CHANGED");
            int order=monotonic.decimalValue().compareTo(snapshot.path("observed_monotonic").decimalValue());
            require(order>=0,"C8_SNAPSHOT_OUT_OF_ORDER");newer=order>0;
            if(!newer)require(snapshot.equals(value),"C8_SNAPSHOT_REPLAY_CHANGED");
        }
        if(newer) {
            snapshot=value.deepCopy();ObjectNode projection=JSON.createObjectNode();
            for(String key:REPORT_FIELDS)projection.set(key,value.path(key));
            report=new Sample(projection.toString(),clock.instant());
        }
        return true;
    }
    public C8Session.Permit poll(JsonNode h) {
        try {initialize(h);return refresh()?readiness.poll(h):null;}
        catch(RuntimeException e){failed=true;throw e;}
    }
    public void healthy(C8Session.Permit permit) {
        try {require(!cleanupAttempted,"C8_OBSERVATION_CLOSED");require(refresh(),"C8_SNAPSHOT_READINESS_LOST");readiness.healthy(permit);}
        catch(RuntimeException e){failed=true;throw e;}
    }
    private JsonNode rosEvent() {
        var sample=port.rosResult();if(sample==null)return null;
        var event=captured(sample);fields(event,Set.of("event","workflow_id","step_id","status","output"));
        require("ROS_WAIT_RESULT_ACCEPTED".equals(event.path("event").asText())
                &&workflow().equals(event.path("workflow_id").asText())
                &&event.path("step_id").asText().matches("mqtt-v1:"+handoff.path("commandId").asLong()+":[0-9a-f]{32}")
                &&"SUCCEEDED".equals(event.path("status").asText())
                &&event.path("output").equals(JSON.readTree("{\"action\":\"WAIT\",\"duration_seconds\":1,\"reason\":\"DELAY\"}")),"C8_NATIVE_ROS_RESULT");
        require(ros==null||ros.equals(event),"C8_OBSERVATION_RESULT_CONFLICT");ros=event.deepCopy();return ros;
    }
    private String workflow(){return "mqtt-v1:"+sha(NAMESPACE).substring(0,16)+":"+handoff.path("workflowRunId").asLong();}
    public boolean resultAckPersisted(JsonNode h) {
        try{return finish(h);}catch(RuntimeException e){failed=true;throw e;}
    }
    private boolean finish(JsonNode h) {
        require(handoff!=null&&handoff.equals(h),"C8_NATIVE_SCOPE_MISMATCH");
        require(!failed,"C8_OBSERVATION_REQUIRES_REVIEW");if(inspected)return true;
        if(rosEvent()==null)return false;
        require(!inspectionAttempted,"C8_ACK_INSPECTION_ALREADY_ATTEMPTED");inspectionAttempted=true;
        // Invoked by C8Session only after production Backend completion and closing its dispatch gate.
        stopAndFence();
        var argv=new ArrayList<>(List.of("python3","-B","ops/mqtt/c8_observe.py","acked","--directory",
                owners.stateDirectory(),"--namespace",NAMESPACE,"--ids"));addIds(argv);
        var reply=port.request(List.copyOf(argv),Duration.ofSeconds(5));
        require(reply.exit()==0&&reply.stderr().isBlank(),"C8_ACK_INSPECTION_UNVERIFIED");
        var ack=parse(reply.stdout());
        fields(ack,Set.of("event","expected_command_ids","namespace","state","acked","result_status","result_sha256",
                "command_fingerprint","ros_workflow","ros_step","live_execution_verified"));ids(ack,h);
        require("C8_JOURNAL_INSPECTED".equals(ack.path("event").asText())&&NAMESPACE.equals(ack.path("namespace").asText())
                &&"ACKED".equals(ack.path("state").asText())&&ack.path("acked").isBoolean()&&ack.path("acked").asBoolean()
                &&"SUCCEEDED".equals(ack.path("result_status").asText())
                &&ack.path("live_execution_verified").isBoolean()&&!ack.path("live_execution_verified").asBoolean(),"C8_ACK_NOT_CONFIRMED");
        require(sha(sorted(h.path("command")).toString()).equals(ack.path("command_fingerprint").asText())
                &&sha(sorted(expectedResult(h)).toString()).equals(ack.path("result_sha256").asText()),"C8_ACK_HASH_MISMATCH");
        require(workflow().equals(ack.path("ros_workflow").asText())&&ros.path("step_id").equals(ack.path("ros_step")),"C8_ACK_ROS_MAPPING");
        inspected=true;return true;
    }
    private static void ok(Reply r,String code){require(r.exit()==0&&r.stderr().isBlank(),code);}
    private void gatewayExit(Reply reply) {
        ok(reply,"C8_GATEWAY_EXIT_UNVERIFIED");var row=parse(reply.stdout());
        fields(row,Set.of("id","name","started_at","finished_at","status","running","pid","exit_code","oom_killed","error","restart_count"));
        require(owners.gatewayId().equals(row.path("id").asText())&&"/hsmibot-c8-mqtt-gateway".equals(row.path("name").asText())
                &&owners.gatewayStartedAt().equals(row.path("started_at").asText()),"C8_GATEWAY_OWNER_CHANGED");
        var end=Instant.parse(row.path("finished_at").asText());
        require(!end.isBefore(Instant.parse(owners.gatewayStartedAt()))&&!end.isAfter(clock.instant())
                &&"exited".equals(row.path("status").asText())&&row.path("running").isBoolean()&&!row.path("running").asBoolean()
                &&row.path("oom_killed").isBoolean()&&!row.path("oom_killed").asBoolean()
                &&row.path("error").isTextual()&&row.path("error").asText().isEmpty(),"C8_GATEWAY_EXIT_UNVERIFIED");
        for(String key:List.of("pid","exit_code","restart_count"))require(row.path(key).isIntegralNumber()
                &&row.path(key).canConvertToInt()&&row.path(key).asInt()==0,"C8_GATEWAY_EXIT_UNVERIFIED");
    }
    private void agentExit(Reply reply) {
        ok(reply,"C8_AGENT_EXIT_UNVERIFIED");var lines=reply.stdout().strip().split("\\R");
        require(lines.length==2&&parse(lines[0]).equals(agent),"C8_AGENT_OBSERVER_IDENTITY");
        var exit=parse(lines[1]);fields(exit,Set.of("event","pid","start","exit_code"));
        require("OWNED_WAIT_AGENT_EXIT_CONFIRMED".equals(exit.path("event").asText())
                &&exit.path("pid").equals(agent.path("pid"))&&exit.path("start").equals(agent.path("start"))
                &&exit.path("exit_code").isNull(),"C8_AGENT_EXIT_UNVERIFIED");
    }
    private static void attempt(List<Throwable> errors,Runnable operation){try{operation.run();}catch(RuntimeException|Error e){errors.add(e);}}
    public void stopAndFence() {
        if(cleaned)return;
        require(!cleanupAttempted,"C8_NATIVE_CLEANUP_UNCONFIRMED");cleanupAttempted=true;
        require(owners!=null,"C8_NATIVE_CLEANUP_UNCONFIRMED");
        var errors=new ArrayList<Throwable>();
        attempt(errors,()->{port.verifyCustody(owners);ok(port.request(List.of("docker","stop","-t","15",owners.gatewayId()),Duration.ofSeconds(20)),"C8_GATEWAY_STOP_UNCONFIRMED");});
        attempt(errors,()->{var r=port.request(List.of("docker","wait",owners.gatewayId()),Duration.ofSeconds(20));ok(r,"C8_GATEWAY_WAIT_UNCONFIRMED");require("0".equals(r.stdout().strip()),"C8_GATEWAY_WAIT_UNCONFIRMED");});
        attempt(errors,()->gatewayExit(port.request(List.of("docker","inspect","--format",INSPECT_TEMPLATE,owners.gatewayId()),Duration.ofSeconds(5))));
        attempt(errors,()->{
            require(agent!=null,"C8_AGENT_OBSERVER_IDENTITY");
            port.verifyCustody(owners);
            // down can race a natural exit; only the retained observer below resolves that case.
            var r=port.request(List.of("docker","exec","-u","ubuntu",owners.rosId(),"python3","-B","/tmp/hsmibot-c8-agent-owner.py",
                    "down","--pid",Long.toString(owners.agentPid()),"--start",owners.agentStart(),"--timeout","10"),Duration.ofSeconds(12));
            if(r.exit()==0)agentExit(r);
            else require(r.exit()==2&&r.stdout().isBlank()&&"NO_VERIFIED_WAIT_AGENT_OWNER".equals(r.stderr().strip()),"C8_AGENT_STOP_UNCONFIRMED");
        });
        attempt(errors,()->agentExit(port.awaitAgentObserver(Duration.ofSeconds(12))));
        attempt(errors,()->require(port.awaitAgentLaunch(Duration.ofSeconds(5)).exit()==0,"C8_AGENT_LAUNCH_EXIT_UNVERIFIED"));
        if(!errors.isEmpty()) {
            var failure=new IllegalStateException("C8_NATIVE_CLEANUP_UNCONFIRMED");errors.forEach(failure::addSuppressed);throw failure;
        }
        cleaned=true;
    }
}
