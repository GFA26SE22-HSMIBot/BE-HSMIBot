package com.hsmibot.mission.execution;

import com.hsmibot.mission.entity.MissionStep;
import com.hsmibot.mission.repository.MissionEventRepository;
import com.hsmibot.workflow.dto.WorkflowDtos.StepView;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;
import java.time.*;
import java.util.*;

/** Records a Mission Event; no recipient is notified. */
@Component @RequiredArgsConstructor
public class LogEventHandler implements BackendStepHandler {
    private static final Set<String> KEYS=Set.of("schemaVersion","eventType","severity","description","title");
    private final MissionEventRepository events;
    private final JsonMapper json;
    private final Clock clock;
    public String type(){return "NOTIFY";}
    public String action(){return "LOG_EVENT";}
    public List<String> validate(StepView step,List<StepView> sequence){
        var problems=StepChecks.common(step);var c=StepChecks.config(step);StepChecks.allowed(c,KEYS,problems);
        StepChecks.code(c,"eventType",problems);StepChecks.severity(c,problems);
        StepChecks.text(c,"description",2000,true,problems);StepChecks.text(c,"title",255,false,problems);
        return problems;
    }
    public Outcome execute(MissionStep step,StepView view,MissionContext context){
        var c=StepChecks.config(view);String key="mission-step:"+step.getMissionStepId()+":event";
        var event=events.findByIdempotencyKey(key).orElseGet(()->events.save(StepChecks.event(step,(String)c.get("eventType"),(String)c.get("severity"),
            (String)c.get("title"),(String)c.get("description"),key,LocalDateTime.ofInstant(clock.instant(),ZoneOffset.UTC))));
        return Outcome.success(json.createObjectNode().put("action","LOG_EVENT").put("mission_event_id",event.getMissionEventId()).toString());
    }
}
