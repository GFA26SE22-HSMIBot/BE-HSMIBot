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
        var r=h.deepCopy().put("ready",true).put("connected",true).put("brokerUri",URI).put("robotId","hsmibot").put("capability","CONDITION/WAIT:1").put("connackCode",0).put("connackAt",Instant.now().minusSeconds(1).toString()).put("at",Instant.now().toString());
        r.putArray("subscriptions").add(JSON.createObjectNode().put("topic",PREFIX+"commands").put("qos",1)).add(JSON.createObjectNode().put("topic",PREFIX+"result-acks").put("qos",1));return r;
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
}
