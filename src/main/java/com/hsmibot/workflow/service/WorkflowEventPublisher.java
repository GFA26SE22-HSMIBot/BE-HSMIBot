package com.hsmibot.workflow.service;

import com.hsmibot.workflow.repository.WorkflowEventOutboxRepository;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import java.time.LocalDateTime;

@Component
public class WorkflowEventPublisher {
    private final WorkflowEventOutboxRepository outbox; private final WorkflowSseHub hub;
    public WorkflowEventPublisher(WorkflowEventOutboxRepository outbox,WorkflowSseHub hub){this.outbox=outbox;this.hub=hub;}
    @Scheduled(fixedDelayString="${app.workflow.sse-publish-delay:1000}") @Transactional
    public void publishPending(){for(var event:outbox.findTop100ByStatusOrderByOutboxIdAsc("PENDING")){event.setAttempts(event.getAttempts()+1);hub.publish(event);event.setStatus("PUBLISHED");event.setPublishedAt(LocalDateTime.now());outbox.save(event);}}
}
