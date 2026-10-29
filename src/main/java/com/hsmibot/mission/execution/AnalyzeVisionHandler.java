package com.hsmibot.mission.execution;

import com.hsmibot.mission.entity.Mission;
import com.hsmibot.workflow.dto.WorkflowDtos.StepView;
import com.hsmibot.workflow.mqtt.MqttContract;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;
import java.util.*;

/** Robot reads the latest Vision Worker result; FACE_RECOGNITION is experimental and never liveness-verified. */
@Component @RequiredArgsConstructor
public class AnalyzeVisionHandler implements RobotStepHandler {
    private static final Set<String> KEYS=Set.of("schemaVersion","mode","minConfidence","maxAgeSeconds");
    private static final Set<String> CONFIDENCE_MODES=Set.of("PERSON_DETECTION","FACE_DETECTION");
    private final JsonMapper json;
    public String type(){return "SENSE_AND_DETECT";}
    public String action(){return "ANALYZE_VISION";}
    public List<String> validate(StepView step,List<StepView> sequence){
        var problems=StepChecks.common(step);var c=StepChecks.config(step);StepChecks.allowed(c,KEYS,problems);
        var mode=StepChecks.text(c,"mode",32,true,problems);
        if(mode!=null&&!MqttContract.VISION_MODES.contains(mode))problems.add("mode phải là một trong "+new TreeSet<>(MqttContract.VISION_MODES)+".");
        if(c.containsKey("minConfidence")){
            if(mode!=null&&!CONFIDENCE_MODES.contains(mode))problems.add("minConfidence chỉ dùng cho PERSON_DETECTION hoặc FACE_DETECTION.");
            else if(!(c.get("minConfidence") instanceof Number n)||!Double.isFinite(n.doubleValue())||n.doubleValue()<0||n.doubleValue()>1)problems.add("minConfidence phải trong khoảng 0..1.");
        }
        StepChecks.integer(c,"maxAgeSeconds",1,10,false,problems);
        return problems;
    }
    public Command command(Mission mission,StepView step){
        var c=StepChecks.config(step);
        // The Step timeout bounds how long the Robot waits for a fresh Vision Worker result (1..30 s).
        int timeout=Math.max(1,Math.min(30,step.timeoutSeconds()==null?10:step.timeoutSeconds()));
        var input=json.createObjectNode().put("mode",(String)c.get("mode")).put("timeout_seconds",timeout);
        if(c.get("minConfidence") instanceof Number n)input.put("min_confidence",n.doubleValue());
        if(c.get("maxAgeSeconds") instanceof Number n)input.put("max_age_seconds",n.intValue());
        return new Command(input.toString(),timeout+2,timeout+17L,false);
    }
}
