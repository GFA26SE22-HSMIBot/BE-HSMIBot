package com.hsmibot.mission.service;

import com.hsmibot.common.api.ApiException;
import com.hsmibot.house.service.HouseAccess;
import com.hsmibot.mission.api.MissionDtos;
import com.hsmibot.mission.entity.*;
import com.hsmibot.mission.repository.*;
import com.hsmibot.robot.entity.Robot;
import com.hsmibot.robot.repository.RobotRepository;
import com.hsmibot.mapping.repository.ZoneRepository;
import org.springframework.data.domain.*;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.LocalDateTime;
import java.time.Clock;
import java.time.ZoneOffset;

@Service
public class MissionService {
    private final HouseAccess access;
    private final MissionRepository missions;
    private final RobotRepository robots;
    private final MissionEventRepository events;
    private final ZoneRepository zones;
    private final Clock clock;
    private final com.hsmibot.house.service.HousePolicyService policies;
    private final com.hsmibot.workflow.service.WorkflowService workflows;
    private final com.hsmibot.workflow.repository.WorkflowRepository definitions;
    private final com.hsmibot.mission.execution.MissionExecutionService execution;
    private final tools.jackson.databind.json.JsonMapper json;
    public MissionService(HouseAccess a,MissionRepository m,RobotRepository r,MissionEventRepository e,ZoneRepository z,Clock c,
      com.hsmibot.house.service.HousePolicyService p,com.hsmibot.workflow.service.WorkflowService w,
      com.hsmibot.workflow.repository.WorkflowRepository d,com.hsmibot.mission.execution.MissionExecutionService x,tools.jackson.databind.json.JsonMapper j){
      access=a;missions=m;robots=r;events=e;zones=z;clock=c;policies=p;workflows=w;definitions=d;execution=x;json=j;
    }
    @Transactional public MissionDtos.View create(Long accountId,Long houseId,MissionDtos.Create req){return create(accountId,houseId,req,null);}
    @Transactional public MissionDtos.View create(Long accountId,Long houseId,MissionDtos.Create req,String requestKey){
      access.lock(houseId);var member=access.member(accountId,houseId);
      var robot=robots.findByRobotIdAndHouseHouseId(req.robotId(),houseId).orElseThrow(()->error(404,"ROBOT_NOT_FOUND","Robot không thuộc House."));
      robots.lock(req.robotId()).orElseThrow();
      if(req.workflowId()==null)throw error(400,"WORKFLOW_REQUIRED","Mỗi Mission cần workflowId thuộc House.");
      if(req.targetX()!=null||req.targetY()!=null)throw error(400,"MISSION_PARAMETERS_DENIED","Tọa độ lấy từ Workflow snapshot.");
      if(member.getRole()==com.hsmibot.house.entity.MemberRole.MEMBER&&req.triggerType()!=null&&!"MANUAL".equals(req.triggerType()))throw error(403,"MISSION_PARAMETERS_DENIED","MEMBER chỉ chạy thủ công.");
      if(requestKey!=null&&!requestKey.matches("[A-Za-z0-9_.:-]{1,128}"))throw error(400,"INVALID_REQUEST","Idempotency-Key không hợp lệ.");
      var fingerprint=fingerprint(req);
      if(requestKey!=null){var old=missions.findByRobotRobotIdAndRequestedByAccountIdAndRequestKey(req.robotId(),accountId,requestKey);if(old.isPresent()){if(!fingerprint.equals(old.get().getRequestFingerprint()))throw error(409,"MISSION_REQUEST_KEY_CONFLICT","Khóa đã dùng với nội dung khác.");return view(old.get());}}
      var definition=definitions.findByHouseHouseIdAndWorkflowId(houseId,req.workflowId()).filter(w->!com.hsmibot.workflow.entity.Workflow.hidden(w)).orElseThrow(()->error(404,"WORKFLOW_NOT_FOUND","Workflow không thuộc House."));
      if(definition.getStatus()!=com.hsmibot.workflow.entity.WorkflowStatus.ACTIVE)throw error(409,"WORKFLOW_NOT_ACTIVE","Workflow phải ACTIVE.");
      var snapshot=workflows.get(accountId,houseId,req.workflowId());
      if(snapshot.tasks().stream().flatMap(t->t.steps().stream()).anyMatch(s->"CAPTURE_MEDIA".equals(s.action())))
          throw error(409,"WORKFLOW_ACTION_RETIRED","Workflow still contains CAPTURE_MEDIA; use independent capture requests.");
      var m=new Mission();m.setRobot(robot);m.setRequestedBy(member.getAccount());m.setWorkflow(definition);
      m.setMissionName(req.name());
      m.setTriggerType(req.triggerType()==null?"MANUAL":req.triggerType());m.setStatus("QUEUED");m.setCreatedAt(now());
      m.setExecutionSnapshot(java.util.Map.of("workflow",snapshot));m.setRequestKey(requestKey);m.setRequestFingerprint(fingerprint);
      try{missions.saveAndFlush(m);}
      catch(org.springframework.dao.DataIntegrityViolationException e){
          // PostgreSQL admits one unfinished Mission per Robot (uq_mission_active_robot).
          if(String.valueOf(e.getMostSpecificCause().getMessage()).contains("uq_mission_active_robot"))
              throw error(409,"ROBOT_BUSY","Robot đã có Mission chưa kết thúc.");
          throw e;
      }
      execution.initialize(m,snapshot);return view(m);
    }
    @Transactional(readOnly=true)
    public Page<MissionDtos.View> list(Long accountId, Long houseId, String status, Long robotId, LocalDateTime from, LocalDateTime to, Pageable page) {
        policies.require(accountId,houseId,com.hsmibot.house.service.HousePolicyService.Permission.HISTORY); validateWindow(from,to); validateStatus(status);
        return missions.search(houseId,status,robotId,from,to,page).map(this::view);
    }
    private Mission getAccessible(Long accountId, Long id) { var m=missions.findById(id).orElseThrow(()->notFound()); access.member(accountId,m.getRobot().getHouse().getHouseId()); return m; }
    @Transactional(readOnly=true)
    public MissionDtos.View get(Long accountId, Long id) { var m=getAccessible(accountId,id);policies.require(accountId,m.getRobot().getHouse().getHouseId(),com.hsmibot.house.service.HousePolicyService.Permission.HISTORY);return view(m); }
    public MissionDtos.View transition(Long accountId, Long id, MissionStatus target, String reason) {
        switch(target){
            case RUNNING -> execution.start(accountId,id);
            case CANCELLED -> execution.cancel(accountId,id,reason);
            case PAUSED -> execution.unsupportedControl(accountId,id);
            default -> throw error(409,"MISSION_INVALID_TRANSITION","Trạng thái thực thi chỉ được cập nhật qua Executor.");
        }
        return executionView(accountId,id);
    }
    private MissionDtos.View executionView(Long accountId,Long id){
        // Resolve inside a transaction; control authorization was checked by the execution service.
        return execution.currentView(accountId,id);
    }
    private String fingerprint(MissionDtos.Create req){
        try{return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(json.writeValueAsBytes(req)));}
        catch(java.security.NoSuchAlgorithmException e){throw new IllegalStateException(e);}
    }
    @Transactional
    public MissionDtos.EventView appendEvent(Long accountId, Long id, MissionDtos.Event req) {
        access.lock(missions.houseId(id).orElseThrow(()->notFound()));
        var m=getAccessible(accountId,id);access.owner(accountId,m.getRobot().getHouse().getHouseId()); var existing=events.findByIdempotencyKey(req.idempotencyKey()); if(existing.isPresent()) {
            if(!existing.get().getMission().getMissionId().equals(id))
                throw error(409,"MISSION_EVENT_KEY_CONFLICT","Khóa sự kiện đã được sử dụng cho Mission khác.");
            return eventView(existing.get());
        }
        if(req.zoneId()!=null){ var z=zones.findById(req.zoneId()).orElseThrow(()->notFound()); if(z.getMap()==null || z.getMap().getHouse()==null || !z.getMap().getHouse().getHouseId().equals(m.getRobot().getHouse().getHouseId())) throw notFound(); }
        var e=new MissionEvent(); e.setMission(m); e.setIdempotencyKey(req.idempotencyKey()); e.setEventType(req.eventType()); e.setSeverity(req.severity()); e.setSource(req.source()==null?"ROBOT":req.source());
        e.setTitle(req.title()); e.setDescription(req.description()); e.setDetectedPositionX(req.positionX()); e.setDetectedPositionY(req.positionY()); e.setOccurredAt(req.occurredAt()); e.setEventData(req.eventData());
        if(req.zoneId()!=null)e.setDetectedZone(zones.findById(req.zoneId()).orElseThrow()); events.save(e); return eventView(e);
    }
    @Transactional(readOnly=true)
    public Page<MissionDtos.EventView> eventList(Long accountId, Long houseId, String type, LocalDateTime from, LocalDateTime to, Pageable page) { policies.require(accountId,houseId,com.hsmibot.house.service.HousePolicyService.Permission.HISTORY); validateWindow(from,to); return events.search(houseId,type,from,to,page).map(this::eventView); }
    public MissionDtos.View view(Mission m){return new MissionDtos.View(m.getMissionId(),m.getRobot().getHouse().getHouseId(),m.getRobot().getRobotId(),m.getMissionName(),m.getStatus(),m.getTriggerType(),m.getCreatedAt(),m.getStartedAt(),m.getCompletedAt(),m.getCancelledAt(),m.getErrorMessage());}
    private MissionDtos.EventView eventView(MissionEvent e){return new MissionDtos.EventView(e.getMissionEventId(),e.getMission().getMissionId(),e.getMissionStep()==null?null:e.getMissionStep().getMissionStepId(),e.getEventType(),e.getSeverity(),e.getSource(),e.getTitle(),e.getDescription(),e.getDetectedPositionX(),e.getDetectedPositionY(),e.getDetectedZone()==null?null:e.getDetectedZone().getZoneId(),e.getOccurredAt(),e.getIdempotencyKey());}
    private void validateWindow(LocalDateTime from,LocalDateTime to){if(from!=null&&to!=null&&!from.isBefore(to))throw error(400,"INVALID_REQUEST","from phải trước to.");}
    private void validateStatus(String s){if(s!=null)try{MissionStatus.valueOf(s);}catch(Exception e){throw error(400,"INVALID_REQUEST","status không hợp lệ.");}}
    private LocalDateTime now(){return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);} private ApiException notFound(){return error(404,"MISSION_NOT_FOUND","Không tìm thấy Mission.");}
    private ApiException error(int s,String c,String m){return new ApiException(HttpStatus.valueOf(s),c,m);}
}
