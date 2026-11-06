package com.hsmibot.schedule.service;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import lombok.RequiredArgsConstructor;
import com.hsmibot.mission.service.MissionService;
import com.hsmibot.mission.execution.MissionExecutionService;
import com.hsmibot.mission.api.MissionDtos;
import com.hsmibot.mission.repository.MissionRepository;
import com.hsmibot.schedule.repository.ScheduleRepository;
@Service @RequiredArgsConstructor
public class ScheduledMissionTrigger {
 private final MissionService missions;
 private final MissionExecutionService execution;
 private final MissionRepository repository;

 @Transactional(propagation=Propagation.REQUIRES_NEW)
 public Long trigger(Long owner,Long house,Long robot,Long workflow,Long schedule,String name,String key){
  var created=missions.create(owner,house,new MissionDtos.Create(robot,name,"SCHEDULE",null,null,workflow),key);
  if("QUEUED".equals(created.status())&&!execution.executing(robot)){
   try{execution.releaseQueue(robot);}
   catch(com.hsmibot.common.api.ApiException e){if(!"ROBOT_BUSY".equals(e.code())&&!"MISSION_QUEUE_BLOCKED".equals(e.code()))throw e;}
  }
  return created.id();
 }
}
