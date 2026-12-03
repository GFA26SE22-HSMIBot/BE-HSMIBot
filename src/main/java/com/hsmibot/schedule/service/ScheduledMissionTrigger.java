package com.hsmibot.schedule.service;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import lombok.RequiredArgsConstructor;
import com.hsmibot.mission.service.MissionService;
import com.hsmibot.mission.execution.MissionExecutionService;
import com.hsmibot.mission.api.MissionDtos;
import com.hsmibot.mission.repository.MissionRepository;
import com.hsmibot.house.service.HouseAccess;
import com.hsmibot.robot.repository.RobotRepository;
import com.hsmibot.robot.service.RobotModeGuard;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Set;
@Service @RequiredArgsConstructor
public class ScheduledMissionTrigger {
 private final MissionService missions;
 private final MissionExecutionService execution;
 private final MissionRepository repository;
 private final HouseAccess houses;
 private final RobotRepository robots;
 private final RobotModeGuard modes;
 private final Clock clock;
 private static final Set<String> OCCUPIED = Set.of("QUEUED","RUNNING","PAUSED","CANCEL_REQUESTED","RECONCILING");

 @Transactional(propagation=Propagation.REQUIRES_NEW)
 public Long trigger(Long owner,Long house,Long robot,Long workflow,Long schedule,String name,String key){
  return trigger(owner, house, robot, workflow, name, key, null);
 }

 @Transactional(propagation=Propagation.REQUIRES_NEW)
 public Long trigger(Long owner,Long house,Long robot,Long workflow,String name,String key,LocalDateTime deadline){
  houses.lock(house);
  var current = robots.lock(robot).filter(r -> r.getHouse() != null && house.equals(r.getHouse().getHouseId()))
      .orElseThrow(() -> HouseAccess.error(409,"ROBOT_STATUS_UNKNOWN","Không xác định được Robot."));
  var previous = repository.findByRobotRobotIdAndRequestedByAccountIdAndRequestKey(robot, owner, key);
  if (previous.isPresent()) return previous.get().getMissionId();
  if (deadline != null && !LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC).isBefore(deadline))
   throw HouseAccess.error(409,"SCHEDULE_TRIGGER_WINDOW_EXPIRED","Đã hết thời gian kích hoạt lượt này.");
  if (!"ONLINE".equals(current.getStatus())) {
   String code = current.getStatus() == null ? "ROBOT_STATUS_UNKNOWN"
       : "OFFLINE".equals(current.getStatus()) ? "ROBOT_OFFLINE" : "ROBOT_ERROR";
   throw HouseAccess.error(409,code,"Robot không sẵn sàng.");
  }
  if (repository.existsByRobotRobotIdAndStatusIn(robot, OCCUPIED))
   throw HouseAccess.error(409,"ROBOT_BUSY","Robot đã có Mission chưa kết thúc.");
  modes.requireNavigation(robot);
  var created=missions.create(owner,house,new MissionDtos.Create(robot,name,"SCHEDULE",null,null,workflow),key);
  if ("QUEUED".equals(created.status())) {
   execution.releaseQueue(robot);
   if ("QUEUED".equals(repository.findById(created.id()).orElseThrow().getStatus())) {
    modes.requireNavigation(robot);
    throw HouseAccess.error(409,"ROBOT_BUSY","Chưa thể bắt đầu Mission trên Robot.");
   }
  }
  return created.id();
 }
}
