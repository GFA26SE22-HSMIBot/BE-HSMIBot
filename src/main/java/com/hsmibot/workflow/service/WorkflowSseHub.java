package com.hsmibot.workflow.service;

import com.hsmibot.workflow.entity.WorkflowEventOutbox;
import com.hsmibot.workflow.repository.WorkflowEventOutboxRepository;
import com.hsmibot.house.service.HouseAccess;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import java.io.IOException;
import java.util.concurrent.CopyOnWriteArrayList;

@Component
public class WorkflowSseHub {
    private final WorkflowEventOutboxRepository outbox; private final HouseAccess access;
    private final CopyOnWriteArrayList<Subscriber> subscribers = new CopyOnWriteArrayList<>();
    public WorkflowSseHub(WorkflowEventOutboxRepository outbox,HouseAccess access){this.outbox=outbox;this.access=access;}

    public SseEmitter subscribe(Long accountId, Long houseId, Long after) {
        SseEmitter emitter=new SseEmitter(30L*60L*1000L); var subscriber=new Subscriber(accountId,houseId,emitter); subscribers.add(subscriber);
        emitter.onCompletion(()->subscribers.remove(subscriber)); emitter.onTimeout(()->subscribers.remove(subscriber)); emitter.onError(e->subscribers.remove(subscriber));
        try { emitter.send(SseEmitter.event().comment("connected")); for(var event:outbox.findByHouseIdAndOutboxIdGreaterThanOrderByOutboxIdAsc(houseId,after==null?0:after)) send(emitter,event); }
        catch(IOException e){subscribers.remove(subscriber); emitter.completeWithError(e);}
        return emitter;
    }

    public void publish(WorkflowEventOutbox event) { for(var subscriber:subscribers) if(subscriber.houseId().equals(event.getHouseId())) try { access.member(subscriber.accountId(),subscriber.houseId()); send(subscriber.emitter(),event); } catch(IOException e){ subscribers.remove(subscriber); subscriber.emitter().completeWithError(e); } catch(RuntimeException e){ subscribers.remove(subscriber); subscriber.emitter().complete(); } }
    private void send(SseEmitter emitter, WorkflowEventOutbox event) throws IOException { emitter.send(SseEmitter.event().id(String.valueOf(event.getOutboxId())).name(event.getEventType()).data(event.getPayload())); }
    @Scheduled(fixedDelayString="${app.workflow.sse-heartbeat:15000}") public void heartbeat(){for(var subscriber:subscribers)try{subscriber.emitter().send(SseEmitter.event().comment("heartbeat"));}catch(IOException e){subscribers.remove(subscriber);subscriber.emitter().completeWithError(e);}}
    private record Subscriber(Long accountId,Long houseId,SseEmitter emitter){}
}
