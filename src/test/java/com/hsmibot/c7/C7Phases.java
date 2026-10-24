package com.hsmibot.c7;

import tools.jackson.databind.JsonNode;
import java.time.*;
import static com.hsmibot.c7.C7Support.*;

/** One-way gate shared by the operator runner and its publication observer. */
final class C7Phases {
    enum Phase { RESERVED, QUEUED, STARTING, RUNNING, SUCCEEDED, CLOSING, CLOSED }
    private Phase phase=Phase.RESERVED;
    private JsonNode handoff;
    synchronized void queued(JsonNode handoff) {
        require(phase==Phase.RESERVED,"DUPLICATE_RUN_CREATION");this.handoff=handoff;phase=Phase.QUEUED;
    }
    static void readiness(JsonNode h,JsonNode r,Instant now) {
        require(r.path("ready").isBoolean()&&r.path("ready").asBoolean()&&r.path("connected").asBoolean(),"MOCK_NOT_READY");
        require(URI.equals(r.path("brokerUri").asText())&&"hsmibot".equals(r.path("robotId").asText())
                &&"CONDITION/WAIT:1".equals(r.path("capability").asText())&&h.path("sessionId").equals(r.path("sessionId")),"MOCK_SESSION_MISMATCH");
        for(String key:java.util.List.of("commandId","workflowRunId","stepRunId"))
            require(r.path(key).isIntegralNumber()&&r.path(key).canConvertToLong()&&r.path(key).asLong()>0&&r.path(key).asLong()==h.path(key).asLong(),"MOCK_SESSION_MISMATCH");
        var connected=Instant.parse(r.path("connackAt").asText());var subscribed=Instant.parse(r.path("at").asText());
        require(!connected.isBefore(Instant.parse(h.path("at").asText()))&&!subscribed.isBefore(connected)
                &&!subscribed.isAfter(now.plusSeconds(2))&&subscribed.isAfter(now.minusSeconds(10)),"MOCK_READINESS_STALE");
        require(r.path("connackCode").isIntegralNumber()&&r.path("connackCode").asInt()==0,"MOCK_CONNACK_REJECTED");
        var subs=r.path("subscriptions");require(subs.isArray()&&subs.size()==2,"MOCK_SUBACK_REQUIRED");
        var topics=new java.util.HashSet<String>();
        for(var sub:subs){require(sub.path("qos").isIntegralNumber()&&sub.path("qos").asInt()==1,"MOCK_SUBACK_REQUIRED");topics.add(sub.path("topic").asText());}
        require(topics.equals(java.util.Set.of(PREFIX+"commands",PREFIX+"result-acks")),"MOCK_SUBACK_REQUIRED");
        require(Instant.parse(h.path("expiresAt").asText()).isAfter(now.plusSeconds(10)),"COMMAND_TOO_CLOSE_TO_EXPIRY");
    }
    synchronized void start(JsonNode ready,Instant now,Runnable trigger) {
        require(phase==Phase.QUEUED,"START_PHASE_INVALID");readiness(handoff,ready,now);
        phase=Phase.STARTING;
        try{trigger.run();phase=Phase.RUNNING;}
        catch(RuntimeException|Error e){phase=Phase.CLOSING;throw e;}
    }
    synchronized void publication() {require(phase==Phase.STARTING||phase==Phase.RUNNING,"PUBLISH_BEFORE_MOCK_READINESS");}
    static JsonNode awaitReady(java.util.function.Supplier<JsonNode> poll,java.util.function.LongSupplier nanos,Runnable pause,Runnable health,long timeoutNanos) {
        long deadline=nanos.getAsLong()+timeoutNanos;
        while(true) {
            health.run();require(nanos.getAsLong()<deadline,"MOCK_READINESS_TIMEOUT");
            var value=poll.get();if(value!=null&&value.path("ready").isBoolean()&&value.path("ready").asBoolean())return value;
            pause.run();
        }
    }
    synchronized void succeeded(){require(phase==Phase.RUNNING,"SUCCESS_PHASE_INVALID");phase=Phase.SUCCEEDED;}
    synchronized void close(Runnable cancel) {
        if(phase==Phase.CLOSED)return;
        // Cancellation must commit before we consider cleanup complete; retry if it failed.
        if(phase!=Phase.SUCCEEDED){phase=Phase.CLOSING;cancel.run();}phase=Phase.CLOSED;
    }
}
