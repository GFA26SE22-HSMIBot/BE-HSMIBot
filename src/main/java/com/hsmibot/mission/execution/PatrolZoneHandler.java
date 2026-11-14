package com.hsmibot.mission.execution;

import com.hsmibot.mapping.entity.Endpoint;
import com.hsmibot.mapping.repository.ZoneRepository;
import com.hsmibot.mapping.service.ActiveMaps;
import com.hsmibot.mapping.service.ZoneEndpointResolver;
import com.hsmibot.media.entity.Media;
import com.hsmibot.media.repository.MediaRepository;
import com.hsmibot.mission.entity.Mission;
import com.hsmibot.mission.entity.MissionStep;
import com.hsmibot.mission.repository.MissionEventRepository;
import com.hsmibot.mission.route.MissionRoutePlanner;
import com.hsmibot.mission.route.RoutePlans;
import com.hsmibot.workflow.dto.WorkflowDtos.StepView;
import com.hsmibot.workflow.mqtt.MqttContract;
import com.hsmibot.workflow.mqtt.NavigationPayload;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;
import java.time.*;
import java.util.*;
import static com.hsmibot.house.service.HouseAccess.error;

/**
 * Robot drives to the Zone's Endpoints in order, and back to the first one only when returnToStart is true (a single
 * Endpoint is visited once); the Zone shape never reaches the Robot, only the Map's SPEED Zones as speed_zones. At every Endpoint it samples the environment once and watches for a person; a person is
 * captured as one BEST_SHOT JPEG, uploaded to the Media reserved here for that Endpoint, and the patrol goes on.
 * Waypoints are the Endpoints assigned to the Zone, in their patrol order (ZoneEndpointResolver), resolved from the
 * Mission Route Plan frozen at Mission start (pre-V65 Missions: from the database when the batch is created).
 */
