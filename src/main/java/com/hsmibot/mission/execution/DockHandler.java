package com.hsmibot.mission.execution;

import com.hsmibot.mapping.repository.EndpointRepository;
import com.hsmibot.mapping.service.ActiveMaps;
import com.hsmibot.mission.entity.Mission;
import com.hsmibot.mission.route.MissionRoutePlanner;
import com.hsmibot.mission.route.RoutePlans;
import com.hsmibot.workflow.dto.WorkflowDtos.StepView;
import com.hsmibot.workflow.mqtt.NavigationPayload;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;
import java.util.*;
import static com.hsmibot.house.service.HouseAccess.error;

/**
 * DOCK drives to a CHARGER or PARK Endpoint. The Robot has no docking action server and reports no charging contact,
 * so it travels as a MOVE_TO_POINT on the wire and its result records {@code charging_verified:false}: arriving at the
 * dock pose is all the Backend can claim.
 */
@Component @RequiredArgsConstructor
public class DockHandler implements RobotStepHandler {
    private static final Set<String> KEYS=Set.of("schemaVersion","dockEndpointKey","maxSpeed");
    private final JsonMapper json;
    private final ActiveMaps activeMaps;
    private final EndpointRepository endpoints;
    private final com.hsmibot.house.service.HouseNavigationSpeedService speeds;
    public String type(){return "NAVIGATE";}
    public String action(){return "DOCK";}
    @Override public boolean navigation(){return true;}
    @Override public String wireAction(){return "MOVE_TO_POINT";}
    public List<String> validate(StepView step,List<StepView> sequence){
        var problems=StepChecks.common(step);var c=StepChecks.config(step);StepChecks.allowed(c,KEYS,problems);
        StepChecks.text(c,"dockEndpointKey",255,true,problems);
        if(c.get("maxSpeed")!=null&&!(c.get("maxSpeed") instanceof Number n&&Double.isFinite(n.doubleValue())&&n.doubleValue()>0))problems.add("maxSpeed phải là số dương.");
        int timeout=timeout(step);
        if(timeout<1||timeout>MoveToPointHandler.MAX_TIMEOUT_SECONDS)problems.add("DOCK cần timeoutSeconds 1.."+MoveToPointHandler.MAX_TIMEOUT_SECONDS+".");
        return problems;
    }
    public Command command(Mission m,StepView step){
        int timeout=timeout(step);
        if(timeout<1||timeout>MoveToPointHandler.MAX_TIMEOUT_SECONDS)throw error(409,"NAVIGATION_TIMEOUT_UNSUPPORTED","DOCK cần timeoutSeconds 1.."+MoveToPointHandler.MAX_TIMEOUT_SECONDS+".");
        var config=StepChecks.config(step);
        double x,y,yaw;
        var planned=RoutePlans.targets(json,m,step.stepId());
        if(!planned.isEmpty()){
            RoutePlans.requireStillActive(endpoints,planned);
            var t=planned.getFirst();x=t.x();y=t.y();yaw=t.yaw();
        }else{
            if(!(config.get("dockEndpointKey") instanceof String key)||key.isBlank())throw error(409,"WORKFLOW_ENDPOINT_NOT_FOUND","dockEndpointKey là bắt buộc.");
            var map=activeMaps.forMission(m);
            var endpoint=endpoints.findByMapMapIdAndEndpointKey(map.getMapId(),key).filter(e->"ACTIVE".equals(e.getStatus()))
                .orElseThrow(()->error(409,"WORKFLOW_ENDPOINT_NOT_FOUND","Endpoint không ACTIVE trên Map đang dùng của House."));
            if(!MissionRoutePlanner.DOCK_ENDPOINT_TYPES.contains(endpoint.getEndpointType()))
                throw error(409,"DOCK_ENDPOINT_TYPE_INVALID","DOCK cần Endpoint loại CHARGER hoặc PARK.");
            if(!"map".equals(endpoint.getFrameId()))throw error(409,"NAVIGATION_FRAME_UNSUPPORTED","Endpoint phải thuộc frame map.");
            x=endpoint.getPositionX().doubleValue();y=endpoint.getPositionY().doubleValue();yaw=endpoint.getOrientation().doubleValue();
        }
        Double stepSpeed=config.get("maxSpeed") instanceof Number n?n.doubleValue():null;
        var input=json.createObjectNode().put("x",x).put("y",y)
            .put("yaw",Math.atan2(Math.sin(yaw),Math.cos(yaw))).put("timeout_seconds",timeout).put("frame_id","map");
        var zones=RoutePlans.speedZones(json,m);
        if(zones!=null)input.set("speed_zones",speeds.wireZones(zones));
        speeds.applyCommandLimits(input,m.getRobot().getHouse().getHouseId(),stepSpeed);
        tools.jackson.databind.JsonNode payload;
        try{payload=NavigationPayload.validate(input);}
        catch(com.hsmibot.common.api.ApiException e){throw error(409,"NAVIGATION_TARGET_INVALID","Tọa độ hoặc tốc độ Endpoint vượt giới hạn điều hướng.");}
        NavigationPayload.requireFits(payload);
        // Same delivery semantics as MOVE_TO_POINT: 60 s for COMMAND_ACK, timeout_seconds is the Robot's Nav2 deadline.
        return new Command(payload.toString(),timeout,60L,true);
    }
    /** What the DOCK step records once the Robot reports arrival at the dock pose. */
    public static String output(JsonMapper json,String endpointKey){
        return json.createObjectNode().put("action","DOCK").put("endpointKey",endpointKey).put("arrived",true)
            .put("charging_verified",false).toString();
    }
    private static int timeout(StepView step){return step.timeoutSeconds()==null?MoveToPointHandler.DEFAULT_TIMEOUT_SECONDS:step.timeoutSeconds();}
}
