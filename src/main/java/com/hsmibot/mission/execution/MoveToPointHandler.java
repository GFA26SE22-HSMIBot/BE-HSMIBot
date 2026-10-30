package com.hsmibot.mission.execution;

import com.hsmibot.mission.entity.Mission;
import com.hsmibot.workflow.dto.WorkflowDtos.StepView;
import com.hsmibot.workflow.mqtt.NavigationPayload;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;
import java.util.*;
import static com.hsmibot.house.service.HouseAccess.error;

/** Resolves the snapshot's endpointKey on the House's READY Map into the Robot's absolute map pose. */
@Component @RequiredArgsConstructor
public class MoveToPointHandler implements RobotStepHandler {
    private static final Set<String> KEYS=Set.of("schemaVersion","endpointKey","maxSpeed");
    private final JsonMapper json;
    private final com.hsmibot.configsync.service.ConfigurationSyncService configurations;
    public String type(){return "NAVIGATE";}
    public String action(){return "MOVE_TO_POINT";}
    @Override public boolean navigation(){return true;}
    public List<String> validate(StepView step,List<StepView> sequence){
        var problems=StepChecks.common(step);var c=StepChecks.config(step);StepChecks.allowed(c,KEYS,problems);
        StepChecks.text(c,"endpointKey",255,true,problems);
        if(c.get("maxSpeed")!=null&&!(c.get("maxSpeed") instanceof Number n&&Double.isFinite(n.doubleValue())&&n.doubleValue()>0))problems.add("maxSpeed phải là số dương.");
        int timeout=timeout(step);
        if(timeout<1||timeout>120)problems.add("MOVE_TO_POINT cần timeoutSeconds 1..120.");
        return problems;
    }
    public Command command(Mission m,StepView step){
        int timeout=timeout(step);
        if(timeout<1||timeout>120)throw error(409,"NAVIGATION_TIMEOUT_UNSUPPORTED","MOVE_TO_POINT cần timeoutSeconds 1..120.");
        var config=StepChecks.config(step);
        if(!(config.get("endpointKey") instanceof String key)||key.isBlank())throw error(409,"WORKFLOW_ENDPOINT_NOT_FOUND","endpointKey là bắt buộc.");
        var endpoint=configurations.endpoint(m,key);
        if(!"map".equals(endpoint.get("frameId")))throw error(409,"NAVIGATION_FRAME_UNSUPPORTED","Endpoint phải thuộc frame map.");
        double yaw=((Number)endpoint.get("yaw")).doubleValue();
        double speed=config.get("maxSpeed") instanceof Number n?n.doubleValue():0.1;
        var input=json.createObjectNode().put("x",((Number)endpoint.get("x")).doubleValue()).put("y",((Number)endpoint.get("y")).doubleValue())
            .put("yaw",Math.atan2(Math.sin(yaw),Math.cos(yaw))).put("timeout_seconds",timeout).put("frame_id","map")
            .put("max_speed",Math.min(speed,0.2)); // the Robot enforces 0.2 m/s; never request more
        tools.jackson.databind.JsonNode payload;
        try{payload=NavigationPayload.validate(input);}
        catch(com.hsmibot.common.api.ApiException e){throw error(409,"NAVIGATION_TARGET_INVALID","Tọa độ hoặc tốc độ Endpoint vượt giới hạn điều hướng.");}
        // Expiry adds transit margin; the Robot fences its own goal at timeout_seconds.
        return new Command(payload.toString(),timeout,timeout+10L,true);
    }
    private static int timeout(StepView step){return step.timeoutSeconds()==null?120:step.timeoutSeconds();}
}