@Component @RequiredArgsConstructor
public class PatrolZoneHandler implements RobotStepHandler {
    private static final Set<String> KEYS=Set.of("schemaVersion","zoneKey","maxSpeed","sensors","returnToStart","dwellSeconds");
    private static final List<String> ALL_SENSORS=List.of("SMOKE","TEMPERATURE","HUMIDITY","AIR_QUALITY");
    /** Keeps the COMMAND and its STEP_RESULT inside the 4096-byte MQTT envelope. */
    public static final int MAX_ENDPOINTS=MqttContract.PATROL_MAX_STOPS;
    /** dwellSeconds: how long the Robot watches for a person at each Endpoint (its vision timeout_seconds, 1..30). */
    static final int DEFAULT_DWELL_SECONDS=5, MAX_DWELL_SECONDS=30, PERSON_MAX_AGE_SECONDS=2, CAPTURE_SECONDS=3;
    static final double PERSON_MIN_CONFIDENCE=0.6;
    /** One stop on the Robot: one environment sample (5 s), the person watch (+2 s), the capture and its bounded upload. */
    static int stopSeconds(int dwell){return 5+dwell+2+CAPTURE_SECONDS+AnalyzeVisionHandler.EVIDENCE_UPLOAD_SECONDS;}
    static int dwell(Map<String,Object> config){return config.get("dwellSeconds") instanceof Number n?n.intValue():DEFAULT_DWELL_SECONDS;}
    private final JsonMapper json;
    private final ActiveMaps activeMaps;
    private final ZoneRepository zones;
    private final com.hsmibot.mapping.repository.EndpointRepository endpoints;
    private final ZoneEndpointResolver route;
    private final MissionEventRepository events;
    private final MediaRepository media;
    private final Clock clock;
    public String type(){return "NAVIGATE";}
    public String action(){return "PATROL_ZONE";}
    @Override public boolean navigation(){return true;}
    public List<String> validate(StepView step,List<StepView> sequence){
        var problems=StepChecks.common(step);var c=StepChecks.config(step);StepChecks.allowed(c,KEYS,problems);
        StepChecks.text(c,"zoneKey",255,true,problems);
        if(c.get("maxSpeed")!=null&&!(c.get("maxSpeed") instanceof Number n&&Double.isFinite(n.doubleValue())&&n.doubleValue()>0))problems.add("maxSpeed phải là số dương.");
        if(c.containsKey("sensors")&&!(c.get("sensors") instanceof List<?> sensors&&!sensors.isEmpty()&&sensors.size()<=4
                &&sensors.stream().allMatch(s->s instanceof String v&&MqttContract.SENSORS.contains(v))&&new HashSet<>(sensors).size()==sensors.size()))
            problems.add("sensors phải là danh sách không trùng gồm SMOKE, TEMPERATURE, HUMIDITY, AIR_QUALITY.");
        if(c.containsKey("returnToStart")&&!(c.get("returnToStart") instanceof Boolean))problems.add("returnToStart phải là true hoặc false.");
        if(c.containsKey("dwellSeconds")&&!(c.get("dwellSeconds") instanceof Integer d&&d>=1&&d<=MAX_DWELL_SECONDS))
            problems.add("dwellSeconds phải là số nguyên 1.."+MAX_DWELL_SECONDS+".");
        int timeout=timeout(step);
        if(timeout<1||timeout>120)problems.add("PATROL_ZONE cần timeoutSeconds 1..120 cho mỗi chặng.");
        return problems;
    }
    public Command command(Mission mission,StepView step){return command(mission,step,route(mission,step),List.of());}
    /** Reserves one Mission Event and one PENDING Media per Endpoint, bound to this step (idempotent). */
    public Command prepare(Mission mission,MissionStep missionStep,StepView step){
        var stops=route(mission,step);String key="mission-step:"+missionStep.getMissionStepId()+":patrol";
        var now=LocalDateTime.ofInstant(clock.instant(),ZoneOffset.UTC);
        var event=events.findByIdempotencyKey(key).orElseGet(()->events.save(StepChecks.event(missionStep,"PATROL_ZONE_EVIDENCE","INFO",
            "Ảnh tuần tra Zone","Ảnh Robot chụp tại các Endpoint có người khi tuần tra Zone "+StepChecks.config(step).get("zoneKey")+".",key,now)));
        var reserved=new ArrayList<>(media.findByMissionEventMissionEventId(event.getMissionEventId()));
        for(int i=reserved.size();i<stops.size();i++){
            var m=new Media();m.setMissionEvent(event);m.setMediaType("IMAGE");m.setFileName("patrol-"+(i+1)+".jpg");
            m.setMimeType("image/jpeg");m.setUploadStatus("PENDING");m.setUploadAttempt(0);m.setCreatedAt(now);
            // Captured automatically on a detection, like person evidence: retention may delete it.
            m.setMediaSource(com.hsmibot.media.service.MediaRetentionPolicy.ROBOT_EVENT);
            reserved.add(media.save(m));
        }
        return command(mission,step,stops,reserved.stream().map(Media::getMediaId).sorted().limit(stops.size()).toList());
    }
    private record Stop(double x,double y,double yaw){}
    private List<Stop> route(Mission m,StepView step){
        var planned=RoutePlans.targets(json,m,step.stepId()).stream().filter(t->"PATROL_ENDPOINT".equals(t.kind())).toList();
        if(!planned.isEmpty()){
            RoutePlans.requireStillActive(endpoints,planned);
            return planned.stream().map(t->new Stop(t.x(),t.y(),t.yaw())).toList();
        }
        return live(m,step).stream().map(e->new Stop(e.getPositionX().doubleValue(),e.getPositionY().doubleValue(),e.getOrientation().doubleValue())).toList();
    }
    private List<Endpoint> live(Mission m,StepView step){
        if(!(StepChecks.config(step).get("zoneKey") instanceof String key)||key.isBlank())throw error(409,"WORKFLOW_ZONE_NOT_FOUND","zoneKey là bắt buộc.");
        var map=activeMaps.forMission(m);
        var zone=zones.findByMapMapIdAndZoneKey(map.getMapId(),key).filter(z->"ACTIVE".equals(z.getStatus()))
            .orElseThrow(()->error(409,"WORKFLOW_ZONE_NOT_FOUND","Zone không ACTIVE trên Map đang dùng của House."));
        var stops=route.endpoints(zone);
        if(stops.isEmpty())throw error(409,"PATROL_ZONE_NO_ENDPOINTS","Zone '"+key+"' chưa được gán Endpoint ACTIVE nào.");
        if(stops.size()>MAX_ENDPOINTS)throw error(409,"PATROL_ZONE_TOO_MANY_ENDPOINTS","Zone '"+key+"' có hơn "+MAX_ENDPOINTS+" Endpoint.");
        if(stops.stream().anyMatch(e->!"map".equals(e.getFrameId())))throw error(409,"NAVIGATION_FRAME_UNSUPPORTED","Endpoint phải thuộc frame map.");
        return stops;
    }
    private Command command(Mission m,StepView step,List<Stop> stops,List<Long> mediaIds){
        int timeout=timeout(step);
        if(timeout<1||timeout>120)throw error(409,"NAVIGATION_TIMEOUT_UNSUPPORTED","PATROL_ZONE cần timeoutSeconds 1..120 cho mỗi chặng.");
        var c=StepChecks.config(step);double speed=c.get("maxSpeed") instanceof Number n?n.doubleValue():0.1;
        var input=json.createObjectNode();var waypoints=input.putArray("waypoints");
        for(int i=0;i<stops.size();i++){
            var e=stops.get(i);double yaw=e.yaw();
            var pose=json.createObjectNode().put("x",e.x()).put("y",e.y())
                .put("yaw",Math.atan2(Math.sin(yaw),Math.cos(yaw)));
            try{NavigationPayload.validate(pose.deepCopy().put("timeout_seconds",timeout));}
            catch(com.hsmibot.common.api.ApiException bad){throw error(409,"NAVIGATION_TARGET_INVALID","Tọa độ Endpoint vượt giới hạn điều hướng.");}
            if(i<mediaIds.size())pose.put("media_id",mediaIds.get(i));
            waypoints.add(pose);
        }
        input.put("leg_timeout_seconds",timeout).put("max_speed",Math.min(speed,0.2)).put("frame_id","map"); // the Robot enforces 0.2 m/s
        var sensors=input.putArray("sensors");(c.get("sensors") instanceof List<?> l?l:ALL_SENSORS).forEach(s->sensors.add((String)s));
        boolean back=MissionRoutePlanner.returnToStart(c);
        input.put("return_to_start",back);
        var zones=RoutePlans.speedZones(json,m);
        if(zones!=null)input.set("speed_zones",zones);
        int dwell=dwell(c);
        input.putObject("person").put("timeout_seconds",dwell).put("min_confidence",PERSON_MIN_CONFIDENCE)
            .put("max_age_seconds",PERSON_MAX_AGE_SECONDS).put("capture_seconds",CAPTURE_SECONDS);
        // Same budget as the Robot: every leg (plus the leg back to the first Endpoint when asked) and every stop; expiry adds transit margin.
        int legs=stops.size()+(back&&stops.size()>1?1:0), seconds=legs*timeout+stops.size()*stopSeconds(dwell);
        NavigationPayload.requireFits(input);
        return new Command(input.toString(),seconds,seconds+15L,true);
    }
    private static int timeout(StepView step){return step.timeoutSeconds()==null?120:step.timeoutSeconds();}
}
