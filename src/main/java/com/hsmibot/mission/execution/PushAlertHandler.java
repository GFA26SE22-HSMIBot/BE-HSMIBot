package com.hsmibot.mission.execution;

import com.hsmibot.alert.service.AlertDistributionService;
import com.hsmibot.mission.entity.MissionStep;
import com.hsmibot.mission.repository.MissionEventRepository;
import com.hsmibot.workflow.dto.WorkflowDtos.StepView;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;
import java.time.*;
import java.util.*;

/** Records a Mission Event and distributes it as an in-app Alert to the House's eligible members. */
@Component @RequiredArgsConstructor
public class PushAlertHandler implements BackendStepHandler {
    private static final Set<String> KEYS=Set.of("schemaVersion","alertType","severity","message","title","recipientScope");
    private final MissionEventRepository events;
    private final AlertDistributionService alerts;
    private final JsonMapper json;
    private final Clock clock;
    public String type(){return "NOTIFY";}
    public String action(){return "PUSH_ALERT";}
    public List<String> validate(StepView step,List<StepView> sequence){
        var problems=StepChecks.common(step);var c=StepChecks.config(step);StepChecks.allowed(c,KEYS,problems);
        StepChecks.code(c,"alertType",problems);StepChecks.severity(c,problems);
        StepChecks.text(c,"message",1000,true,problems);StepChecks.text(c,"title",255,false,problems);
        if(c.containsKey("recipientScope")&&!"HOUSE_MEMBERS".equals(c.get("recipientScope")))problems.add("recipientScope chỉ hỗ trợ HOUSE_MEMBERS.");
        return problems;
    }
    public Outcome execute(MissionStep step,StepView view,MissionContext context){
        var c=StepChecks.config(view);String key="mission-step:"+step.getMissionStepId()+":alert";
        var event=events.findByIdempotencyKey(key).orElseGet(()->events.save(StepChecks.event(step,(String)c.get("alertType"),(String)c.get("severity"),
            (String)c.get("title"),(String)c.get("message"),key,LocalDateTime.ofInstant(clock.instant(),ZoneOffset.UTC))));
        var sent=alerts.distributeMissionEvent(event);
        return Outcome.success(json.createObjectNode().put("action","PUSH_ALERT").put("alert_id",sent.alertId())
            .put("mission_event_id",event.getMissionEventId()).put("recipients",sent.recipientCount()).toString());
    }
}
