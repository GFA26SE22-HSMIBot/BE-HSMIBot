package com.hsmibot.mission.execution;

import com.hsmibot.mission.entity.Mission;
import com.hsmibot.workflow.dto.WorkflowDtos.StepView;
import com.hsmibot.workflow.mqtt.NavigationPayload;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;
import java.util.*;
import static com.hsmibot.house.service.HouseAccess.error;

/** Resolves endpointKey on the House's READY Map (database, no Sync Now needed) into the Robot's absolute map pose. */
@Component @RequiredArgsConstructor
public class MoveToPointHandler implements RobotStepHandler {
    private static final Set<String> KEYS=Set.of("schemaVersion","endpointKey","maxSpeed");
    /** Nav2 execution deadline, measured by the Robot from the moment Nav2 accepts the goal. */
    public static final int MAX_TIMEOUT_SECONDS=600;
    public static final int DEFAULT_TIMEOUT_SECONDS=600;
    private final JsonMapper json;
    private final com.hsmibot.mapping.repository.MapRepository maps;
    private final com.hsmibot.mapping.repository.EndpointRepository endpoints;
    public String type(){return "NAVIGATE";}
    public String action(){return "MOVE_TO_POINT";}
    @Override public boolean navigation(){return true;}
    public List<String> validate(StepView step,List<StepView> sequence){
        var problems=StepChecks.common(step);var c=StepChecks.config(step);StepChecks.allowed(c,KEYS,problems);
        StepChecks.text(c,"endpointKey",255,true,problems);
        if(c.get("maxSpeed")!=null&&!(c.get("maxSpeed") instanceof Number n&&Double.isFinite(n.doubleValue())&&n.doubleValue()>0))problems.add("maxSpeed phải là số dương.");
        int timeout=timeout(step);
        if(timeout<1||timeout>MAX_TIMEOUT_SECONDS)problems.add("MOVE_TO_POINT cần timeoutSeconds 1.."+MAX_TIMEOUT_SECONDS+".");
        return problems;
    }
    public Command command(Mission m,StepView step){
        int timeout=timeout(step);
        if(timeout<1||timeout>MAX_TIMEOUT_SECONDS)throw error(409,"NAVIGATION_TIMEOUT_UNSUPPORTED","MOVE_TO_POINT cần timeoutSeconds 1.."+MAX_TIMEOUT_SECONDS+".");
        var config=StepChecks.config(step);
        if(!(config.get("endpointKey") instanceof String key)||key.isBlank())throw error(409,"WORKFLOW_ENDPOINT_NOT_FOUND","endpointKey là bắt buộc.");
        var map=maps.findByHouseHouseId(m.getRobot().getHouse().getHouseId()).filter(x->"READY".equals(x.getStatus()))
            .orElseThrow(()->error(409,"ROBOT_MAP_UNAVAILABLE","Nhà cần Map READY."));
        var endpoint=endpoints.findByMapMapIdAndEndpointKey(map.getMapId(),key).filter(e->"ACTIVE".equals(e.getStatus()))
            .orElseThrow(()->error(409,"WORKFLOW_ENDPOINT_NOT_FOUND","Endpoint không ACTIVE trên Map của House."));
        if(!"map".equals(endpoint.getFrameId()))throw error(409,"NAVIGATION_FRAME_UNSUPPORTED","Endpoint phải thuộc frame map.");
        double yaw=endpoint.getOrientation().doubleValue();
        double speed=config.get("maxSpeed") instanceof Number n?n.doubleValue():0.1;
        var input=json.createObjectNode().put("x",endpoint.getPositionX().doubleValue()).put("y",endpoint.getPositionY().doubleValue())
            .put("yaw",Math.atan2(Math.sin(yaw),Math.cos(yaw))).put("timeout_seconds",timeout).put("frame_id","map")
            .put("max_speed",Math.min(speed,0.2)); // the Robot enforces 0.2 m/s; never request more
        tools.jackson.databind.JsonNode payload;
        try{payload=NavigationPayload.validate(input);}
        catch(com.hsmibot.common.api.ApiException e){throw error(409,"NAVIGATION_TARGET_INVALID","Tọa độ hoặc tốc độ Endpoint vượt giới hạn điều hướng.");}
        // 60s is only the wait for COMMAND_ACK (message accepted) and never counts towards
        // timeout_seconds. timeout_seconds is the Robot's Nav2 execution deadline, measured from
        // goal acceptance; the Backend itself never cancels this step when expiresAt passes and
        // keeps waiting for the terminal STEP_RESULT.
        return new Command(payload.toString(),timeout,60L,true);
    }
    private static int timeout(StepView step){return step.timeoutSeconds()==null?DEFAULT_TIMEOUT_SECONDS:step.timeoutSeconds();}
}
