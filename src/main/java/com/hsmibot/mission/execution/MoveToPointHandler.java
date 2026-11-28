package com.hsmibot.mission.execution;

import com.hsmibot.mission.entity.Mission;
import com.hsmibot.mission.route.RoutePlans;
import com.hsmibot.workflow.dto.WorkflowDtos.StepView;
import com.hsmibot.workflow.entity.Workflow;
import com.hsmibot.workflow.mqtt.NavigationPayload;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;
import java.util.*;
import static com.hsmibot.house.service.HouseAccess.error;

/**
 * Resolves the goal on the House's READY Active Map, which must be the workflow's Map (database, no Sync Now needed), into the Robot's absolute map pose:
 * an endpointKey for user Workflows, or a map target {mapId,x,y,yaw} only inside a Direct Goal snapshot.
 * A Mission with a route plan dispatches the target frozen at its start, with the Map's SPEED Zones as speed_zones.
 */
@Component @RequiredArgsConstructor
public class MoveToPointHandler implements RobotStepHandler {
    private static final Set<String> KEYS=Set.of("schemaVersion","endpointKey","maxSpeed");
    private static final Set<String> TARGET_KEYS=Set.of("schemaVersion","target","maxSpeed");
    private static final Set<String> TARGET=Set.of("mapId","x","y","yaw");
    /** Nav2 execution deadline, measured by the Robot from the moment Nav2 accepts the goal. */
    public static final int MAX_TIMEOUT_SECONDS=600;
    public static final int DEFAULT_TIMEOUT_SECONDS=600;
    private final JsonMapper json;
    private final com.hsmibot.mapping.service.ActiveMaps activeMaps;
    private final com.hsmibot.mapping.repository.EndpointRepository endpoints;
    private final com.hsmibot.navigation.MapGoalValidator goals;
    public String type(){return "NAVIGATE";}
    public String action(){return "MOVE_TO_POINT";}
    @Override public boolean navigation(){return true;}
    public List<String> validate(StepView step,List<StepView> sequence){
        var problems=StepChecks.common(step);var c=StepChecks.config(step);
        if(c.containsKey("target")){
            StepChecks.allowed(c,TARGET_KEYS,problems);
            if(!(c.get("target") instanceof Map<?,?> t)||!t.keySet().equals(TARGET)||!(t.get("mapId") instanceof Number id)||id.longValue()<=0
                ||TARGET.stream().filter(k->!"mapId".equals(k)).anyMatch(k->!(t.get(k) instanceof Number n&&Double.isFinite(n.doubleValue()))))
                problems.add("target cần đúng mapId, x, y, yaw là số hữu hạn.");
        }else{StepChecks.allowed(c,KEYS,problems);StepChecks.text(c,"endpointKey",255,true,problems);}
        if(c.get("maxSpeed")!=null&&!(c.get("maxSpeed") instanceof Number n&&Double.isFinite(n.doubleValue())&&n.doubleValue()>0))problems.add("maxSpeed phải là số dương.");
        int timeout=timeout(step);
        if(timeout<1||timeout>MAX_TIMEOUT_SECONDS)problems.add("MOVE_TO_POINT cần timeoutSeconds 1.."+MAX_TIMEOUT_SECONDS+".");
        return problems;
    }
    public Command command(Mission m,StepView step){
        int timeout=timeout(step);
        if(timeout<1||timeout>MAX_TIMEOUT_SECONDS)throw error(409,"NAVIGATION_TIMEOUT_UNSUPPORTED","MOVE_TO_POINT cần timeoutSeconds 1.."+MAX_TIMEOUT_SECONDS+".");
        var config=StepChecks.config(step);
        Long houseId=m.getRobot().getHouse().getHouseId();
        double x,y,yaw;
        var planned=RoutePlans.targets(json,m,step.stepId());
        if(config.get("target")!=null&&(m.getWorkflow()==null||!Workflow.hidden(m.getWorkflow())))
            throw error(409,"WORKFLOW_STATIC_CONFIG_INVALID","target chỉ dùng cho Direct Goal.");
        if(!planned.isEmpty()){
            // Frozen at Mission start (route plan); a since-removed Endpoint fails here instead of being driven to.
            RoutePlans.requireStillActive(endpoints,planned);
            var t=planned.getFirst();x=t.x();y=t.y();yaw=t.yaw();
        }else if(config.get("target") instanceof Map<?,?> t){
            // A raw map target never comes from a user-authored Workflow; it is re-checked against the current Map.
            var goal=goals.validate(houseId,t.get("mapId") instanceof Number n?n.longValue():null,number(t.get("x")),number(t.get("y")),number(t.get("yaw")));
            x=goal.x();y=goal.y();yaw=goal.yaw();
        }else{
            if(!(config.get("endpointKey") instanceof String key)||key.isBlank())throw error(409,"WORKFLOW_ENDPOINT_NOT_FOUND","endpointKey là bắt buộc.");
            var map=activeMaps.forMission(m);
            var endpoint=endpoints.findByMapMapIdAndEndpointKey(map.getMapId(),key).filter(e->"ACTIVE".equals(e.getStatus()))
                .orElseThrow(()->error(409,"WORKFLOW_ENDPOINT_NOT_FOUND","Endpoint không ACTIVE trên Map đang dùng của House."));
            if(com.hsmibot.mapping.entity.EndpointType.isSafe(endpoint.getEndpointType()))
                throw error(409,"SAFE_ENDPOINT_NOT_MISSION_TARGET","Endpoint SAFE chỉ dùng cho rút lui khẩn cấp, không làm MOVE_TO_POINT.");
            if(!"map".equals(endpoint.getFrameId()))throw error(409,"NAVIGATION_FRAME_UNSUPPORTED","Endpoint phải thuộc frame map.");
            x=endpoint.getPositionX().doubleValue();y=endpoint.getPositionY().doubleValue();yaw=endpoint.getOrientation().doubleValue();
        }
        double speed=config.get("maxSpeed") instanceof Number n?n.doubleValue():0.1;
        var input=json.createObjectNode().put("x",x).put("y",y)
            .put("yaw",Math.atan2(Math.sin(yaw),Math.cos(yaw))).put("timeout_seconds",timeout).put("frame_id","map")
            .put("max_speed",Math.min(speed,0.2)); // the Robot enforces 0.2 m/s; never request more
        var zones=RoutePlans.speedZones(json,m);
        if(zones!=null)input.set("speed_zones",zones);
        tools.jackson.databind.JsonNode payload;
        try{payload=NavigationPayload.validate(input);}
        catch(com.hsmibot.common.api.ApiException e){throw error(409,"NAVIGATION_TARGET_INVALID","Tọa độ hoặc tốc độ Endpoint vượt giới hạn điều hướng.");}
        NavigationPayload.requireFits(payload);
        // 60s is only the wait for COMMAND_ACK (message accepted) and never counts towards
        // timeout_seconds. timeout_seconds is the Robot's Nav2 execution deadline, measured from
        // goal acceptance; the Backend itself never cancels this step when expiresAt passes and
        // keeps waiting for the terminal STEP_RESULT.
        return new Command(payload.toString(),timeout,60L,true);
    }
    private static Double number(Object v){return v instanceof Number n?n.doubleValue():null;}
    private static int timeout(StepView step){return step.timeoutSeconds()==null?DEFAULT_TIMEOUT_SECONDS:step.timeoutSeconds();}
}
