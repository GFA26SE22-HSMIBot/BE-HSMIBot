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
    private final com.hsmibot.mission.execution.MissionExecutionService execution;
    private final com.hsmibot.mission.execution.WorkflowExecutor executor;
    private final tools.jackson.databind.json.JsonMapper json;
    private final com.hsmibot.house.service.HousePolicyService policies;
    private final com.hsmibot.workflow.library.WorkflowLibraryService library;
    private final com.hsmibot.workflow.repository.WorkflowRepository workflows;
    private final HouseAccess access; private final MissionRepository missions; private final RobotRepository robots;
    private final MissionEventRepository events; private final MissionStatusHistoryRepository history;
    private final ZoneRepository zones; private final Clock clock;
    public MissionService(HouseAccess access, MissionRepository missions, RobotRepository robots, MissionEventRepository events,
                          MissionStatusHistoryRepository history, ZoneRepository zones, Clock clock, com.hsmibot.house.service.HousePolicyService policies, com.hsmibot.workflow.library.WorkflowLibraryService library, com.hsmibot.workflow.repository.WorkflowRepository workflows, com.hsmibot.mission.execution.MissionExecutionService execution, com.hsmibot.mission.execution.WorkflowExecutor executor, tools.jackson.databind.json.JsonMapper json) {
        this.execution=execution;this.executor=executor;this.json=json;
        this.access=access; this.missions=missions; this.robots=robots; this.events=events; this.history=history; this.zones=zones; this.clock=clock;this.policies=policies;this.library=library;this.workflows=workflows;
    }
    @Transactional(readOnly=true)
    public java.util.List<MissionDtos.RobotSummaryView> listRobots(Long accountId, Long houseId) {
        access.member(accountId, houseId);
        return robots.findByHouseHouseIdOrderByRobotIdAsc(houseId).stream()
            .map(r -> new MissionDtos.RobotSummaryView(
                r.getRobotId(), houseId, r.getRobotName(), r.getSerialNumber(), r.getModel(),
                r.getStatus(), r.getBatteryLevel(),
                r.getCurrentMap() == null ? null : r.getCurrentMap().getMapId(),
                r.getCurrentZone() == null ? null : r.getCurrentZone().getZoneId(),
                r.getLastSeenAt()
            )).toList();
    }
    @Transactional
    public MissionDtos.View create(Long accountId, Long houseId, MissionDtos.Create req) { return create(accountId,houseId,req,null); }
    @Transactional
    public MissionDtos.View create(Long accountId, Long houseId, MissionDtos.Create req,String requestKey) {
        access.lock(houseId);
        var member=access.member(accountId,houseId);
        if(member.getRole()==com.hsmibot.house.entity.MemberRole.MEMBER && req.bindingId()==null)throw error(403,"BINDING_REQUIRED","MEMBER chỉ được tạo Mission qua Binding được phép.");
        if(member.getRole()==com.hsmibot.house.entity.MemberRole.MEMBER && (req.targetX()!=null || req.targetY()!=null || (req.triggerType()!=null && !"MANUAL".equals(req.triggerType()))))throw error(403,"MISSION_PARAMETERS_DENIED","MEMBER không được ghi đè tọa độ hoặc nguồn kích hoạt của Binding.");
        Robot robot=robots.findByRobotIdAndHouseHouseId(req.robotId(),houseId).orElseThrow(() -> error(404,"ROBOT_NOT_FOUND","Robot không thuộc nhà này."));
        robots.lock(req.robotId()).orElseThrow();
        if(requestKey!=null && !requestKey.matches("[A-Za-z0-9_.:-]{1,128}"))throw error(400,"INVALID_REQUEST","Idempotency-Key cần 1..128 ký tự chữ, số, _, ., :, -.");
        String fingerprint=fingerprint(req);
        if(requestKey!=null){
            var replay=missions.findByRobotRobotIdAndRequestedByAccountIdAndRequestKey(req.robotId(),accountId,requestKey);
            if(replay.isPresent()){
                if(!fingerprint.equals(replay.get().getRequestFingerprint()))throw error(409,"MISSION_REQUEST_KEY_CONFLICT","Idempotency-Key đã dùng với nội dung khác.");
                return view(replay.get());
            }
        }
        java.util.Map<String,Object> snapshot=null;
        com.hsmibot.workflow.library.HouseWorkflowBinding binding=null;
        if(req.bindingId()!=null){
            if(req.targetX()!=null||req.targetY()!=null)throw error(400,"MISSION_PARAMETERS_DENIED","Mission qua Binding không được ghi đè tọa độ.");
            binding=library.executable(accountId,houseId,req.bindingId());
            snapshot=execution.validateSnapshot(houseId,req.robotId(),library.snapshot(accountId,houseId,binding));
        }
        execution.requireFree(req.robotId());
        var m=new Mission(); m.setRobot(robot); m.setRequestedBy(member.getAccount()); m.setMissionName(req.name()); m.setMissionType(req.type());
        m.setPriority(req.priority()==null?0:req.priority()); m.setTriggerType(req.triggerType()==null?"MANUAL":req.triggerType());
        m.setTargetPositionX(req.targetX()); m.setTargetPositionY(req.targetY()); m.setStatus(MissionStatus.QUEUED.name());
        if(binding!=null){m.setBindingId(binding.getBindingId());m.setWorkflow(workflows.findById(binding.getWorkflowId()).orElseThrow());m.setMissionType(m.getWorkflow().getWorkflowType());m.setExecutionSnapshot(snapshot);m.setExecutionRunId(java.util.UUID.randomUUID().toString());}
        m.setRequestKey(requestKey);m.setRequestFingerprint(fingerprint);
        m.setCreatedAt(now()); missions.saveAndFlush(m); if(binding!=null)execution.initialize(m); record(m,null,MissionStatus.QUEUED.name(),"MISSION_CREATED","ACCOUNT",accountId); return view(m);
    }
    @Transactional(readOnly=true)
    public Page<MissionDtos.View> list(Long accountId, Long houseId, String status, Long robotId, LocalDateTime from, LocalDateTime to, Pageable page) {
        return list(accountId, houseId, status, null, robotId, from, to, page);
    }
    @Transactional(readOnly=true)
    public Page<MissionDtos.View> list(Long accountId, Long houseId, String status, String search, Long robotId, LocalDateTime from, LocalDateTime to, Pageable page) {
        policies.require(accountId,houseId,com.hsmibot.house.service.HousePolicyService.Permission.HISTORY); validateWindow(from,to); validateStatus(status);
        return missions.search(houseId,status,search,robotId,from,to,page).map(this::view);
    }
    private Mission getAccessible(Long accountId, Long id) { var m=missions.findById(id).orElseThrow(()->notFound()); access.member(accountId,m.getRobot().getHouse().getHouseId()); return m; }
    @Transactional(readOnly=true)
    public MissionDtos.View get(Long accountId, Long id) { var m=getAccessible(accountId,id);policies.require(accountId,m.getRobot().getHouse().getHouseId(),com.hsmibot.house.service.HousePolicyService.Permission.HISTORY);return view(m); }
    public MissionDtos.View transition(Long accountId, Long id, MissionStatus target, String reason) {
        switch(target){
            case RUNNING -> executor.start(accountId,id);
            case CANCELLED -> executor.cancel(accountId,id,reason);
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
    public Page<MissionDtos.EventView> eventList(Long accountId, Long houseId, String type, LocalDateTime from, LocalDateTime to, Pageable page) {
        return eventList(accountId, houseId, type, null, null, from, to, page);
    }
    @Transactional(readOnly=true)
    public Page<MissionDtos.EventView> eventList(Long accountId, Long houseId, String type, String severity, Long missionId, LocalDateTime from, LocalDateTime to, Pageable page) {
        policies.require(accountId,houseId,com.hsmibot.house.service.HousePolicyService.Permission.HISTORY); validateWindow(from,to);
        return events.search(houseId,type,severity,missionId,from,to,page).map(this::eventView);
    }
    @Transactional(readOnly=true)
    public Page<MissionDtos.HistoryView> history(Long accountId, Long id, Pageable page) { var m=getAccessible(accountId,id); policies.require(accountId,m.getRobot().getHouse().getHouseId(),com.hsmibot.house.service.HousePolicyService.Permission.HISTORY);return history.findByMissionMissionIdOrderByOccurredAtDesc(m.getMissionId(),page).map(h->new MissionDtos.HistoryView(h.getHistoryId(),id,h.getFromStatus(),h.getToStatus(),h.getReason(),h.getSource(),h.getChangedBy()==null?null:h.getChangedBy().getAccountId(),h.getOccurredAt(),h.getCreatedAt())); }
    private void record(Mission m,String from,String to,String reason,String source,Long accountId){var h=new MissionStatusHistory();h.setMission(m);h.setFromStatus(from);h.setToStatus(to);h.setReason(reason);h.setSource(source);h.setChangedBy(accountId==null?null:access.account(accountId));h.setOccurredAt(now());h.setCreatedAt(now());history.save(h);}
    public MissionDtos.View view(Mission m){return new MissionDtos.View(m.getMissionId(),m.getRobot().getHouse().getHouseId(),m.getRobot().getRobotId(),m.getMissionName(),m.getMissionType(),m.getPriority(),m.getStatus(),m.getTriggerType(),m.getCreatedAt(),m.getStartedAt(),m.getCompletedAt(),m.getCancelledAt(),m.getErrorMessage());}
    private MissionDtos.EventView eventView(MissionEvent e){return new MissionDtos.EventView(e.getMissionEventId(),e.getMission().getMissionId(),e.getMissionStep()==null?null:e.getMissionStep().getMissionStepId(),e.getEventType(),e.getSeverity(),e.getSource(),e.getTitle(),e.getDescription(),e.getDetectedPositionX(),e.getDetectedPositionY(),e.getDetectedZone()==null?null:e.getDetectedZone().getZoneId(),e.getOccurredAt(),e.getIdempotencyKey());}
    private void validateWindow(LocalDateTime from,LocalDateTime to){if(from!=null&&to!=null&&!from.isBefore(to))throw error(400,"INVALID_REQUEST","from phải trước to.");}
    private void validateStatus(String s){
        if(s!=null && !s.isBlank()){
            try{
                for(String part : s.split(",")){
                    String trimmed = part.trim();
                    if(!trimmed.isEmpty()) MissionStatus.valueOf(trimmed);
                }
            }catch(Exception e){throw error(400,"INVALID_REQUEST","status không hợp lệ.");}
        }
    }
    private LocalDateTime now(){return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);} private ApiException notFound(){return error(404,"MISSION_NOT_FOUND","Không tìm thấy Mission.");}
    private ApiException error(int s,String c,String m){return new ApiException(HttpStatus.valueOf(s),c,m);}
}
