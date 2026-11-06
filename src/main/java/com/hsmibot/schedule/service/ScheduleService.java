package com.hsmibot.schedule.service;
import com.hsmibot.common.api.ApiException; import com.hsmibot.house.service.HouseAccess; import com.hsmibot.robot.entity.Robot; import com.hsmibot.robot.repository.RobotRepository; import com.hsmibot.schedule.dto.ScheduleDtos.*; import com.hsmibot.schedule.entity.*; import com.hsmibot.schedule.repository.*; import com.hsmibot.workflow.entity.WorkflowStatus;  import com.hsmibot.workflow.repository.WorkflowRepository; import com.hsmibot.mission.service.MissionService; import org.springframework.data.domain.*; import org.springframework.http.HttpStatus; import org.springframework.scheduling.support.CronExpression; import org.springframework.stereotype.Service; import org.springframework.transaction.annotation.Transactional; import java.time.*; import java.util.*;
@Service
public class ScheduleService {
 private final HouseAccess access; private final ScheduleRepository schedules; private final ScheduleExecutionRepository executions;  private final com.hsmibot.mission.repository.MissionRepository missions; private final ScheduledMissionTrigger trigger; private final WorkflowRepository workflows;  private final RobotRepository robots; private final MissionService runs;
 public ScheduleService(HouseAccess a,ScheduleRepository s,ScheduleExecutionRepository e,WorkflowRepository w,RobotRepository r,MissionService runs,ScheduledMissionTrigger trigger,com.hsmibot.mission.repository.MissionRepository missions){this.missions=missions;this.trigger=trigger;access=a;schedules=s;executions=e;workflows=w;robots=r;this.runs=runs;}
 @Transactional public View create(Long accountId,Long houseId,Write b){access.owner(accountId,houseId); Schedule s=new Schedule(); s.setHouse(access.lock(houseId)); s.setCreatedByAccountId(accountId); apply(s,b,houseId); return view(schedules.save(s));}
 @Transactional(readOnly=true) public Page<View> list(Long accountId,Long houseId,Pageable page){access.member(accountId,houseId);return schedules.findByHouseHouseId(houseId,page).map(this::view);}
 @Transactional(readOnly=true) public View get(Long accountId,Long houseId,Long id){access.member(accountId,houseId);return view(find(houseId,id));}
 @Transactional public View update(Long accountId,Long houseId,Long id,Write b){access.owner(accountId,houseId);Schedule s=find(houseId,id);if("ACTIVE".equals(s.getStatus())&&Boolean.TRUE.equals(s.getEnabled())) throw err(409,"SCHEDULE_ACTIVE_EDIT_DENIED","Tạm dừng lịch trước khi sửa.");apply(s,b,houseId);return view(schedules.save(s));}
 @Transactional public View toggle(Long accountId,Long houseId,Long id,boolean enabled){access.owner(accountId,houseId);Schedule s=find(houseId,id);if(enabled){s.setEnabled(true);s.setStatus("ACTIVE");s.setRetryCount(0);s.setNextRunAt(firstUpcoming(s));}else{s.setEnabled(false);s.setStatus("PAUSED");}return view(schedules.save(s));}
 @Transactional public void delete(Long accountId,Long houseId,Long id){access.owner(accountId,houseId);Schedule s=find(houseId,id);if(executions.findTop100ByScheduleScheduleIdOrderByScheduledAtDesc(id).size()>0)throw err(409,"SCHEDULE_HAS_HISTORY","Lịch đã có history, hãy PAUSED thay vì xóa để giữ audit.");schedules.delete(s);}
 @Transactional(readOnly=true) public List<Execution> history(Long accountId,Long houseId,Long id){access.member(accountId,houseId);find(houseId,id);return executions.findTop100ByScheduleScheduleIdOrderByScheduledAtDesc(id).stream().map(this::execution).toList();}
 private void apply(Schedule s,Write b,Long houseId){String type=upper(b.scheduleType()==null?"CRON":b.scheduleType());String selection=upper(b.robotSelection()==null?"FIXED":b.robotSelection());String tz=b.timezone()==null?"Asia/Ho_Chi_Minh":b.timezone();try{ZoneId.of(tz);}catch(Exception e){throw err(400,"INVALID_TIMEZONE","Timezone phải là IANA ZoneId hợp lệ.");}if(!Set.of("CRON","INTERVAL").contains(type))throw err(400,"INVALID_SCHEDULE_TYPE","scheduleType chỉ nhận CRON hoặc INTERVAL.");if(!"FIXED".equals(selection))throw err(400,"INVALID_ROBOT_SELECTION","robotSelection chỉ nhận FIXED.");if("CRON".equals(type)){if(b.cronExpression()==null||!CronExpression.isValidExpression(b.cronExpression()))throw err(400,"INVALID_CRON","cronExpression không hợp lệ.");}else if(b.repeatInterval()==null)throw err(400,"INVALID_REPEAT_INTERVAL","INTERVAL cần repeatInterval.");if(b.workflowId()==null)throw err(400,"WORKFLOW_REQUIRED","Cần workflowId.");var w=workflows.findByHouseHouseIdAndWorkflowId(houseId,b.workflowId()).orElseThrow(()->err(404,"WORKFLOW_NOT_FOUND","Workflow không thuộc House."));if(w.getStatus()!=WorkflowStatus.ACTIVE)throw err(409,"WORKFLOW_NOT_ACTIVE","Workflow phải ACTIVE.");s.setWorkflow(w);Long robotId=fixedRobot(houseId,b.robotId());s.setScheduleName(b.name());s.setDescription(b.description());s.setScheduleType(type);s.setRobotSelection("FIXED");s.setRobotId(robotId);s.setCronExpression(b.cronExpression());s.setTimezone(tz);s.setStartAt(toUtc(b.startAt(),tz));s.setEndAt(toUtc(b.endAt(),tz));s.setRepeatInterval(b.repeatInterval());s.setEnabled(b.enabled()==null||b.enabled());s.setStatus(s.getEnabled()?"ACTIVE":"PAUSED");s.setMisfirePolicy(upper(b.misfirePolicy()==null?"SKIP":b.misfirePolicy()));if(!Set.of("SKIP","FIRE_NOW").contains(s.getMisfirePolicy()))throw err(400,"INVALID_MISFIRE_POLICY","misfirePolicy chỉ nhận SKIP hoặc FIRE_NOW.");s.setMaxRetries(b.maxRetries()==null?0:b.maxRetries());s.setRetryCount(0);s.setNextRunAt(s.getEnabled()?firstUpcoming(s):null);}
 private static final int CATCH_UP_BATCH=500;
 private static final java.time.Duration GRACE=java.time.Duration.ofMinutes(5);
 private static final java.util.Set<String> BUSY=java.util.Set.of("QUEUED","RUNNING","PAUSED","CANCEL_REQUESTED","RECONCILING");
 @Transactional public void processDue(){for(Schedule s:schedules.lockDue(utcNow(),50))catchUp(s);}
 /** One due slot per pass: expired slots are recorded and skipped, and at most one Mission is created. */
 private void catchUp(Schedule s){
  int budget=CATCH_UP_BATCH;
  while(budget-->0&&s.getNextRunAt()!=null&&!s.getNextRunAt().isAfter(utcNow())){
   LocalDateTime occurrence=s.getNextRunAt();
   if(s.getEndAt()!=null&&occurrence.isAfter(s.getEndAt())){expire(s);break;}
   var existing=executions.findByScheduleScheduleIdAndScheduledAt(s.getScheduleId(),occurrence);
   if(existing.isPresent()){if(waitOrRetry(s,existing.get()))break;continue;}
   if(utcNow().isAfter(occurrence.plus(GRACE))){skip(s,occurrence,"MISFIRE_WINDOW_EXPIRED");if(!advancePast(s,occurrence))break;continue;}
   String blocked=blockReason(s);
   if(blocked!=null){skip(s,occurrence,blocked);if(!advancePast(s,occurrence))break;continue;}
   if(!fire(s,occurrence))break;
  }
  schedules.save(s);
 }
 /** @return true when this slot is finished and later due slots may be visited */
 private boolean fire(Schedule s,LocalDateTime occurrence){
  var x=execution(s,occurrence,"RUNNING",s.getRetryCount()+1,null);executions.saveAndFlush(x);
  try{
   Long missionId=trigger.trigger(s.getHouse().getOwnerAccount().getAccountId(),s.getHouse().getHouseId(),robotId(s),s.getWorkflow().getWorkflowId(),s.getScheduleId(),s.getScheduleName(),x.getIdempotencyKey());
   missions.findById(missionId).orElseThrow().setSchedule(s);x.setMissionId(missionId);
   close(x,"TRIGGERED",null);s.setLastRunAt(occurrence);s.setRetryCount(0);s.setLastError(null);executions.save(x);
   return advancePast(s,occurrence);
  }catch(RuntimeException e){
   String availability=availabilityReason(e);
   if(availability!=null){close(x,"SKIPPED",availability);s.setRetryCount(0);s.setLastError(availability);executions.save(x);return advancePast(s,occurrence);}
   close(x,"FAILED",e.getMessage());executions.save(x);s.setLastError(e.getMessage());
   int attempted=s.getRetryCount()+1;
   if(attempted<=s.getMaxRetries()){s.setRetryCount(attempted);return false;}
   s.setRetryCount(0);return advancePast(s,occurrence);
  }
 }
 /** @return true to stop this poll. A finished row is moved to the next slot before returning false. */
 private boolean waitOrRetry(Schedule s,ScheduleExecution x){
  if(!"FAILED".equals(x.getStatus())||s.getRetryCount()>=s.getMaxRetries())return !advancePast(s,x.getScheduledAt());
  if(x.getCompletedAt()!=null&&utcNow().isBefore(x.getCompletedAt().plusSeconds(60)))return true;
  x.setAttempt(x.getAttempt()+1);x.setStatus("RUNNING");executions.saveAndFlush(x);
  try{
   Long missionId=trigger.trigger(s.getHouse().getOwnerAccount().getAccountId(),s.getHouse().getHouseId(),robotId(s),s.getWorkflow().getWorkflowId(),s.getScheduleId(),s.getScheduleName(),x.getIdempotencyKey());
   missions.findById(missionId).orElseThrow().setSchedule(s);x.setMissionId(missionId);
   close(x,"TRIGGERED",null);s.setLastRunAt(x.getScheduledAt());s.setRetryCount(0);s.setLastError(null);executions.save(x);advancePast(s,x.getScheduledAt());
  }catch(RuntimeException e){
   String availability=availabilityReason(e);
   if(availability!=null){close(x,"SKIPPED",availability);s.setRetryCount(0);s.setLastError(availability);executions.save(x);advancePast(s,x.getScheduledAt());return false;}
   close(x,"FAILED",e.getMessage());executions.save(x);s.setLastError(e.getMessage());
   int attempted=s.getRetryCount()+1;
   if(attempted<=s.getMaxRetries()){s.setRetryCount(attempted);return true;}
   s.setRetryCount(0);advancePast(s,x.getScheduledAt());
  }
  return false;
 }
 private void skip(Schedule s,LocalDateTime occurrence,String reason){executions.save(execution(s,occurrence,"SKIPPED",1,reason));s.setLastError(reason);s.setRetryCount(0);}
 private ScheduleExecution execution(Schedule s,LocalDateTime occurrence,String status,int attempt,String reason){
  var x=new ScheduleExecution();x.setSchedule(s);x.setScheduledAt(occurrence);x.setIdempotencyKey("schedule:"+s.getScheduleId()+":"+occurrence);
  x.setStatus(status);x.setAttempt(attempt);x.setErrorMessage(reason);x.setCreatedAt(utcNow());if(!"RUNNING".equals(status))x.setCompletedAt(utcNow());return x;
 }
 private void close(ScheduleExecution x,String status,String reason){x.setStatus(status);x.setErrorMessage(reason);x.setCompletedAt(utcNow());}
 private String blockReason(Schedule s){
  var robot=resolveRobot(s);if(robot==null||robot.getStatus()==null)return "ROBOT_STATUS_UNKNOWN";
  if("OFFLINE".equals(robot.getStatus()))return "ROBOT_OFFLINE";
  if(!"ONLINE".equals(robot.getStatus()))return "ROBOT_ERROR";
  if(missions.existsByRobotRobotIdAndStatusIn(robot.getRobotId(),BUSY))return "ROBOT_BUSY";
  return null;
 }
 private Long robotId(Schedule s){var robot=resolveRobot(s);if(robot==null)throw err(409,"ROBOT_STATUS_UNKNOWN","Không xác định được Robot.");return robot.getRobotId();}
 private String availabilityReason(RuntimeException e){
  if(!(e instanceof com.hsmibot.common.api.ApiException api))return null;
  return switch(api.code()){case "ROBOT_BUSY"->"ROBOT_BUSY";case "ROBOT_NOT_FOUND","ROBOT_STATUS_UNKNOWN"->"ROBOT_STATUS_UNKNOWN";default->null;};
 }
 /** A stored robot id wins. A legacy row without one uses the only robot of the house. */
 private Long fixedRobot(Long houseId,Long requestedId){
  if(requestedId!=null)return robots.findByRobotIdAndHouseHouseId(requestedId,houseId).orElseThrow(()->err(404,"ROBOT_NOT_FOUND","Robot không thuộc House.")).getRobotId();
  var all=robots.findByHouseHouseIdOrderByRobotId(houseId);
  if(all.isEmpty())throw err(409,"ROBOT_NOT_FOUND","Nhà chưa có Robot.");
  if(all.size()!=1)throw err(409,"ROBOT_NOT_UNIQUE","Nhà phải có đúng một Robot.");
  return all.get(0).getRobotId();
 }
 private Robot resolveRobot(Schedule s){
  Long houseId=s.getHouse().getHouseId();
  if(s.getRobotId()!=null)return robots.findByRobotIdAndHouseHouseId(s.getRobotId(),houseId).orElse(null);
  var all=robots.findByHouseHouseIdOrderByRobotId(houseId);
  return all.size()==1?all.get(0):null;
 }
 private boolean advancePast(Schedule s,LocalDateTime from){
  if(!"ACTIVE".equals(s.getStatus())||!Boolean.TRUE.equals(s.getEnabled()))return false;
  LocalDateTime n=nextFrom(s,from);
  if(n==null||!n.isAfter(from)||(s.getEndAt()!=null&&!n.isBefore(s.getEndAt()))){expire(s);return false;}
  s.setNextRunAt(n);return true;
 }
 private void expire(Schedule s){s.setStatus("EXPIRED");s.setEnabled(false);s.setNextRunAt(null);}
 /** First slot after now, and not before startAt. A past start does not recreate missed slots. */
 private LocalDateTime firstUpcoming(Schedule s){
  LocalDateTime now=utcNow();
  LocalDateTime cursor=s.getStartAt()!=null&&s.getStartAt().isAfter(now)?s.getStartAt().minusSeconds(1):now;
  LocalDateTime next=nextFrom(s,cursor);
  if(next!=null&&s.getEndAt()!=null&&!next.isBefore(s.getEndAt()))return null;
  return next;
 }
 private LocalDateTime nextFrom(Schedule s,LocalDateTime utc){ZoneId z=ZoneId.of(s.getTimezone());if("INTERVAL".equals(s.getScheduleType()))return utc.plusSeconds(s.getRepeatInterval());LocalDateTime local=utc.atZone(ZoneOffset.UTC).withZoneSameInstant(z).toLocalDateTime();LocalDateTime next=CronExpression.parse(s.getCronExpression()).next(local);return next==null?null:next.atZone(z).withZoneSameInstant(ZoneOffset.UTC).toLocalDateTime();}
 private LocalDateTime toUtc(LocalDateTime v,String tz){return v==null?null:v.atZone(ZoneId.of(tz)).withZoneSameInstant(ZoneOffset.UTC).toLocalDateTime();}private LocalDateTime utcNow(){return LocalDateTime.now(ZoneOffset.UTC);}private String upper(String v){return v==null?null:v.toUpperCase(Locale.ROOT);}private Schedule find(Long h,Long id){return schedules.findByHouseHouseIdAndScheduleId(h,id).orElseThrow(()->err(404,"SCHEDULE_NOT_FOUND","Không tìm thấy Schedule trong House."));}
 private View view(Schedule s){return new View(s.getScheduleId(),s.getHouse().getHouseId(),s.getWorkflow()==null?null:s.getWorkflow().getWorkflowId(),s.getRobotId(),s.getScheduleName(),s.getDescription(),s.getScheduleType(),s.getRobotSelection(),s.getTimezone(),s.getStartAt(),s.getEndAt(),s.getRepeatInterval(),s.getCronExpression(),s.getEnabled(),s.getStatus(),s.getMisfirePolicy(),s.getMaxRetries(),s.getRetryCount(),s.getNextRunAt(),s.getLastRunAt(),s.getLastError());}private Execution execution(ScheduleExecution x){return new Execution(x.getExecutionId(),x.getSchedule().getScheduleId(),x.getScheduledAt(),x.getMissionId(),x.getIdempotencyKey(),x.getStatus(),x.getAttempt(),x.getErrorMessage(),x.getCreatedAt(),x.getCompletedAt());}private ApiException err(int s,String c,String m){return new ApiException(HttpStatus.valueOf(s),c,m);}
}
