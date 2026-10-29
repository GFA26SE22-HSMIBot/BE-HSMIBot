package com.hsmibot.mission.execution;

import com.hsmibot.mission.entity.Mission;
import com.hsmibot.workflow.dto.WorkflowDtos.StepView;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;
import java.util.*;

/** Robot speaks a phrase (WonderEcho preset when verified, else eSpeak). SIREN has no verified firmware sound yet. */
@Component @RequiredArgsConstructor
public class PlayAudioHandler implements RobotStepHandler {
    private static final Set<String> KEYS=Set.of("schemaVersion","mode","content");
    private final JsonMapper json;
    public String type(){return "EXECUTE_ACTION";}
    public String action(){return "PLAY_AUDIO";}
    public List<String> validate(StepView step,List<StepView> sequence){
        var problems=StepChecks.common(step);var c=StepChecks.config(step);StepChecks.allowed(c,KEYS,problems);
        var mode=StepChecks.text(c,"mode",32,true,problems);
        if(mode!=null&&!"TTS".equals(mode))problems.add("Robot hiện chỉ hỗ trợ mode TTS (SIREN/WONDERECHO_PRESET chưa có âm thanh đã kiểm chứng).");
        StepChecks.text(c,"content",200,true,problems);
        return problems;
    }
    public Command command(Mission mission,StepView step){
        var input=json.createObjectNode().put("mode","TTS").put("content",((String)StepChecks.config(step).get("content")).strip());
        return new Command(input.toString(),20,35L,false);
    }
}
