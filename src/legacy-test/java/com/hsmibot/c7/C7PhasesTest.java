package com.hsmibot.c7;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.node.ObjectNode;
import java.time.*;
import java.util.concurrent.atomic.AtomicInteger;
import static com.hsmibot.c7.C7Support.*;
import static org.assertj.core.api.Assertions.*;

class C7PhasesTest {
    static ObjectNode handoff(){return JSON.createObjectNode().put("sessionId","a-test-session").put("at",Instant.now().minusSeconds(2).toString()).put("expiresAt",Instant.now().plusSeconds(120).toString()).put("commandId",1L).put("workflowRunId",2L).put("stepRunId",3L);}
    static ObjectNode ready(ObjectNode h){
        var r=h.deepCopy().put("ready",true).put("connected",true).put("brokerUri",URI).put("robotId","hsmibot").put("capability","CONDITION/WAIT:1").put("connackCode",0).put("connackAt",h.path("at").asText()).put("sessionStartedAt",h.path("at").asText()).put("at",Instant.now().toString()).put("connection_epoch",1);
        r.putArray("subscriptions").add(JSON.createObjectNode().put("topic",PREFIX+"commands").put("qos",1)).add(JSON.createObjectNode().put("topic",PREFIX+"result-acks").put("qos",1));
        var nativeEvent=JSON.createObjectNode().put("event","SUBSCRIPTIONS_READY").put("at",r.path("at").asText()).put("broker","hsmibot.tailefcec3.ts.net").put("port",8883).put("robotId","hsmibot").put("commandId",h.path("commandId").asLong()).put("workflowRunId",h.path("workflowRunId").asLong()).put("stepRunId",h.path("stepRunId").asLong()).put("connection_epoch",1).put("qos",1);
        nativeEvent.putArray("subscriptions").add(PREFIX+"commands").add(PREFIX+"result-acks");r.set("sourceEvent",nativeEvent);return r;
    }
    @Test void publicationRequiresQueuedRunAndBothSuccessfulSubacksBeforeOneStart(){
        var p=new C7Phases();var h=handoff();var called=new AtomicInteger();
        assertThatThrownBy(p::publication).hasMessage("PUBLISH_BEFORE_MOCK_READINESS");p.queued(h);
        assertThatThrownBy(()->p.start(h,Instant.now(),called::incrementAndGet)).hasMessage("MOCK_NOT_READY");
        var r=ready(h);
        ((ObjectNode)r.withArray("subscriptions").get(0)).put("qos",128);
        assertThatThrownBy(()->p.start(r,Instant.now(),called::incrementAndGet)).hasMessage("MOCK_SUBACK_REQUIRED");
        assertThat(called.get()).isZero();assertThatThrownBy(p::publication).hasMessage("PUBLISH_BEFORE_MOCK_READINESS");
        p.start(ready(h),Instant.now(),called::incrementAndGet);p.publication();
        assertThatThrownBy(()->p.start(ready(h),Instant.now(),called::incrementAndGet)).hasMessage("START_PHASE_INVALID");assertThat(called.get()).isEqualTo(1);
    }
    @Test void staleFutureMismatchedReadinessOrExpiringCommandCannotTrigger(){
        var h=handoff();
        for(String key:java.util.List.of("sessionId","commandId","workflowRunId","stepRunId")){
            var p=new C7Phases();p.queued(h);var r=ready(h);if(key.equals("sessionId"))r.put(key,"other");else r.put(key,999);
            assertThatThrownBy(()->p.start(r,Instant.now(),()->fail("must not start"))).hasMessage("MOCK_SESSION_MISMATCH");
        }
        var p=new C7Phases();p.queued(h);assertThatThrownBy(()->p.start(ready(h),Instant.now().plusSeconds(20),()->fail("must not start"))).hasMessage("MOCK_READINESS_STALE");
        h.put("expiresAt",Instant.now().plusSeconds(1).toString());
        assertThatThrownBy(()->p.start(ready(h),Instant.now(),()->fail("must not start"))).hasMessage("COMMAND_TOO_CLOSE_TO_EXPIRY");
    }
    @Test void timeoutAndAmbiguousStartCancelOnceAndFenceLaterPublications(){
        var p=new C7Phases();var h=handoff();p.queued(h);var cancels=new AtomicInteger();
        assertThatThrownBy(()->p.start(ready(h),Instant.now(),()->{throw new IllegalStateException("ambiguous");})).hasMessage("ambiguous");
        assertThatThrownBy(p::publication).hasMessage("PUBLISH_BEFORE_MOCK_READINESS");
        p.close(cancels::incrementAndGet);p.close(cancels::incrementAndGet);assertThat(cancels.get()).isEqualTo(1);
        assertThatThrownBy(p::publication).hasMessage("PUBLISH_BEFORE_MOCK_READINESS");
        assertThatThrownBy(()->p.start(ready(h),Instant.now(),()->fail("must not start"))).hasMessage("START_PHASE_INVALID");
    }
    @Test void failedCleanupCanBeRetriedAndSuccessIsPreserved(){
        var p=new C7Phases();p.queued(handoff());assertThatThrownBy(()->p.close(()->{throw new IllegalStateException("db unavailable");})).hasMessage("db unavailable");
        var count=new AtomicInteger();p.close(count::incrementAndGet);assertThat(count.get()).isEqualTo(1);
        var success=new C7Phases();var h=handoff();success.queued(h);success.start(ready(h),Instant.now(),()->{});success.succeeded();success.close(()->fail("do not cancel success"));
    }
    @Test void actualWaiterTimesOutOnMissingOrDisconnectedMockWithoutStarting(){
        var clock=new java.util.concurrent.atomic.AtomicLong();var p=new C7Phases();p.queued(handoff());
        assertThatThrownBy(()->C7Phases.awaitReady(()->JSON.createObjectNode().put("ready",false),clock::get,()->clock.addAndGet(100),()->{},250)).hasMessage("MOCK_READINESS_TIMEOUT");
        var canceled=new AtomicInteger();p.close(canceled::incrementAndGet);assertThat(canceled.get()).isEqualTo(1);
        assertThatThrownBy(p::publication).hasMessage("PUBLISH_BEFORE_MOCK_READINESS");
    }
    static class Wire implements com.hsmibot.workflow.mqtt.MqttWire {
        int sent;public boolean ready(){return true;}public void publish(String topic,String payload,long expiry){sent++;}
    }
    @Test void observerFencesTheActualOutboxWireUntilReadinessPasses(){
        var observer=new C7Backend.Probe(null);var original=new Wire();
        var wire=(com.hsmibot.workflow.mqtt.MqttWire)observer.postProcessAfterInitialization(original,"wire");
        assertThatThrownBy(()->wire.publish(PREFIX+"commands","{}",10)).hasMessage("PUBLISH_BEFORE_MOCK_READINESS");
        var h=handoff();observer.phases.queued(h);observer.phases.start(ready(h),Instant.now(),()->{});
        wire.publish(PREFIX+"commands","{}",10);assertThat(original.sent).isEqualTo(1);
        assertThatThrownBy(()->observer.phases.close(()->{throw new IllegalStateException("db unavailable");})).hasMessage("db unavailable");
        assertThatThrownBy(()->wire.publish(PREFIX+"commands","{}",10)).hasMessage("PUBLISH_BEFORE_MOCK_READINESS");
    }
    @Test void exactRobot4caef9cEventIsAcceptedAndClaimOrBadBindingNeverAuthorizes() throws Exception {
        var source=(ObjectNode)JSON.readTree(java.nio.file.Files.readString(java.nio.file.Path.of("scripts/tests/fixtures/subscriptions-ready-4caef9c.json")));
        var at=Instant.parse(source.path("at").asText());
        var h=handoff().put("at",at.minusSeconds(1).toString()).put("expiresAt",at.plusSeconds(120).toString());
        for(String key:java.util.List.of("commandId","workflowRunId","stepRunId"))h.put(key,source.path(key).asLong());
        var r=ready(h).put("at",source.path("at").asText());r.set("sourceEvent",source);
        C7Phases.readiness(h,r,at.plusMillis(1));
        for(String key:java.util.List.of("commandId","workflowRunId","stepRunId","qos","connection_epoch")){
            var bad=r.deepCopy();((ObjectNode)bad.path("sourceEvent")).put(key,0);
            assertThatThrownBy(()->C7Phases.readiness(h,bad,at.plusMillis(1))).isInstanceOf(IllegalStateException.class);
        }
        var claim=r.deepCopy();((ObjectNode)claim.path("sourceEvent")).put("event","SESSION_CLAIMED");
        assertThatThrownBy(()->C7Phases.readiness(h,claim,at.plusMillis(1))).hasMessage("MOCK_NATIVE_READINESS_REQUIRED");
        r.put("sessionStartedAt",at.minusSeconds(51).toString()).put("connackAt",at.minusSeconds(50).toString());h.put("at",at.minusSeconds(52).toString());
        assertThatThrownBy(()->C7Phases.readiness(h,r,at.plusMillis(1))).hasMessage("MOCK_SESSION_TOO_CLOSE_TO_TIMEOUT");
    }
    @Test void delayedOutboxCannotPublishBeyondTheBoundedMockSession(){
        var h=handoff();var r=ready(h);var p=new C7Phases();p.queued(h);p.start(r,Instant.now(),()->{});
        p.publication();
        assertThatThrownBy(()->p.publication(Instant.parse(r.path("sessionStartedAt").asText()).plusSeconds(59))).hasMessage("MOCK_PUBLICATION_DEADLINE");
        assertThatThrownBy(p::publication).hasMessage("PUBLISH_BEFORE_MOCK_READINESS");
        var canceled=new AtomicInteger();p.close(canceled::incrementAndGet);assertThat(canceled.get()).isEqualTo(1);
    }
}
