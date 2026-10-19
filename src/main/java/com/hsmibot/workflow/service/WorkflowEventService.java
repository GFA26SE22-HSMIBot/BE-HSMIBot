package com.hsmibot.workflow.service;

import com.hsmibot.workflow.entity.*;
import com.hsmibot.workflow.repository.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.LocalDateTime;

@Service
public class WorkflowEventService {
    private final WorkflowRunHistoryRepository history;
    private final WorkflowEventOutboxRepository outbox;
    public WorkflowEventService(WorkflowRunHistoryRepository history, WorkflowEventOutboxRepository outbox) { this.history=history; this.outbox=outbox; }

    @Transactional
    public void record(WorkflowRun run, TaskRun task, StepRun step, String type, String from, String to) {
        Long houseId = run.getRobot().getHouse().getHouseId();
        String payload = "{\"eventType\":\"" + type + "\",\"runId\":" + run.getRunId()
                + ",\"taskRunId\":" + (task == null ? "null" : task.getTaskRunId())
                + ",\"stepRunId\":" + (step == null ? "null" : step.getStepRunId())
                + ",\"from\":" + json(from) + ",\"to\":" + json(to) + "}";
        var now=LocalDateTime.now(); var h=new WorkflowRunHistory(); h.setWorkflowRunId(run.getRunId()); h.setTaskRunId(task==null?null:task.getTaskRunId()); h.setStepRunId(step==null?null:step.getStepRunId()); h.setHouseId(houseId); h.setEventType(type); h.setFromStatus(from); h.setToStatus(to); h.setPayload(payload); h.setOccurredAt(now); history.save(h);
        var event=new WorkflowEventOutbox(); event.setHouseId(houseId); event.setWorkflowRunId(run.getRunId()); event.setEventType(type); event.setPayload(payload); event.setStatus("PENDING"); event.setAttempts(0); event.setCreatedAt(now); outbox.save(event);
    }
    private String json(String value){return value==null?"null":"\""+value.replace("\\","\\\\").replace("\"","\\\"")+"\"";}
}
