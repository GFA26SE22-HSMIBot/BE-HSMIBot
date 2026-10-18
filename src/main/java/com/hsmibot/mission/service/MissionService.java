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
    private final HouseAccess access; private final MissionRepository missions; private final RobotRepository robots;
    private final MissionEventRepository events; private final MissionStatusHistoryRepository history;
    private final ZoneRepository zones; private final MissionStateMachine machine; private final Clock clock;
    public MissionService(HouseAccess access, MissionRepository missions, RobotRepository robots, MissionEventRepository events,
                          MissionStatusHistoryRepository history, ZoneRepository zones, MissionStateMachine machine, Clock clock) {
        this.access=access; this.missions=missions; this.robots=robots; this.events=events; this.history=history; this.zones=zones; this.machine=machine; this.clock=clock;
    }
    @Transactional
    public MissionDtos.View create(Long accountId, Long houseId, MissionDtos.Create req) {
        var member=access.member(accountId,houseId);
        Robot robot=robots.findByRobotIdAndHouseHouseId(req.robotId(),houseId).orElseThrow(() -> error(404,"ROBOT_NOT_FOUND","Robot không thuộc nhà này."));
        var m=new Mission(); m.setRobot(robot); m.setRequestedBy(member.getAccount()); m.setMissionName(req.name()); m.setMissionType(req.type());
        m.setPriority(req.priority()==null?0:req.priority()); m.setTriggerType(req.triggerType()==null?"MANUAL":req.triggerType());
        m.setTargetPositionX(req.targetX()); m.setTargetPositionY(req.targetY()); m.setStatus(MissionStatus.QUEUED.name());
        m.setCreatedAt(now()); missions.save(m); record(m,null,MissionStatus.QUEUED.name(),"MISSION_CREATED","ACCOUNT",accountId); return view(m);
    }
    @Transactional(readOnly=true)
    public Page<MissionDtos.View> list(Long accountId, Long houseId, String status, Long robotId, LocalDateTime from, LocalDateTime to, Pageable page) {
        access.member(accountId,houseId); validateWindow(from,to); validateStatus(status);
        return missions.search(houseId,status,robotId,from,to,page).map(this::view);
    }
    @Transactional(readOnly=true)
    public Mission getAccessible(Long accountId, Long id) { var m=missions.findById(id).orElseThrow(()->notFound()); access.member(accountId,m.getRobot().getHouse().getHouseId()); return m; }
    @Transactional(readOnly=true)
    public MissionDtos.View get(Long accountId, Long id) { return view(getAccessible(accountId,id)); }
    @Transactional
    public MissionDtos.View transition(Long accountId, Long id, MissionStatus target, String reason) {
        var m=getAccessible(accountId,id); machine.require(m.getStatus(),target); var old=m.getStatus(); var t=now(); m.setStatus(target.name());
        if(target==MissionStatus.RUNNING && m.getStartedAt()==null)m.setStartedAt(t); if(target==MissionStatus.COMPLETED)m.setCompletedAt(t); if(target==MissionStatus.CANCELLED)m.setCancelledAt(t);
        if(target==MissionStatus.FAILED)m.setErrorMessage(reason); missions.save(m); record(m,old,target.name(),reason,"ACCOUNT",accountId); return view(m);
    }
    @Transactional
    public MissionDtos.EventView appendEvent(Long accountId, Long id, MissionDtos.Event req) {
        var m=getAccessible(accountId,id); var existing=events.findByIdempotencyKey(req.idempotencyKey()); if(existing.isPresent()) {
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
    public Page<MissionDtos.EventView> eventList(Long accountId, Long houseId, String type, LocalDateTime from, LocalDateTime to, Pageable page) { access.member(accountId,houseId); validateWindow(from,to); return events.search(houseId,type,from,to,page).map(this::eventView); }
    @Transactional(readOnly=true)
    public Page<MissionDtos.HistoryView> history(Long accountId, Long id, Pageable page) { var m=getAccessible(accountId,id); return history.findByMissionMissionIdOrderByOccurredAtDesc(m.getMissionId(),page).map(h->new MissionDtos.HistoryView(h.getHistoryId(),id,h.getFromStatus(),h.getToStatus(),h.getReason(),h.getSource(),h.getChangedBy()==null?null:h.getChangedBy().getAccountId(),h.getOccurredAt(),h.getCreatedAt())); }
    private void record(Mission m,String from,String to,String reason,String source,Long accountId){var h=new MissionStatusHistory();h.setMission(m);h.setFromStatus(from);h.setToStatus(to);h.setReason(reason);h.setSource(source);h.setChangedBy(accountId==null?null:access.account(accountId));h.setOccurredAt(now());h.setCreatedAt(now());history.save(h);}
    public MissionDtos.View view(Mission m){return new MissionDtos.View(m.getMissionId(),m.getRobot().getHouse().getHouseId(),m.getRobot().getRobotId(),m.getMissionName(),m.getMissionType(),m.getPriority(),m.getStatus(),m.getTriggerType(),m.getCreatedAt(),m.getStartedAt(),m.getCompletedAt(),m.getCancelledAt(),m.getErrorMessage());}
    private MissionDtos.EventView eventView(MissionEvent e){return new MissionDtos.EventView(e.getMissionEventId(),e.getMission().getMissionId(),e.getMissionStep()==null?null:e.getMissionStep().getMissionStepId(),e.getEventType(),e.getSeverity(),e.getSource(),e.getTitle(),e.getDescription(),e.getDetectedPositionX(),e.getDetectedPositionY(),e.getDetectedZone()==null?null:e.getDetectedZone().getZoneId(),e.getOccurredAt(),e.getIdempotencyKey());}
    private void validateWindow(LocalDateTime from,LocalDateTime to){if(from!=null&&to!=null&&!from.isBefore(to))throw error(400,"INVALID_REQUEST","from phải trước to.");}
    private void validateStatus(String s){if(s!=null)try{MissionStatus.valueOf(s);}catch(Exception e){throw error(400,"INVALID_REQUEST","status không hợp lệ.");}}
    private LocalDateTime now(){return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);} private ApiException notFound(){return error(404,"MISSION_NOT_FOUND","Không tìm thấy Mission.");}
    private ApiException error(int s,String c,String m){return new ApiException(HttpStatus.valueOf(s),c,m);}
}
