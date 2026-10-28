package com.hsmibot.c7;

import tools.jackson.databind.JsonNode;
import java.time.*;
import java.util.function.*;
import static com.hsmibot.c7.C7Support.*;

/** C8 orchestration only; never a transport or a robot evidence adapter. */
final class C8Session {
    /** Internal verified facts, NOT a proposed Gateway JSON/readiness format.
     * A real binding must verify native ownership, ROS identity, subscriptions and WAIT-only safety.
     */
    record Permit(JsonNode handoff, Instant observedAt, Instant validUntil, String owner) {}
    interface RobotSide {
        void requireVerifiedContract();
        default void begin(JsonNode handoff) {}
        default long observationDeadlineNanos(){return Long.MAX_VALUE;}
        default void observationActive() {}
        Permit poll(JsonNode committedHandoff);
        void healthy(Permit permit);
        boolean resultAckPersisted(JsonNode handoff);
        default boolean exchangeReady(JsonNode handoff){return resultAckPersisted(handoff);}
        default boolean acceptancePending(){return false;}
        default void acceptAfterStop(JsonNode handoff) {}
        void stopAndFence();
    }
    interface Backend {
        JsonNode createQueued();
        void assertQueued();
        void start();
        void healthy();
        boolean committed();
        default void verifyTerminal() {}
        void cancelAndFence();
    }
    enum Phase { NEW, QUEUED, STARTING, RUNNING, EVIDENCE_PENDING, SUCCEEDED, CLOSING, CLOSED }
    private Phase phase=Phase.NEW;
    private JsonNode handoff;
    private Permit permit;
    private boolean prepared, published, consumed, dispatchClosed;
    private Runnable observationFence=()->{};
    private Runnable authorizationFence=()->{};
    synchronized void authorizationFence(Runnable fence){require(phase==Phase.NEW&&!consumed,"C8_AUTHORIZATION_ALREADY_BOUND");authorizationFence=java.util.Objects.requireNonNull(fence);}
    private final Clock clock;
    C8Session(Clock clock) { this.clock=clock; }
    synchronized void queued(JsonNode value) {
        require(phase==Phase.NEW,"C8_ATTEMPT_ALREADY_USED");
        validateCommand(value);handoff=value.deepCopy();phase=Phase.QUEUED;
    }
    static void validateCommand(JsonNode h) {
        var n=h.path("command");
        require(n.isObject()&&n.propertyNames().equals(java.util.Set.of("schemaVersion","type","robotId","commandId","workflowRunId","stepRunId","stepType","action","input","expiresAt")),"C8_COMMAND_FIELDS");
        require(n.path("schemaVersion").isIntegralNumber()&&n.path("schemaVersion").canConvertToInt()&&n.path("schemaVersion").asInt()==1
                &&"COMMAND".equals(n.path("type").asText())&&"hsmibot".equals(n.path("robotId").asText())
                &&"hsmibot".equals(h.path("robotId").asText())&&URI.equals(h.path("brokerUri").asText()),"C8_COMMAND_IDENTITY");
        for(String key:java.util.List.of("commandId","workflowRunId","stepRunId"))
            require(n.path(key).isIntegralNumber()&&n.path(key).canConvertToLong()&&n.path(key).asLong()>0
                    &&h.path(key).isIntegralNumber()&&h.path(key).canConvertToLong()&&n.path(key).asLong()==h.path(key).asLong(),"C8_COMMAND_IDENTITY");
        require("CONDITION".equals(n.path("stepType").asText())&&"WAIT".equals(n.path("action").asText())
                &&n.path("input").isObject()&&n.path("input").size()==1&&n.path("input").path("duration_seconds").isIntegralNumber()
                &&n.path("input").path("duration_seconds").canConvertToInt()&&n.path("input").path("duration_seconds").asInt()==1,"C8_WAIT_ONLY");
        require(n.path("expiresAt").equals(h.path("expiresAt")),"C8_EXPIRY_MISMATCH");
        Instant.parse(h.path("at").asText());Instant.parse(h.path("expiresAt").asText());
        require(!h.path("sessionId").asText().isBlank(),"C8_SESSION_REQUIRED");
    }
    synchronized void start(Permit p,Runnable trigger) {
        require(phase==Phase.QUEUED,"C8_START_PHASE");
        verify(p);permit=p;phase=Phase.STARTING;
        try { trigger.run();phase=Phase.RUNNING; }
        catch(RuntimeException|Error e) { phase=Phase.CLOSING;throw e; }
    }
    private void verify(Permit p) {
        Instant now=clock.instant();
        require(p!=null&&p.handoff()!=null&&p.handoff().equals(handoff),"C8_READINESS_SCOPE");
        require(p.owner()!=null&&!p.owner().isBlank(),"C8_OWNER_REQUIRED");
        require(!p.observedAt().isBefore(Instant.parse(handoff.path("at").asText()))&&!p.observedAt().isAfter(now)
                &&p.observedAt().isAfter(now.minusSeconds(2)),"C8_READINESS_STALE");
        require(p.validUntil().isAfter(now.plusSeconds(10))&&p.validUntil().isBefore(now.plusSeconds(121))
                &&Instant.parse(handoff.path("expiresAt").asText()).isAfter(now.plusSeconds(10)),"C8_READINESS_EXPIRY");
    }
    synchronized void active() {
        authorizationFence.run();
        observationFence.run();
        require(phase==Phase.STARTING||phase==Phase.RUNNING,"C8_NOT_RUNNING");
        Instant now=clock.instant();
        require(now.isBefore(permit.validUntil().minusSeconds(2))
                &&now.isBefore(Instant.parse(handoff.path("expiresAt").asText()).minusSeconds(2)),"C8_DEADLINE");
    }
    /** One production prepare transaction maximum, including ambiguous commit/publish failures. */
    synchronized boolean prepare(long id,boolean connected) {
        if(dispatchClosed)return false;
        if(!connected||phase==Phase.QUEUED||phase==Phase.NEW||phase==Phase.CLOSED||phase==Phase.CLOSING||phase==Phase.SUCCEEDED)return false;
        active();require(id==handoff.path("commandId").asLong(),"C8_COMMAND_SCOPE");
        if(prepared)return false;prepared=true;return true;
    }
    synchronized void publication(String payload) {
        require(!dispatchClosed,"C8_DISPATCH_CLOSED");
        active();require(prepared&&!published,"C8_NO_BLIND_RETRY");
        require(JSON.readTree(payload).equals(handoff.path("command")),"C8_COMMAND_CHANGED");published=true;
    }
    synchronized void inbound(JsonNode n) {
        active();require(published,"C8_INBOUND_BEFORE_PUBLICATION");
        require(n.path("robotId").equals(handoff.path("robotId")),"C8_INBOUND_SCOPE");
        for(String key:java.util.List.of("commandId","workflowRunId","stepRunId"))
            require(n.path(key).isIntegralNumber()&&n.path(key).canConvertToLong()&&n.path(key).asLong()==handoff.path(key).asLong(),"C8_INBOUND_SCOPE");
    }
    synchronized void close(Runnable cancel) {
        if(phase==Phase.CLOSED)return;
        if(phase!=Phase.SUCCEEDED&&phase!=Phase.EVIDENCE_PENDING){phase=Phase.CLOSING;cancel.run();}
        phase=Phase.CLOSED;
    }
    void run(Backend backend,RobotSide robot,LongSupplier nanos,Runnable pause) {
        // Missing contract must fail BEFORE fixtures, database writes, connections or handoff files.
        robot.requireVerifiedContract();
        synchronized(this){require(!consumed&&phase==Phase.NEW,"C8_ATTEMPT_ALREADY_USED");consumed=true;}
        boolean scoped=false;
        Throwable primary=null;
        try {
            scoped=true;queued(backend.createQueued());
            robot.begin(handoff.deepCopy());observationFence=robot::observationActive;
            long deadline=Math.min(nanos.getAsLong()+Duration.ofSeconds(30).toNanos(),robot.observationDeadlineNanos());
            Permit ready=null;
            while(ready==null) {
                backend.healthy();require(nanos.getAsLong()<deadline,"C8_READINESS_TIMEOUT");
                ready=robot.poll(handoff.deepCopy());if(ready==null)pause.run();
            }
            backend.assertQueued();robot.healthy(ready);start(ready,backend::start);
            deadline=Math.min(nanos.getAsLong()+Duration.ofSeconds(20).toNanos(),robot.observationDeadlineNanos());
            while(true) {
                active();backend.healthy();robot.healthy(ready);
                require(nanos.getAsLong()<deadline,"C8_RESULT_TIMEOUT");
                if(backend.committed()) {
                    // Stop command publication before post-stop Robot inspection. Never reopen/retry.
                    synchronized(this){dispatchClosed=true;}
                    if(robot.exchangeReady(handoff.deepCopy())) {
                        active();require(nanos.getAsLong()<deadline,"C8_RESULT_TIMEOUT");break;
                    }
                }
                pause.run();
            }
            // The launcher bounds cleanup separately, after the observation window. No more dispatch.
            backend.verifyTerminal();active();require(nanos.getAsLong()<deadline,"C8_RESULT_TIMEOUT");
            robot.acceptAfterStop(handoff.deepCopy());
            synchronized(this){phase=robot.acceptancePending()?Phase.EVIDENCE_PENDING:Phase.SUCCEEDED;}
        } catch(RuntimeException|Error e) {
            primary=e;throw e;
        } finally {
            // Each branch executes even when the other cleanup fails. Never automatically restart.
            Throwable cleanup=null;
            try {if(scoped)close(backend::cancelAndFence);}catch(RuntimeException|Error e){cleanup=e;}
            try {robot.stopAndFence();}catch(RuntimeException|Error e){if(cleanup==null)cleanup=e;else cleanup.addSuppressed(e);}
            if(cleanup!=null) {
                if(primary!=null){if(primary!=cleanup)primary.addSuppressed(cleanup);}
                else if(cleanup instanceof Error error)throw error;
                else throw (RuntimeException)cleanup;
            }
        }
    }
}
