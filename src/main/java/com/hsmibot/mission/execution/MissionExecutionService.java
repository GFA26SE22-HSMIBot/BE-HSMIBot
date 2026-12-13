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
 private static final org.slf4j.Logger timingLog=org.slf4j.LoggerFactory.getLogger(MissionExecutionService.class);
 /** Monotonic durations for one start; log only after the containing transaction commits. */
 private static final class StartTiming {
  final Long missionId;final String source;final long entered=System.nanoTime();
  long houseLocked,robotLocked,missionLocked,validated,routeStarted,routeFinished,prepared;
  StartTiming(Long id,String source){missionId=id;this.source=source;}
  static long ms(long from,long to){return from==0||to==0?-1:java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(to-from);}
  void committed(String status){long committed=System.nanoTime();timingLog.info(
   "mission_start_timing missionId={} source={} outcome=COMMITTED status={} committedAtEpochMs={} entryToHouseMs={} houseToRobotMs={} robotToMissionMs={} missionToValidationMs={} routeMs={} routeToPreparedMs={} preparedToCommitMs={} totalMs={}",
   missionId,source,status,System.currentTimeMillis(),ms(entered,houseLocked),ms(houseLocked,robotLocked),
   ms(robotLocked,missionLocked),ms(missionLocked,validated),ms(routeStarted,routeFinished),
   ms(routeFinished,prepared),ms(prepared,committed),ms(entered,committed));}
  void rejected(RuntimeException e){timingLog.info("mission_start_timing missionId={} source={} outcome=REJECTED reason={} elapsedMs={}",
   missionId,source,e.getClass().getSimpleName(),ms(entered,System.nanoTime()));}
 }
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
 private final com.hsmibot.realtime.HouseRealtimePublisher realtime;
 private final com.hsmibot.safety.service.SafetyEvaluationService safety;
 private final MissionMediaCleanupWorker cleanupWorker;
 private final com.hsmibot.robot.service.RobotModeGuard modes;
 private final com.hsmibot.mapping.service.ActiveMaps activeMaps;
 private final com.hsmibot.robot.service.TeleopService teleop;
 private final org.springframework.beans.factory.ObjectProvider<com.hsmibot.workflow.mqtt.MqttMediaCoordinator> mediaCoordinator;
 private final com.hsmibot.mission.route.MissionRoutePlanner routes;
 private final org.springframework.beans.factory.ObjectProvider<com.hsmibot.robot.service.RobotTelemetryService> telemetry;
 private final org.springframework.context.ApplicationEventPublisher events;
 /** Robot limits for one WORKFLOW message (full_protocol): 32 commands, 32768 bytes; headroom for the envelope. */
 /** The broker drops any message above 4096 bytes (message_size_limit, ops/mqtt/broker/mosquitto.conf) and disconnects
  * the publisher, so one WORKFLOW message (wrapper included) must stay under it; the rest goes in the next batch. */
 /** Generous slack on every Robot step's delivery window: the Gateway refuses a step whose expiresAt leaves less than
  * its computed budget, so exact budgets fail on any small delay. A stuck step still ends at its own timeout. */
 public static final int DELIVERY_SLACK_SECONDS=300;
 static final int WORKFLOW_MAX_COMMANDS=32, WORKFLOW_WRAPPER_BYTES=120, WORKFLOW_BUDGET_BYTES=4096-WORKFLOW_WRAPPER_BYTES, COMMAND_ENVELOPE_BYTES=300;
 /** A start pose older than this is not trusted for route-plan start checks. */
 static final int START_POSE_MAX_AGE_MS=5000;
 private static final Set<String> TERMINAL=Set.of("COMPLETED","FAILED","CANCELLED");
 private static final Set<String> STEP_DONE=Set.of("COMPLETED","FAILED","CANCELLED","SKIPPED");
 /** A Mission the Robot has already been given. QUEUED waits its turn and does not occupy the Robot. */
 public static final List<String> EXECUTING=List.of("RUNNING","PAUSED","CANCEL_REQUESTED","RECONCILING");
 private LocalDateTime now(){return LocalDateTime.ofInstant(clock.instant(),ZoneOffset.UTC);}
 public boolean executing(Long robotId){return missions.existsByRobotRobotIdAndStatusIn(robotId,EXECUTING);}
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
  return lock(id,null);
 }
 private Mission lock(Long id,StartTiming timing){
  access.lock(missions.houseId(id).orElseThrow(()->error(404,"MISSION_NOT_FOUND","Không tìm thấy Mission.")));
  if(timing!=null)timing.houseLocked=System.nanoTime();
  robots.lock(missions.findById(id).orElseThrow().getRobot().getRobotId()).orElseThrow();
  if(timing!=null)timing.robotLocked=System.nanoTime();
  var mission=missions.lock(id).orElseThrow();
  if(timing!=null)timing.missionLocked=System.nanoTime();
  return mission;
 }
 private void control(Long accountId,Mission m){
  control(accountId,m,false);
 }
 private void control(Long accountId,Mission m,boolean allowTeleopCancel){
  Long houseId=m.getRobot().getHouse().getHouseId();
  var member=access.member(accountId,houseId);
  if(member.getRole()==MemberRole.OWNER) return;
  if(m.getRequestedBy()==null||!accountId.equals(m.getRequestedBy().getAccountId()))
   throw error(403,"MISSION_CONTROL_DENIED","MEMBER chỉ điều khiển Mission do mình tạo.");
  boolean isVoice="VOICE_COMMAND".equals(m.getTriggerType())||"VOICE_TTS".equals(m.getTriggerType());
  boolean permitted=isVoice
   ?(policies.hasPermission(accountId,houseId,HousePolicyService.Permission.ROBOT_COMMAND)
     ||policies.hasPermission(accountId,houseId,HousePolicyService.Permission.MISSION_RUN))
   :(policies.hasPermission(accountId,houseId,HousePolicyService.Permission.MISSION_RUN)
     ||(allowTeleopCancel&&policies.hasPermission(accountId,houseId,HousePolicyService.Permission.TELEOP)));
  if(!permitted) throw error(403,"HOUSE_POLICY_DENIED","Chính sách House không cho phép thao tác này.");
 }
 /** Validates every enabled step before anything runs, then executes them in order (Task, then Step sequence). */
 public void start(Long accountId,Long id){
  var timing=new StartTiming(id,"API");
  try{startTimed(accountId,id,timing);}catch(RuntimeException e){timing.rejected(e);throw e;}
 }
 private void startTimed(Long accountId,Long id,StartTiming timing){
  var m=lock(id,timing);control(accountId,m);
  if(!"QUEUED".equals(m.getStatus()))throw error(409,"MISSION_INVALID_TRANSITION","Chỉ bắt đầu Mission QUEUED.");
  if(executing(m.getRobot().getRobotId()))throw error(409,"ROBOT_BUSY","Robot đang chạy Mission khác.");
  modes.requireNavigation(m.getRobot().getRobotId());
  var head=missions.findFirstByRobotRobotIdAndStatusOrderByCreatedAtAscMissionIdAsc(m.getRobot().getRobotId(),"QUEUED");
  if(head.isEmpty()||!id.equals(head.get().getMissionId()))throw error(409,"MISSION_QUEUE_BLOCKED","Mission này chưa tới lượt.");
  run(m,timing);
  org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
   new org.springframework.transaction.support.TransactionSynchronization(){@Override public void afterCommit(){timing.committed(m.getStatus());}});
 }
 /** Starts the oldest QUEUED Mission once the Robot is idle. A Mission that cannot start is failed and the next one is tried. */
 public void releaseQueue(Long robotId){
  // Mapping mode leaves the queue QUEUED instead of failing it; an explicit start is refused meanwhile.
  if(executing(robotId)||blockedByMode(robotId))return;
  var head=missions.findFirstByRobotRobotIdAndStatusOrderByCreatedAtAscMissionIdAsc(robotId,"QUEUED");
  if(head.isEmpty())return;
  var timing=new StartTiming(head.get().getMissionId(),"QUEUE");
  var m=lock(head.get().getMissionId(),timing);
  if(!"QUEUED".equals(m.getStatus())||executing(robotId))return;
  try{run(m,timing);}
  catch(com.hsmibot.common.api.ApiException e){timing.rejected(e);if("QUEUED".equals(m.getStatus()))finish(m,"FAILED",e.getMessage());return;}
  org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
   new org.springframework.transaction.support.TransactionSynchronization(){@Override public void afterCommit(){timing.committed(m.getStatus());}});
 }
 private boolean blockedByMode(Long robotId){
  try{modes.requireNavigation(robotId);return false;}catch(com.hsmibot.common.api.ApiException e){return true;}
 }
 private void run(Mission m,StartTiming timing){
  Long id=m.getMissionId();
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
  // Map identity before anything is sent: a workflow bound to another Map never runs on the Active Map.
  boolean navigation=robotSteps.stream().anyMatch(v->robot(v).navigation());
  activeMaps.requireMission(m,navigation);
  if(!robotSteps.isEmpty()&&(!mqtt.isEnabled()||!Objects.equals(mqtt.getRobotDatabaseId(),m.getRobot().getRobotId())))
   throw error(503,"ROBOT_EXECUTION_UNAVAILABLE","Chưa cấu hình MQTT cho Robot này.");
  if(!robotSteps.isEmpty())configurations.requireIdleConfiguration(m.getRobot().getRobotId());
  if(timing!=null){timing.validated=System.nanoTime();timing.routeStarted=timing.validated;}
  // The Mission Route Plan: every navigation target in order with the Zone rules, validated and frozen before anything moves.
  if(navigation){
   var planned=routes.plan(activeMaps.forMission(m),id,m.getWorkflow()==null?null:m.getWorkflow().getWorkflowId(),
     enabled.stream().map(s->new com.hsmibot.mission.route.MissionRoutePlanner.PlanStep(s.getMissionStepId(),view(s))).toList(),
     startPose(m),com.hsmibot.mission.route.MissionRoutePlanner.FROZEN);
   if(!planned.valid()){
    var first=planned.issues().getFirst();
    throw error(409,first.code(),String.join(" ",planned.issues().stream().map(com.hsmibot.mission.route.RoutePlan.Issue::message).distinct().limit(5).toList()));
   }
   m.setRoutePlan(com.hsmibot.mission.route.RoutePlans.store(json,planned.plan()));
  }
  if(timing!=null)timing.routeFinished=System.nanoTime();
  // Resolve every robot target now: a missing endpoint must fail before the robot moves at all.
  for(var v:robotSteps)robot(v).command(m,v);
  prepareMissionMap(m,robotSteps,navigation);
  teleop.missionStarting(m.getRobot().getRobotId());
  m.setStatus("RUNNING");m.setStartedAt(now());
  realtime.missionStatus(m);
  advance(m);
  if(timing!=null)timing.prepared=System.nanoTime();
 }
 private void prepareMissionMap(Mission m,List<StepView> robotSteps,boolean navigation){
  if(robotSteps.isEmpty()||com.hsmibot.workflow.entity.Workflow.hidden(m.getWorkflow()))return;
  if(!navigation&&activeMaps.find(m.getRobot().getHouse().getHouseId()).isEmpty())return;
  var map=activeMaps.forMission(m);
  if(!navigation)activeMaps.requireRobotOn(m.getRobot().getRobotId(),map);
  var hash=activeMaps.imageSha256(map);
  if(hash==null){
   if(!navigation)return;
   throw error(409,"LOCALIZATION_MAP_MISMATCH","Không xác minh được bản đồ để Robot tự định vị.");
  }
  if(telemetry.getObject().navigationFaulted(m.getRobot().getRobotId()))
   throw error(409,"NAVIGATION_NOT_READY","Robot đang dừng an toàn. Kiểm tra Robot trước khi bắt đầu nhiệm vụ.");
  var context=json.readTree(m.getContextJson()==null||m.getContextJson().isBlank()?"{}":m.getContextJson());
  if(!(context instanceof tools.jackson.databind.node.ObjectNode object))throw new IllegalStateException("Invalid Mission context");
  object.putObject("missionMap").put("key",map.getRobotMapKey()).put("sha256",hash);
  m.setContextJson(object.toString());
 }

 private StepView view(MissionStep s){return json.readValue(s.getInputData(),StepView.class);}
 private com.hsmibot.mission.route.MissionRoutePlanner.StartPose startPose(Mission m){
  var status=telemetry.getObject().liveStatus(m.getRobot().getRobotId());
  var pose=status==null?null:status.pose();
  if(pose==null||!"map".equals(pose.frameId())||pose.ageMs()==null||pose.ageMs()>START_POSE_MAX_AGE_MS)return null;
  return new com.hsmibot.mission.route.MissionRoutePlanner.StartPose(pose.x(),pose.y());
 }
 private RobotStepHandler robot(StepView v){return (RobotStepHandler)handlers.require(v.stepType(),v.action());}
 /**
  * Runs steps strictly in order. Backend steps run inline; the first Robot step sends every remaining
  * Robot step at once (one WORKFLOW message) and later Robot results continue from here.
  */
 private void advance(Mission m){
  while("RUNNING".equals(m.getStatus())){
   var next=steps.ordered(m.getMissionId()).stream().filter(s->!STEP_DONE.contains(s.getStatus())).findFirst();
   if(next.isEmpty()){finish(m,"COMPLETED",null);return;}
   var s=next.get();
   if(!"PENDING".equals(s.getStatus())){
    // The Robot has not reported this step yet; it is the one running now.
    if(Set.of("QUEUED","DISPATCHED").contains(s.getStatus()))realtime.step(m,s,"mission.step.started");
    return;
   }
   var v=view(s);var h=handlers.require(v.stepType(),v.action());
   if(h instanceof RobotStepHandler){if(dispatchWorkflow(m)){realtime.step(m,s,"mission.step.started");return;}continue;}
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
 /**
  * One GatewayCommand per remaining Robot step, in execution order; MqttOutbox sends them together.
  * A CHECK_IF ends the batch: it needs the earlier results, and the steps after it are sent once it has run.
  * A queued step waits on the Robot for the earlier ones, so each delivery window adds up the earlier ones.
  * MOVE_TO_POINT contributes a fixed 60s ACK window, not a travel limit. After ACK the Backend does not
  * cancel that step when expiresAt passes.
  * A step that can no longer be prepared (e.g. its Endpoint was removed after start) also ends the batch, so the earlier
  * steps still run; it fails when it is reached. This often runs inside a Robot-result transaction, which must still
  * commit: returns false when the first step failed and was settled.
  */
 private boolean dispatchWorkflow(Mission m){
  var base=now();long offset=0;boolean first=true;int count=0,bytes=0;
  for(var s:steps.ordered(m.getMissionId())){
   if(!"PENDING".equals(s.getStatus()))continue;
   var v=view(s);
   if("CHECK_IF".equals(v.action()))break;
   if(!(handlers.require(v.stepType(),v.action()) instanceof RobotStepHandler r))continue;
   RobotStepHandler.Command cmd;
   try{
    // Re-checked per batch: a Mission must not continue on an Active Map that is not its workflow's Map.
    if(first&&com.hsmibot.mapping.service.ActiveMaps.boundMapId(m)!=null)activeMaps.forMission(m);
    cmd=r.prepare(m,s,v);
   }
   catch(com.hsmibot.common.api.ApiException e){
    if(!first)break;
    if(!settle(m,s,"FAILED",null,e.getMessage()))finish(m,"FAILED",e.getMessage());
    return false;
   }
   // A full WORKFLOW message ends the batch like a CHECK_IF; the rest is sent once these steps have reported.
   int size=cmd.payload().getBytes(java.nio.charset.StandardCharsets.UTF_8).length+COMMAND_ENVELOPE_BYTES;
   if(!first&&(count>=WORKFLOW_MAX_COMMANDS||bytes+size>WORKFLOW_BUDGET_BYTES))break;
   first=false;offset+=cmd.expirySeconds()+DELIVERY_SLACK_SECONDS;count++;bytes+=size;
   var c=new GatewayCommand();c.setRobot(m.getRobot());c.setMissionStep(s);c.setCommandKey("mission-step:"+s.getMissionStepId());
   c.setAction(r.wireAction());c.setStatus("QUEUED");c.setCreatedAt(base);c.setPayload(cmd.payload());c.setExpiresAt(base.plusSeconds(offset));
   commands.saveAndFlush(c);s.setStatus("QUEUED");
  }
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
 @org.springframework.transaction.annotation.Transactional(propagation=org.springframework.transaction.annotation.Propagation.NEVER)
 public void cancel(Long accountId,Long id,String reason){
  var coordinator=mediaCoordinator.getObject();
  coordinator.forMission(id,()->{coordinator.requireNoUnresolvedOperations(id);cancelLocked(accountId,id,reason);return null;});
 }
 private void cancelLocked(Long accountId,Long id,String reason){
  var m=lock(id);control(accountId,m,true);
  if(reason!=null&&reason.length()>500)throw error(400,"INVALID_REQUEST","Lý do tối đa 500 ký tự.");
  if(TERMINAL.contains(m.getStatus()))throw error(409,"MISSION_INVALID_TRANSITION","Mission đã kết thúc.");
  m.setCancelRequestedAt(now());m.setErrorMessage(reason);
  if(commands.forMission(id).stream().anyMatch(c->c.getAttempts()>0&&!"ACKED".equals(c.getStatus()))){
   // UI stays CANCEL_REQUESTED until the Robot stops and reports; CANCEL is published immediately.
   m.setStatus("CANCEL_REQUESTED");
   cancelOutstanding(m);
  }else finish(m,"CANCELLED",reason);
 }
 /** Unsent commands are dropped; sent ones get a CANCEL after commit (the Robot ignores it for finished steps). */
 private void cancelOutstanding(Mission m){
  for(var c:commands.forMission(m.getMissionId())){
   if("QUEUED".equals(c.getStatus())){c.setStatus("CANCELED");releaseReservedMedia(c);}
   else if(c.getAttempts()>0&&Set.of("DELIVERED","RECEIVED").contains(c.getStatus()))cancels.afterCommit(c.getCommandId(),contract.cancel(c));
  }
 }
 /** Media reserved for a Robot step that will never run (capture, person evidence or patrol images) can never become AVAILABLE. */
 public void releaseReservedMedia(GatewayCommand c){
  cleanupWorker.release(c);
 }
 public void unsupportedControl(Long accountId,Long id){control(accountId,lock(id));throw error(409,"MISSION_PAUSE_UNSUPPORTED","Chưa hỗ trợ pause/resume Robot.");}
 /** Genuine Robot terminal evidence for the step's command; a RUNNING Mission continues with its next step. */
 public void complete(MissionStep s,String wireStatus,String output,String errorMessage){
  var m=s.getMissionTask().getMission();
  // A long MOVE_TO_POINT must not leave the next step's delivery window already in the past.
  keepLaterDeadlines(m);
  // User cancel wins every Robot failure (CANCELED_BY_BACKEND or a stop-induced graph/authority loss).
  // A genuine SUCCEEDED result can still win the race and complete the Mission.
  boolean canceled="FAILED".equals(wireStatus)&&"CANCEL_REQUESTED".equals(m.getStatus());
  var status=canceled?"CANCELLED":"SUCCEEDED".equals(wireStatus)?"COMPLETED":"FAILED";
  // DOCK travelled as MOVE_TO_POINT: record what was reached, and that charging was not observed.
  if("COMPLETED".equals(status)&&"DOCK".equals(s.getAction()))
   output=DockHandler.output(json,String.valueOf(StepChecks.config(view(s)).get("dockEndpointKey")));
  // Keep the Robot wire error on the step (Direct Goal errorCode); Mission reason stays the operator text.
  boolean cont=settle(m,s,status,output,errorMessage);
  boolean preparationFailed="FAILED".equals(status)&&("NAVIGATION_NOT_READY".equals(errorMessage)
      ||errorMessage!=null&&errorMessage.startsWith("LOCALIZATION_"));
  if(!canceled&&!preparationFailed) safety.afterStep(s);
  if(!cont||preparationFailed){finish(m,status,canceled?m.getErrorMessage():errorMessage);return;}
  if("RUNNING".equals(m.getStatus())){advance(m);return;}
  // A final-step success still wins a cancel race; otherwise nothing further is dispatched.
  if(steps.ordered(m.getMissionId()).stream().allMatch(x->STEP_DONE.contains(x.getStatus())))finish(m,"COMPLETED",null);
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
 /** True when an earlier MOVE_TO_POINT in this Mission is still accepted or in flight. Later steps wait for it. */
 public boolean blockedByOpenMove(Long missionId,Long commandId){
  return commands.forMission(missionId).stream().anyMatch(c->c.getCommandId()<commandId
    &&"MOVE_TO_POINT".equals(c.getAction())&&Set.of("QUEUED","DELIVERED","RECEIVED").contains(c.getStatus()));
 }
 /**
  * Each later command keeps its own delivery budget, measured from the previous command's original
  * expiresAt. Budgets are not execution timeouts and are only pushed forward once an earlier step has
  * actually finished.
  */
 private void keepLaterDeadlines(Mission m){
  LocalDateTime previous=null;var now=now();
  for(var c:commands.forMission(m.getMissionId())){
   var original=c.getExpiresAt();
   long budget=previous==null?Math.max(1,java.time.Duration.between(c.getCreatedAt(),original).getSeconds())
     :Math.max(1,java.time.Duration.between(previous,original).getSeconds());
   if(Set.of("QUEUED","DELIVERED","RECEIVED").contains(c.getStatus())){
    var floor=now.plusSeconds(budget);if(original.isBefore(floor))c.setExpiresAt(floor);
   }
   previous=original;
  }
 }
 public void expire(GatewayCommand c){
  c.setStatus("EXPIRED");var s=c.getMissionStep();var m=s.getMissionTask().getMission();
  if(TERMINAL.contains(m.getStatus())){releaseReservedMedia(c);return;} // a step the Robot dropped after the Mission ended
  if(c.getAttempts()==0)finish(m,"CANCELLED","Command hết hạn trước khi gửi.");
  else{s.setStatus("RECONCILING");s.setErrorMessage("Command hết hạn; chưa có bằng chứng Robot kết thúc.");m.setStatus("RECONCILING");m.setErrorMessage(s.getErrorMessage());realtime.missionStatus(m);}
 }
 private void finish(Mission m,String status,String message){
  m.setStatus(status);m.setErrorMessage(message);m.setCompletedAt(now());if("CANCELLED".equals(status))m.setCancelledAt(now());
  realtime.missionStatus(m);
  cancelOutstanding(m); // the Robot still holds the rest of the workflow
  for(var s:steps.ordered(m.getMissionId()))if(!STEP_DONE.contains(s.getStatus())){s.setStatus("CANCELLED".equals(status)?"CANCELLED":"SKIPPED");s.setCompletedAt(now());}
  if("COMPLETED".equals(status)){settleTasks(m);safety.onMissionCompleted(m);releaseQueue(m.getRobot().getRobotId());return;}
  for(var t:tasks.findByMissionMissionIdOrderBySequenceNo(m.getMissionId()))if(!STEP_DONE.contains(t.getStatus())){t.setStatus(status);t.setCompletedAt(now());}
  releaseQueue(m.getRobot().getRobotId());
  if("FAILED".equals(status)&&message!=null&&com.hsmibot.workflow.mqtt.MqttContract.NAVIGATION_OBSTACLE_ERRORS.contains(message)){
   Long stepId=steps.ordered(m.getMissionId()).stream().filter(x->"FAILED".equals(x.getStatus())&&message.equals(x.getErrorMessage()))
     .map(MissionStep::getMissionStepId).findFirst().orElse(null);
   events.publishEvent(new MissionNavigationFailedEvent(m.getMissionId(),stepId,message));
  }
 }
 @Transactional(readOnly=true) public com.hsmibot.mission.api.MissionDtos.View currentView(Long accountId,Long id){
  var m=missions.findWithHouse(id).orElseThrow(()->error(404,"MISSION_NOT_FOUND","Không tìm thấy Mission."));control(accountId,m);
  return new com.hsmibot.mission.api.MissionDtos.View(m.getMissionId(),m.getRobot().getHouse().getHouseId(),m.getRobot().getRobotId(),m.getMissionName(),m.getStatus(),m.getTriggerType(),m.getCreatedAt(),m.getStartedAt(),m.getCompletedAt(),m.getCancelledAt(),m.getErrorMessage());
 }
 @Schema(description="Step của Mission; input là definition snapshot, output là kết quả robot")
 public record StepDetail(Long id,Long taskId,Integer sequenceNo,String type,String action,String status,String inputData,String outputData,String errorMessage,LocalDateTime startedAt,LocalDateTime completedAt){}
 @Schema(description="Một lần thực thi Workflow, định danh duy nhất là missionId")
 public record TaskDetail(Long id,String name,Integer sequenceNo,String status){}
 public record Detail(Long missionId,String status,Map<String,Object> snapshot,String context,List<TaskDetail> tasks,List<StepDetail> steps){}
 @Transactional(readOnly=true) public Detail detail(Long accountId,Long id){return detail(accountId,id,true);}
 @Transactional(readOnly=true) public Detail detail(Long accountId,Long id,boolean includeSnapshot){
  String status; String context; Map<String,Object> snapshot=null;
  if(includeSnapshot){
   var m=missions.findWithHouse(id).orElseThrow(()->error(404,"MISSION_NOT_FOUND","Không tìm thấy Mission."));
   policies.require(accountId,m.getRobot().getHouse().getHouseId(),HousePolicyService.Permission.HISTORY);
   status=m.getStatus(); context=m.getContextJson(); snapshot=m.getExecutionSnapshot();
  }else{
   var h=missions.findExecutionHeader(id).orElseThrow(()->error(404,"MISSION_NOT_FOUND","Không tìm thấy Mission."));
   policies.require(accountId,h.houseId(),HousePolicyService.Permission.HISTORY);
   status=h.status(); context=h.contextJson();
  }
  return new Detail(id,status,snapshot,context,tasks.findByMissionMissionIdOrderBySequenceNo(id).stream().map(t->new TaskDetail(t.getMissionTaskId(),t.getTaskName(),t.getSequenceNo(),t.getStatus())).toList(),steps.ordered(id).stream().map(s->new StepDetail(s.getMissionStepId(),s.getMissionTask().getMissionTaskId(),s.getSequenceNo(),s.getStepType(),s.getAction(),s.getStatus(),s.getInputData(),s.getOutputData(),s.getErrorMessage(),s.getStartedAt(),s.getCompletedAt())).toList());
 }
}
