package com.hsmibot.mission.execution;

import com.hsmibot.house.entity.MemberRole;
import com.hsmibot.house.service.*;
import com.hsmibot.mission.entity.*;
import com.hsmibot.mission.repository.*;
import com.hsmibot.robot.repository.RobotRepository;
import com.hsmibot.workflow.dto.WorkflowDtos.*;
import com.hsmibot.workflow.entity.*;
import com.hsmibot.workflow.repository.*;
import com.hsmibot.workflow.mqtt.MqttSettings;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;
import java.time.*;
import java.util.*;
import static com.hsmibot.house.service.HouseAccess.error;

/** Mission is the only execution aggregate. Lock order: House -> Robot -> Mission -> Command. */
@Service @RequiredArgsConstructor @Transactional
public class MissionExecutionService {
 private final HouseAccess access;
 private final HousePolicyService policies;
 private final MissionRepository missions;
 private final RobotRepository robots;
 private final MissionTaskRepository tasks;
 private final MissionStepRepository steps;
 private final WorkflowTaskRepository definitions;
 private final TaskStepRepository definitionSteps;
 private final GatewayCommandRepository commands;
 private final MqttSettings mqtt;
 private final JsonMapper json;
 private final Clock clock;
 private final StepHandlerRegistry handlers;
 private final com.hsmibot.configsync.service.ConfigurationSyncService configurations;
 private final com.hsmibot.workflow.mqtt.MqttContract contract;
 private final com.hsmibot.workflow.mqtt.MqttCancelPublisher cancels;
 // Lazy: the lease depends on MqttCommandService, which depends on this service.
 private final org.springframework.beans.factory.ObjectProvider<com.hsmibot.workflow.mqtt.NavigationLease> lease;
 private final org.springframework.beans.factory.ObjectProvider<MissionNavigationArming> arming;
 private final com.hsmibot.realtime.HouseRealtimePublisher realtime;
 private static final Set<String> TERMINAL=Set.of("COMPLETED","FAILED","CANCELLED");
 private static final Set<String> STEP_DONE=Set.of("COMPLETED","FAILED","CANCELLED","SKIPPED");
 public static final List<String> ACTIVE=List.of("QUEUED","RUNNING","PAUSED","CANCEL_REQUESTED","RECONCILING");
 private LocalDateTime now(){return LocalDateTime.ofInstant(clock.instant(),ZoneOffset.UTC);}
 public void requireFree(Long robotId){
  robots.lock(robotId).orElseThrow(()->error(404,"ROBOT_NOT_FOUND","Không tìm thấy Robot."));
  if(missions.existsByRobotRobotIdAndStatusIn(robotId,ACTIVE))throw error(409,"ROBOT_BUSY","Robot có Mission đang chờ, chạy hoặc cần đối soát.");
 }
 public void initialize(Mission m,WorkflowView workflow){
  for(var def:workflow.tasks()){
   var task=new MissionTask();task.setMission(m);task.setWorkflowTask(definitions.getReferenceById(def.taskId()));
   task.setTaskName(def.name());task.setTaskType(def.taskType());task.setSequenceNo(def.sequenceNo());
   task.setStatus(def.status()==DefinitionStatus.ENABLED?"PENDING":"SKIPPED");task.setInputData(json.writeValueAsString(def));tasks.save(task);
   for(var d:def.steps()){
    var s=new MissionStep();s.setMissionTask(task);s.setTaskStep(definitionSteps.getReferenceById(d.stepId()));
    s.setSequenceNo(d.sequenceNo());s.setStepType(d.stepType());s.setAction(d.action());s.setRetryCount(0);
    s.setStatus("PENDING".equals(task.getStatus())&&d.status()==DefinitionStatus.ENABLED?"PENDING":"SKIPPED");
    s.setInputData(json.writeValueAsString(d));steps.save(s);
   }
  }
 }
 public Mission lock(Long id){
  access.lock(missions.houseId(id).orElseThrow(()->error(404,"MISSION_NOT_FOUND","Không tìm thấy Mission.")));
  robots.lock(missions.findById(id).orElseThrow().getRobot().getRobotId()).orElseThrow();
  return missions.lock(id).orElseThrow();
 }
 private void control(Long accountId,Mission m){
  var member=access.member(accountId,m.getRobot().getHouse().getHouseId());
  if(member.getRole()!=MemberRole.OWNER&&(m.getRequestedBy()==null||!accountId.equals(m.getRequestedBy().getAccountId())))
   throw error(403,"MISSION_CONTROL_DENIED","MEMBER chỉ điều khiển Mission do mình tạo.");
 }
 /** Validates every enabled step before anything runs, then executes them in order (Task, then Step sequence). */
 public void start(Long accountId,Long id){
  var m=lock(id);control(accountId,m);
  if(!"QUEUED".equals(m.getStatus()))throw error(409,"MISSION_INVALID_TRANSITION","Chỉ bắt đầu Mission QUEUED.");
  var enabled=steps.ordered(id).stream().filter(s->"PENDING".equals(s.getStatus())).toList();
  if(enabled.isEmpty())throw error(409,"WORKFLOW_NOT_EXECUTABLE","Mission không có Step thực thi.");
  var views=enabled.stream().map(this::view).toList();
  var robotSteps=new ArrayList<StepView>();
  for(var v:views){
   var h=handlers.find(v.stepType(),v.action()).orElseThrow(()->error(409,"WORKFLOW_ACTION_NOT_EXECUTABLE","Chưa có handler thực thi: "+v.stepType()+"/"+v.action()+" (Step '"+v.name()+"')."));
   var problems=h.validate(v,views);
   if(!problems.isEmpty())throw error(409,"WORKFLOW_STATIC_CONFIG_INVALID","Step '"+v.name()+"': "+problems.getFirst());
   if(h instanceof RobotStepHandler)robotSteps.add(v);
  }
  if(!robotSteps.isEmpty()&&(!mqtt.isEnabled()||!Objects.equals(mqtt.getRobotDatabaseId(),m.getRobot().getRobotId())))
   throw error(503,"ROBOT_EXECUTION_UNAVAILABLE","Chưa cấu hình MQTT cho Robot này.");
  if(robotSteps.stream().anyMatch(v->robot(v).navigation())&&!mqtt.navigationAuthorized())
   throw error(409,"NAVIGATION_DISABLED","Điều hướng MQTT chưa được cấp quyền có thời hạn.");
  if(!robotSteps.isEmpty())configurations.requireIdleConfiguration(m.getRobot().getRobotId());
  if(robotSteps.stream().anyMatch(v->robot(v).navigation()))configurations.freezeForNavigation(m);
  // Resolve every robot target now: a missing endpoint must fail before the robot moves at all.
  for(var v:robotSteps)robot(v).command(m,v);
  m.setStatus("RUNNING");m.setStartedAt(now());
  realtime.missionStatus(m);
  advance(m,false);
 }
 private StepView view(MissionStep s){return json.readValue(s.getInputData(),StepView.class);}
 private RobotStepHandler robot(StepView v){return (RobotStepHandler)handlers.require(v.stepType(),v.action());}
 /** Runs backend steps inline until a robot step is dispatched or the Mission ends. */
 private void advance(Mission m,boolean afterRobotResult){
  while("RUNNING".equals(m.getStatus())){
   var next=steps.ordered(m.getMissionId()).stream().filter(s->"PENDING".equals(s.getStatus())).findFirst();
   if(next.isEmpty()){finish(m,"COMPLETED",null);return;}
   var s=next.get();var v=view(s);var h=handlers.require(v.stepType(),v.action());
   if(h instanceof RobotStepHandler r){if(dispatch(m,s,v,r,afterRobotResult))return;continue;}
   var t=s.getMissionTask();if("PENDING".equals(t.getStatus())){t.setStatus("RUNNING");t.setStartedAt(now());}
   s.setStatus("RUNNING");s.setStartedAt(now());realtime.step(m,s,"mission.step.started");
   BackendStepHandler.Outcome outcome;
   try{outcome=((BackendStepHandler)h).execute(s,v,MissionContext.restore(steps.ordered(m.getMissionId()),json));}
   catch(com.hsmibot.common.api.ApiException|IllegalArgumentException e){outcome=BackendStepHandler.Outcome.failure(e.getMessage());}
   String status=outcome.succeeded()?"COMPLETED":"FAILED";
   if(!settle(m,s,status,outcome.output(),outcome.error())){finish(m,status,outcome.error());return;}
   if(outcome.next()!=null)branch(m,s,outcome.next());
  }
 }
 /** Creates the step's GatewayCommand; false when the step could not be dispatched and was settled as FAILED. */
 private boolean dispatch(Mission m,MissionStep s,StepView v,RobotStepHandler r,boolean afterRobotResult){
  RobotStepHandler.Command cmd;
  try{
   if(r.navigation()&&!mqtt.navigationAuthorized())throw error(409,"NAVIGATION_DISABLED","Điều hướng MQTT chưa được cấp quyền có thời hạn.");
   cmd=r.prepare(m,s,v);
  }catch(com.hsmibot.common.api.ApiException e){
   if(!settle(m,s,"FAILED",null,e.getMessage()))finish(m,"FAILED",e.getMessage());
   return false;
  }
  var c=new GatewayCommand();c.setRobot(m.getRobot());c.setMissionStep(s);c.setCommandKey("mission-step:"+s.getMissionStepId());
  c.setAction(s.getAction());c.setStatus("QUEUED");c.setCreatedAt(now());c.setPayload(cmd.payload());c.setExpiresAt(now().plusSeconds(cmd.expirySeconds()));
  commands.saveAndFlush(c);s.setStatus("QUEUED");realtime.step(m,s,"mission.step.started");
  if(!cmd.navigation())return true;
  // A Robot-result transaction must not arm inline: the previous step's lease may still be renewing.
  if(afterRobotResult)arming.getObject().afterCommit(m.getMissionId(),c.getCommandId(),cmd.timeoutSeconds());
  else lease.getObject().start(m.getMissionId(),c.getCommandId(),cmd.timeoutSeconds());
  return true;
 }
 /** Records a step outcome; returns whether the Mission may continue (success, or failure inside a non-required Task). */
 private boolean settle(Mission m,MissionStep s,String status,String output,String errorMessage){
  s.setStatus(status);s.setOutputData(output);s.setErrorMessage(errorMessage);s.setCompletedAt(now());
  if("COMPLETED".equals(status))realtime.step(m,s,"mission.step.completed");
  else if("FAILED".equals(status))realtime.step(m,s,"mission.step.failed");
  var t=s.getMissionTask();if(output!=null)t.setOutputData(output);
  var ctx=json.readValue(m.getContextJson()==null||m.getContextJson().isBlank()?"{}":m.getContextJson(),new tools.jackson.core.type.TypeReference<LinkedHashMap<String,Object>>(){});
  @SuppressWarnings("unchecked") var outputs=ctx.get("steps") instanceof Map<?,?> old?new LinkedHashMap<>((Map<String,Object>)old):new LinkedHashMap<String,Object>();
  outputs.put(s.getMissionStepId().toString(),output==null?"null":output);ctx.put("steps",outputs);m.setContextJson(json.writeValueAsString(ctx));
  if("COMPLETED".equals(status)){settleTasks(m);return true;}
  t.setStatus(status);t.setErrorMessage(errorMessage);t.setCompletedAt(now());
  if(!"FAILED".equals(status)||required(t))return false;
  for(var x:steps.ordered(m.getMissionId()))if(x.getMissionTask().getMissionTaskId().equals(t.getMissionTaskId())&&"PENDING".equals(x.getStatus())){x.setStatus("SKIPPED");x.setCompletedAt(now());}
  return true;
 }
 private boolean required(MissionTask t){
  if(t.getInputData()==null)return true;
  var required=json.readValue(t.getInputData(),TaskView.class).required();
  return required==null||required;
 }
 /** A Task ends once all its steps have: FAILED if any failed, SKIPPED if none ran, otherwise COMPLETED. */
 private void settleTasks(Mission m){
  var all=steps.ordered(m.getMissionId());
  for(var t:tasks.findByMissionMissionIdOrderBySequenceNo(m.getMissionId())){
   if(STEP_DONE.contains(t.getStatus()))continue;
   var own=all.stream().filter(x->x.getMissionTask().getMissionTaskId().equals(t.getMissionTaskId())).toList();
   if(own.stream().anyMatch(x->!STEP_DONE.contains(x.getStatus())))continue;
   t.setStatus(own.stream().anyMatch(x->"FAILED".equals(x.getStatus()))?"FAILED":own.stream().allMatch(x->"SKIPPED".equals(x.getStatus()))?"SKIPPED":"COMPLETED");
   t.setCompletedAt(now());
  }
 }
 /** Applies a CHECK_IF target: skip forward to the named step, complete (END) or fail the Mission. */
 private void branch(Mission m,MissionStep current,String target){
  if(BranchTarget.CONTINUE.equals(target))return;
  if(BranchTarget.FAIL.equals(target)){finish(m,"FAILED","CHECK_IF '"+view(current).name()+"' yêu cầu dừng Mission.");return;}
  var pending=steps.ordered(m.getMissionId()).stream().filter(x->"PENDING".equals(x.getStatus())).toList();
  int index=BranchTarget.END.equals(target)?pending.size():BranchTarget.find(target,pending.stream().map(this::view).toList());
  if(index<0){finish(m,"FAILED","Không tìm thấy Step đích '"+target+"' phía sau CHECK_IF.");return;}
  for(int i=0;i<index;i++){var x=pending.get(i);x.setStatus("SKIPPED");x.setCompletedAt(now());}
  settleTasks(m);
 }
 /** Arms a navigation step queued by a Robot-result transaction; called by {@link MissionNavigationArming}. */
 public void armQueuedNavigation(Long missionId,Long commandId,int timeoutSeconds){
  var m=lock(missionId);var c=commands.lockById(commandId).orElseThrow();
  if(!"RUNNING".equals(m.getStatus())||!"QUEUED".equals(c.getStatus())||c.getAttempts()!=0)return;
  if(!mqtt.navigationAuthorized())throw error(409,"NAVIGATION_DISABLED","Điều hướng MQTT chưa được cấp quyền có thời hạn.");
  lease.getObject().start(missionId,commandId,timeoutSeconds);
 }
 /** The queued navigation was never published; fail its step without any Robot effect. */
 public void navigationNotArmed(Long missionId,Long commandId,String reason){
  var m=lock(missionId);var c=commands.lockById(commandId).orElseThrow();
  if(!"RUNNING".equals(m.getStatus())||!"QUEUED".equals(c.getStatus())||c.getAttempts()!=0)return;
  c.setStatus("CANCELED");
  if(settle(m,c.getMissionStep(),"FAILED",null,reason))advance(m,true);else finish(m,"FAILED",reason);
 }
 public void cancel(Long accountId,Long id,String reason){
  // Authorize, then stop renewal before taking DB locks: the renewal holds its monitor while locking this Mission.
  access.member(accountId,missions.houseId(id).orElseThrow(()->error(404,"MISSION_NOT_FOUND","Không tìm thấy Mission.")));
  lease.getObject().stopMission(id);
  var m=lock(id);control(accountId,m);
  if(reason!=null&&reason.length()>500)throw error(400,"INVALID_REQUEST","Lý do tối đa 500 ký tự.");
  if(TERMINAL.contains(m.getStatus()))throw error(409,"MISSION_INVALID_TRANSITION","Mission đã kết thúc.");
  m.setCancelRequestedAt(now());m.setErrorMessage(reason);
  var cs=commands.forMission(id);
  if(cs.stream().anyMatch(c->c.getAttempts()>0&&!"ACKED".equals(c.getStatus()))){
   // Retain occupancy until genuine terminal evidence; CANCEL only asks the Robot to stop sooner.
   m.setStatus("CANCEL_REQUESTED");
   // Navigation must stop; an evidence capture should stop sampling and uploading early.
   cs.stream().filter(c->c.getAttempts()>0&&"DELIVERED".equals(c.getStatus())&&(com.hsmibot.workflow.mqtt.MqttContract.isNavigation(c)||contract.evidenceRequested(c)))
    .forEach(c->cancels.afterCommit(c.getCommandId(),contract.cancel(c)));
  }else{
   cs.stream().filter(c->"QUEUED".equals(c.getStatus())).forEach(c->c.setStatus("CANCELED"));
   finish(m,"CANCELLED",reason);
  }
 }
 public void unsupportedControl(Long accountId,Long id){control(accountId,lock(id));throw error(409,"MISSION_PAUSE_UNSUPPORTED","Chưa hỗ trợ pause/resume Robot.");}
 /** Genuine Robot terminal evidence for the step's command; a RUNNING Mission continues with its next step. */
 public void complete(MissionStep s,String wireStatus,String output,String errorMessage){
  var m=s.getMissionTask().getMission();
  // Only a requested cancel turns the Robot's CANCELED_BY_BACKEND failure into CANCELLED.
  boolean canceled="FAILED".equals(wireStatus)&&com.hsmibot.workflow.mqtt.MqttContract.CANCELED_BY_BACKEND.equals(errorMessage)
   &&"CANCEL_REQUESTED".equals(m.getStatus());
  var status=canceled?"CANCELLED":"SUCCEEDED".equals(wireStatus)?"COMPLETED":"FAILED";
  if(!settle(m,s,status,output,errorMessage)){finish(m,status,errorMessage);return;}
  if("RUNNING".equals(m.getStatus())){advance(m,true);return;}
  // A final-step success still wins a cancel race; otherwise nothing further is dispatched.
  if(steps.ordered(m.getMissionId()).stream().noneMatch(x->"PENDING".equals(x.getStatus())))finish(m,"COMPLETED",null);
  else if("CANCEL_REQUESTED".equals(m.getStatus()))finish(m,"CANCELLED",m.getErrorMessage());
  else finish(m,"FAILED","Step kết thúc sau đối soát; không tự chạy tiếp các Step còn lại.");
 }
 /**
  * Robot evidence is committed and ACKed; the step stays RUNNING until Backend face analysis completes it.
  * A Mission that is no longer RUNNING (cancel requested, reconciling) settles now without analysis.
  */
 public void awaitAnalysis(MissionStep s,String output){
  if(!"RUNNING".equals(s.getMissionTask().getMission().getStatus())){complete(s,"SUCCEEDED",output,null);return;}
  s.setStatus("RUNNING");s.setOutputData(output);s.setErrorMessage(null);
 }
 /** Completes an analyzed step and continues the Mission; false when it was cancelled or settled meanwhile. */
 public boolean completeAnalysis(Long missionStepId,String output){
  var m=lock(steps.findById(missionStepId).orElseThrow().getMissionTask().getMission().getMissionId());
  var s=steps.findById(missionStepId).orElseThrow();
  if(!"RUNNING".equals(m.getStatus())||!"RUNNING".equals(s.getStatus())||s.getOutputData()==null)return false;
  complete(s,"SUCCEEDED",output,null);
  return true;
 }
 public void expire(GatewayCommand c){
  c.setStatus("EXPIRED");var s=c.getMissionStep();var m=s.getMissionTask().getMission();
  if(c.getAttempts()==0)finish(m,"CANCELLED","Command hết hạn trước khi gửi.");
  else{s.setStatus("RECONCILING");s.setErrorMessage("Command hết hạn; chưa có bằng chứng Robot kết thúc.");m.setStatus("RECONCILING");m.setErrorMessage(s.getErrorMessage());realtime.missionStatus(m);}
 }
 private void finish(Mission m,String status,String message){
  m.setStatus(status);m.setErrorMessage(message);m.setCompletedAt(now());if("CANCELLED".equals(status))m.setCancelledAt(now());
  realtime.missionStatus(m);
  for(var s:steps.ordered(m.getMissionId()))if(!STEP_DONE.contains(s.getStatus())){s.setStatus("CANCELLED".equals(status)?"CANCELLED":"SKIPPED");s.setCompletedAt(now());}
  if("COMPLETED".equals(status)){settleTasks(m);return;}
  for(var t:tasks.findByMissionMissionIdOrderBySequenceNo(m.getMissionId()))if(!STEP_DONE.contains(t.getStatus())){t.setStatus(status);t.setCompletedAt(now());}
 }
 @Transactional(readOnly=true) public com.hsmibot.mission.api.MissionDtos.View currentView(Long accountId,Long id){
  var m=missions.findById(id).orElseThrow(()->error(404,"MISSION_NOT_FOUND","Không tìm thấy Mission."));control(accountId,m);
  return new com.hsmibot.mission.api.MissionDtos.View(m.getMissionId(),m.getRobot().getHouse().getHouseId(),m.getRobot().getRobotId(),m.getMissionName(),m.getMissionType(),m.getPriority(),m.getStatus(),m.getTriggerType(),m.getCreatedAt(),m.getStartedAt(),m.getCompletedAt(),m.getCancelledAt(),m.getErrorMessage());
 }
 @Schema(description="Step của Mission; input là definition snapshot, output là kết quả robot")
 public record StepDetail(Long id,Long taskId,Integer sequenceNo,String type,String action,String status,String inputData,String outputData,String errorMessage,LocalDateTime startedAt,LocalDateTime completedAt){}
 @Schema(description="Một lần thực thi Workflow, định danh duy nhất là missionId")
 public record TaskDetail(Long id,String name,Integer sequenceNo,String status){}
 public record Detail(Long missionId,String status,Map<String,Object> snapshot,String context,List<TaskDetail> tasks,List<StepDetail> steps){}
 @Transactional(readOnly=true) public Detail detail(Long accountId,Long id){
  var m=missions.findById(id).orElseThrow(()->error(404,"MISSION_NOT_FOUND","Không tìm thấy Mission."));
  policies.require(accountId,m.getRobot().getHouse().getHouseId(),HousePolicyService.Permission.HISTORY);
  return new Detail(id,m.getStatus(),m.getExecutionSnapshot(),m.getContextJson(),tasks.findByMissionMissionIdOrderBySequenceNo(id).stream().map(t->new TaskDetail(t.getMissionTaskId(),t.getTaskName(),t.getSequenceNo(),t.getStatus())).toList(),steps.ordered(id).stream().map(s->new StepDetail(s.getMissionStepId(),s.getMissionTask().getMissionTaskId(),s.getSequenceNo(),s.getStepType(),s.getAction(),s.getStatus(),s.getInputData(),s.getOutputData(),s.getErrorMessage(),s.getStartedAt(),s.getCompletedAt())).toList());
 }
}
