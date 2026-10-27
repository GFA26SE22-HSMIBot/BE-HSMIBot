package com.hsmibot.c7;

import tools.jackson.databind.JsonNode;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.*;
import java.util.*;
import java.util.function.LongSupplier;
import static com.hsmibot.c7.C7Support.*;
import static com.hsmibot.c7.C8NativeRobotSide.*;

/** Binding to Robot 2cb1026. No MQTT transport or second native cleanup owner. Test scope only. */
final class C8BoundedLauncher implements C8Session.RobotSide {
    static final String OWNED_READY="C8_OWNED_READY; coordinate the sole Backend command; request-stop only stops, never attests success";
    static final String NAMESPACE=C8ObservationCoordinator.NAMESPACE;
    record Launch(String ros,String gateway,String evidence,String stateDirectory) {
        Launch {
            require(ros.matches("[0-9a-f]{64}")&&gateway.matches("[0-9a-f]{64}")&&!ros.equals(gateway),"C8_FULL_CONTAINER_IDS_REQUIRED");
            for(String p:List.of(evidence,stateDirectory))require(Path.of(p).isAbsolute()&&Path.of(p).normalize().toString().equals(p),"C8_ABSOLUTE_OWNED_PATH_REQUIRED");
            require(!evidence.equals(stateDirectory),"C8_EVIDENCE_IS_JOURNAL");
        }
    }
    /** Internal owned-channel capture metadata; never a proposed Robot JSON wrapper/clock conversion. */
    record Capture(boolean alive,String stdout,String before,String agent,String owners,String ready,Instant capturedAt) {}
    record Reply(int exit,String stdout) {}
    record Completion(int launcherExit,String run,int inspectionExit,int collectorExit,String collector) {}
    /** Pure path configuration on the collector's host; complete must verify owned copies within its bound. */
    record CollectionPaths(String evidence,String command,String result,String ack,String journalInspection) {
        CollectionPaths {
            var paths=List.of(evidence,command,result,ack,journalInspection);
            require(new HashSet<>(paths).size()==5,"C8_COLLECTOR_PATH_COLLISION");
            for(String p:paths)require(Path.of(p).isAbsolute()&&Path.of(p).normalize().toString().equals(p),"C8_COLLECTOR_ABSOLUTE_PATH_REQUIRED");
        }
    }
    interface Channel {
        default boolean manualEvidence(){return false;}
        default void verifySourceContract(){throw blocked();}
        default void verifyCustody(Launch launch){throw blocked();}
        default void start(List<String> argv,Duration bound){throw blocked();}
        default Capture capture(Duration bound){throw blocked();}
        default Reply ready(List<String> argv,Duration bound){throw blocked();}
        default void stop(String ownedDirectory,byte[] bytes,Duration bound){throw blocked();}
        default Reply awaitStopped(Duration bound){throw blocked();}
        // Must retain the original Robot artifacts and verify raw Backend bytes/private ownership.
        // Default channel is inert; the operational C8SshChannel transfers only actual payloads.
        default CollectionPaths collectionPaths(Launch launch,C8PayloadExports exports){throw blocked();}
        default Completion complete(List<String> inspection,List<String> collect,Duration cleanup,Duration inspectionAndCollect){throw blocked();}
    }
    static IllegalStateException blocked(){return new IllegalStateException("C8_LIVE_OPERATIONS_BLOCKED");}
    private final Launch launch;
    private final Channel channel;
    private final C8PayloadExports exports;
    private final Clock clock;
    private final LongSupplier nanos;
    private JsonNode handoff,before,agent,owners,ready,current;
    private Instant localStarted,reportAt;
    private long deadline,startupDeadline;
    private boolean begun,startAttempted,gatewayStage,failed,stopAttempted,stopped,accepted,pending;
    private IllegalStateException stopFailure;
    private Reply terminal;
    C8BoundedLauncher(Launch launch,Channel channel,C8PayloadExports exports,Clock clock,LongSupplier nanos) {
        this.launch=launch;this.channel=channel;this.exports=exports;this.clock=clock;this.nanos=nanos;
    }
    public void requireVerifiedContract(){channel.verifySourceContract();}
    static void fields(JsonNode n,Set<String> keys){require(n.isObject()&&n.propertyNames().equals(keys),"C8_LAUNCHER_FIELDS");}
    static void truth(JsonNode n,String key,boolean expected){require(n.path(key).isBoolean()&&n.path(key).asBoolean()==expected,"C8_LAUNCHER_READINESS");}
    private void same(JsonNode a,JsonNode b,String code){require(a.equals(b),code);}
    private void addIds(List<String> args){for(String key:List.of("commandId","workflowRunId","stepRunId"))args.add(Long.toString(integer(handoff.path(key))));}
    List<String> launchCommand() {
        var args=new ArrayList<>(List.of("python3","-B","ops/mqtt/c8_run.py","run","--live-approved","--ros-container",launch.ros(),
                "--gateway-container",launch.gateway(),"--ids"));addIds(args);args.addAll(List.of("--evidence-dir",launch.evidence()));return List.copyOf(args);
    }
    List<String> readyCommand() {
        var args=new ArrayList<>(List.of("docker","exec","-u","10001",launch.gateway(),"python3","-B","/usr/local/bin/c8-observe.py","ready",
                "--directory","/tmp/c8-observation","--ids"));addIds(args);args.addAll(List.of("--instance",ready.path("instance").asText()));return List.copyOf(args);
    }
    public void begin(JsonNode h) {
        require(!begun,"C8_LAUNCHER_ALREADY_USED");C8Session.validateCommand(h);handoff=h.deepCopy();
        // Anchor BEFORE the owned invocation: conservative relative to Pi's later _execute start.
        // Both elapsed comparisons below use only this Backend's monotonic clock.
        begun=true;localStarted=clock.instant();deadline=nanos.getAsLong()+Duration.ofSeconds(60).toNanos();
        startupDeadline=nanos.getAsLong()+Duration.ofSeconds(10).toNanos();
        channel.verifyCustody(launch);startAttempted=true;channel.start(launchCommand(),Duration.ofSeconds(10));
        observationActive();
    }
    public long observationDeadlineNanos(){return begun?deadline:Long.MAX_VALUE;}
    public void observationActive(){require(begun&&!failed&&!stopAttempted&&nanos.getAsLong()<deadline,"C8_LAUNCHER_OBSERVATION_DEADLINE");}
    private Capture capture() {
        observationActive();channel.verifyCustody(launch);var c=channel.capture(Duration.ofSeconds(1));observationActive();
        require(c!=null&&c.alive(),"C8_LAUNCHER_LOST");
        require(c.capturedAt()!=null&&!c.capturedAt().isBefore(localStarted)&&!c.capturedAt().isAfter(clock.instant())
                &&c.capturedAt().isAfter(clock.instant().minusSeconds(2)),"C8_LAUNCHER_CAPTURE_STALE");return c;
    }
    private void identities(Capture c) {
        var b=parse(c.before());fields(b,Set.of("ros","gateway","ids"));
        var idHolder=JSON.createObjectNode().set("expected_command_ids",b.path("ids"));ids(idHolder,handoff);
        var ros=b.path("ros");var gateway=b.path("gateway");
        require(launch.ros().equals(ros.path("id").asText())&&"/gfa26se22-hsmibot-ros".equals(ros.path("name").asText()),"C8_LAUNCHER_ROS_OWNER");truth(ros,"running",true);
        require(launch.gateway().equals(gateway.path("id").asText())&&"/hsmibot-c8-mqtt-gateway".equals(gateway.path("name").asText())
                &&Set.of("created","exited").contains(gateway.path("status").asText())&&"no".equals(gateway.path("restart_policy").asText())
                &&gateway.path("restart_count").isIntegralNumber()&&gateway.path("restart_count").canConvertToLong()&&gateway.path("restart_count").asLong()==0,"C8_LAUNCHER_GATEWAY_OWNER");truth(gateway,"running",false);
        var a=parse(c.agent());fields(a,Set.of("event","pid","start"));
        require("OWNED_WAIT_AGENT_LAUNCHED".equals(a.path("event").asText())&&integer(a.path("pid"))>1
                &&a.path("start").isTextual()&&a.path("start").asText().matches("[0-9]+"),"C8_LAUNCHER_AGENT_OWNER");
        var o=parse(c.owners());fields(o,Set.of("agent","ros_container","ros_started_at","gateway_container","gateway_started_at"));
        require(a.equals(o.path("agent"))&&launch.ros().equals(o.path("ros_container").asText())
                &&ros.path("started_at").equals(o.path("ros_started_at"))&&launch.gateway().equals(o.path("gateway_container").asText())
                &&o.path("gateway_started_at").isTextual()&&!o.path("gateway_started_at").equals(gateway.path("started_at")),"C8_LAUNCHER_OWNER_CHANGED");
        Instant.parse(o.path("gateway_started_at").asText());
        if(before!=null){same(before,b,"C8_LAUNCHER_OWNER_CHANGED");same(agent,a,"C8_LAUNCHER_OWNER_CHANGED");same(owners,o,"C8_LAUNCHER_OWNER_CHANGED");}
        before=b.deepCopy();agent=a.deepCopy();owners=o.deepCopy();
    }
    private void snapshot(JsonNode r) {
        fields(r,C8ObservationCoordinator.SNAPSHOT_FIELDS);ids(r,handoff);
        require("running".equals(r.path("lifecycle").asText())&&r.path("instance").isTextual()&&r.path("instance").asText().matches("[0-9a-f]{32}")
                &&integer(r.path("pid"))<=Integer.MAX_VALUE&&r.path("start").isTextual()&&r.path("start").asText().matches("[0-9]+"),"C8_LAUNCHER_SNAPSHOT_IDENTITY");
        for(String key:List.of("mqtt_connected","ros_wait_graph_ready","authority_valid","clock_consistent"))truth(r,key,true);
        truth(r,"full_ready",false);truth(r,"minimal_ready",false);integer(r.path("mqtt_epoch"));
        require(r.path("diagnostics").isObject(),"C8_LAUNCHER_DIAGNOSTICS");
        for(var entry:r.path("diagnostics").properties())require(entry.getValue().isIntegralNumber()&&entry.getValue().canConvertToLong()&&entry.getValue().asLong()==0,"C8_LAUNCHER_DIAGNOSTICS");
        var m=r.path("observed_monotonic");require(m.isNumber()&&Double.isFinite(m.asDouble())&&m.asDouble()>=0,"C8_LAUNCHER_MONOTONIC");
    }
    private boolean refresh(boolean startup) {
        var c=capture();
        if(startup) {
            require(nanos.getAsLong()<startupDeadline,"C8_LAUNCHER_STARTUP_TIMEOUT");
            if(!gatewayStage&&c.owners()!=null) {gatewayStage=true;startupDeadline=Math.min(deadline,nanos.getAsLong()+Duration.ofSeconds(10).toNanos());}
        }
        long signals=c.stdout()==null?0:c.stdout().lines().filter(OWNED_READY::equals).count();
        require(signals<=1,"C8_LAUNCHER_AMBIGUOUS_READY");
        if(signals==0){require(startup,"C8_LAUNCHER_READY_LOST");return false;}
        identities(c);var r=parse(c.ready());snapshot(r);
        if(ready==null)ready=r.deepCopy();else same(ready,r,"C8_LAUNCHER_READY_CHANGED");
        // Robot 374e2df8 bounds this same observer at 3s; retain the existing total/startup deadlines.
        var inspection=channel.ready(readyCommand(),Duration.ofSeconds(3));observationActive();
        if(startup)require(nanos.getAsLong()<startupDeadline,"C8_LAUNCHER_STARTUP_TIMEOUT");
        require(inspection.exit()==0,"C8_LAUNCHER_FRESHNESS_UNVERIFIED");var fresh=parse(inspection.stdout());snapshot(fresh);
        for(String key:List.of("instance","pid","start","expected_command_ids","mqtt_epoch"))same(ready.path(key),fresh.path(key),"C8_LAUNCHER_SNAPSHOT_CHANGED");
        if(current==null) {
            // Exact same Pi snapshot independently passes native <=7s freshness inspection.
            // Never subtract a Pi monotonic value from a Mac timestamp.
            same(ready,fresh,"C8_LAUNCHER_INITIAL_READY_STALE");current=fresh.deepCopy();reportAt=clock.instant();
        } else {
            int order=fresh.path("observed_monotonic").decimalValue().compareTo(current.path("observed_monotonic").decimalValue());
            require(order>=0,"C8_LAUNCHER_SNAPSHOT_REPLAY");
            if(order==0)same(current,fresh,"C8_LAUNCHER_SNAPSHOT_REPLAY");
            else {current=fresh.deepCopy();reportAt=clock.instant();}
        }
        require(reportAt.isAfter(clock.instant().minusSeconds(6)),"C8_LAUNCHER_SNAPSHOT_STALE");return true;
    }
    public C8Session.Permit poll(JsonNode h) {
        try {require(handoff!=null&&handoff.equals(h),"C8_NATIVE_SCOPE_MISMATCH");
            if(!refresh(true))return null;
            return new C8Session.Permit(h.deepCopy(),reportAt,localStarted.plusSeconds(60),owners.toString());
        }catch(RuntimeException e){failed=true;throw e;}
    }
    public void healthy(C8Session.Permit permit) {
        try {require(handoff.equals(permit.handoff()),"C8_NATIVE_SCOPE_MISMATCH");refresh(false);}
        catch(RuntimeException e){failed=true;throw e;}
    }
    public boolean exchangeReady(JsonNode h){observationActive();require(handoff.equals(h),"C8_NATIVE_SCOPE_MISMATCH");return exports.complete();}
    public boolean acceptancePending(){return pending;}
    public boolean resultAckPersisted(JsonNode h){
        require(handoff!=null&&h!=null,"C8_NATIVE_SCOPE_MISMATCH");C8Session.validateCommand(h);
        // Production IDs are LongNodes; reading the same JSON file may yield IntNodes.
        // Compare the complete canonical JSON, preserving integer/value/field checks.
        require(sorted(handoff).toString().equals(sorted(h).toString()),"C8_NATIVE_SCOPE_MISMATCH");return accepted;
    }
    public synchronized void stopAndFence() {
        if(!startAttempted)return;
        if(stopped)return;
        if(stopFailure!=null)throw stopFailure;
        require(!stopAttempted,"C8_LAUNCHER_STOP_UNCONFIRMED");stopAttempted=true;
        // Mark attempted BEFORE writing. Never retry a lost/ambiguous response; never signal containers.
        Throwable primary=null;
        try {channel.verifyCustody(launch);}
        catch(RuntimeException|Error e){primary=new IllegalStateException("C8_STOP_CUSTODY_FAILED",e);}
        if(primary==null)try {channel.stop(launch.evidence(),new byte[]{'S','T','O','P','\n'},Duration.ofSeconds(1));}
        catch(RuntimeException|Error e){primary=new IllegalStateException("C8_STOP_REQUEST_FAILED",e);}
        try {terminal=channel.awaitStopped(Duration.ofSeconds(70));require(terminal.exit()==0,"C8_LAUNCHER_EXIT_UNCONFIRMED");}
        catch(RuntimeException|Error e){var wait=new IllegalStateException("C8_STOP_AWAIT_FAILED",e);if(primary==null)primary=wait;else primary.addSuppressed(wait);}
        if(primary!=null){stopFailure=new IllegalStateException("C8_LAUNCHER_STOP_UNCONFIRMED",primary);throw stopFailure;}
        stopped=true;
    }
    public void acceptAfterStop(JsonNode h) {
        require(!failed&&handoff.equals(h)&&exports.complete(),"C8_LAUNCHER_INCOMPLETE_EXCHANGE");
        stopAndFence();
        var paths=channel.collectionPaths(launch,exports);
        var inspection=new ArrayList<>(List.of("python3","-B","ops/mqtt/c8_observe.py","acked","--directory",launch.stateDirectory(),"--namespace",NAMESPACE,"--ids"));addIds(inspection);
        var collect=List.of("python3","-B","ops/mqtt/c8_run.py","collect","--evidence-dir",paths.evidence(),
                "--backend-command",paths.command(),"--backend-result",paths.result(),"--backend-ack",paths.ack(),
                "--journal-inspection",paths.journalInspection());
        // Native cleanup is outside _execute's 60-second observation loop (<=67s of explicit waits).
        // Real channel transfers payloads; local operator inspection is required before final acceptance.
        var result=channel.complete(List.copyOf(inspection),collect,Duration.ofSeconds(70),Duration.ofSeconds(10));
        require(result.launcherExit()==0&&parse(terminal.stdout()).equals(parse(result.run())),"C8_LAUNCHER_COLLECTION_FAILED");
        var run=parse(result.run());fields(run,Set.of("ids","ros_container","gateway_container","gateway_started_at","agent","gateway_instance","primary_failure","cleanup_failures","execution_success_verified"));
        ids(JSON.createObjectNode().set("expected_command_ids",run.path("ids")),h);
        require(launch.ros().equals(run.path("ros_container").asText())&&launch.gateway().equals(run.path("gateway_container").asText())
                &&owners.path("gateway_started_at").equals(run.path("gateway_started_at"))&&agent.equals(run.path("agent"))
                &&ready.path("instance").equals(run.path("gateway_instance"))&&run.path("primary_failure").isNull()
                &&run.path("cleanup_failures").isArray()&&run.path("cleanup_failures").isEmpty(),"C8_LAUNCHER_RUN_FAILED");truth(run,"execution_success_verified",false);
        if(channel.manualEvidence()) {
            require(result.inspectionExit()==-1&&result.collectorExit()==-1&&result.collector()==null,"C8_MANUAL_EVIDENCE_AMBIGUOUS");
            pending=true;return;
        }
        require(result.inspectionExit()==0&&result.collectorExit()==0,"C8_LAUNCHER_COLLECTION_FAILED");
        var evidence=parse(result.collector());fields(evidence,Set.of("event","ids","robot_evidence_complete","backend_database_success_verified","c8_live_go"));
        ids(JSON.createObjectNode().set("expected_command_ids",evidence.path("ids")),h);
        require("C8_ROBOT_EVIDENCE_CORRELATED".equals(evidence.path("event").asText()),"C8_LAUNCHER_COLLECTION_FAILED");
        truth(evidence,"robot_evidence_complete",true);truth(evidence,"backend_database_success_verified",false);truth(evidence,"c8_live_go",false);accepted=true;
    }
    /** Concrete local STOP primitive for an authorized owned-directory channel; never called by default. */
    static void writeStop(Path directory) throws Exception {
        require(directory.isAbsolute()&&!Files.isSymbolicLink(directory)&&directory.toRealPath().equals(directory)
                &&Files.getPosixFilePermissions(directory).equals(PosixFilePermissions.fromString("rwx------")),"C8_LAUNCHER_STOP_PATH");
        try(var out=Files.newByteChannel(directory.resolve("request-stop"),Set.of(StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE),
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))) {
            out.write(java.nio.ByteBuffer.wrap(new byte[]{'S','T','O','P','\n'}));
        }
    }
}
