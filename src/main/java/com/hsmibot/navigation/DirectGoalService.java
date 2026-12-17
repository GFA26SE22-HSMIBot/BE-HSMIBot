package com.hsmibot.navigation;

import com.hsmibot.account.entity.Account;
import com.hsmibot.house.entity.House;
import com.hsmibot.house.service.HouseAccess;
import com.hsmibot.house.service.HousePolicyService;
import com.hsmibot.mission.entity.Mission;
import com.hsmibot.mission.execution.MissionExecutionService;
import com.hsmibot.mission.repository.*;
import com.hsmibot.navigation.NavigationDtos.*;
import com.hsmibot.robot.repository.RobotRepository;
import com.hsmibot.robot.service.RobotModeGuard;
import com.hsmibot.robot.service.TeleopService;
import com.hsmibot.workflow.dto.WorkflowDtos.*;
import com.hsmibot.workflow.entity.*;
import com.hsmibot.workflow.mqtt.MqttSettings;
import com.hsmibot.workflow.repository.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import static com.hsmibot.house.service.HouseAccess.error;

/**
 * A Direct Goal is a one-step NAVIGATE/MOVE_TO_POINT Mission created and started in one transaction, so the usual
 * Mission exclusivity, WORKFLOW dispatch, COMMAND_ACK window, CANCEL and STEP_RESULT handling apply unchanged.
 * Its source is one hidden system Workflow per House; a failed start leaves no QUEUED Mission behind.
 */
@Service
public class DirectGoalService {
 public static final String TRIGGER="DIRECT_GOAL";
 private static final List<String> BUSY=java.util.stream.Stream.concat(java.util.stream.Stream.of("QUEUED"),MissionExecutionService.EXECUTING.stream()).toList();
 private static final java.util.regex.Pattern CODE=java.util.regex.Pattern.compile("[A-Z0-9_]{1,80}");
 private final HouseAccess access; private final HousePolicyService policies; private final MissionRepository missions; private final MissionStepRepository missionSteps;
 private final RobotRepository robots; private final WorkflowRepository workflows; private final WorkflowTaskRepository tasks;
 private final TaskStepRepository steps; private final MissionExecutionService execution; private final TeleopService teleop;
 private final MapGoalValidator goals; private final MqttSettings mqtt; private final JsonMapper json; private final Clock clock;
 private final TransactionTemplate reads; private final RobotModeGuard modes;
 private final com.hsmibot.house.service.HouseNavigationSpeedService speeds;
 public DirectGoalService(HouseAccess access,HousePolicyService policies,MissionRepository missions,MissionStepRepository missionSteps,RobotRepository robots,
   WorkflowRepository workflows,WorkflowTaskRepository tasks,TaskStepRepository steps,MissionExecutionService execution,
   TeleopService teleop,MapGoalValidator goals,MqttSettings mqtt,JsonMapper json,Clock clock,PlatformTransactionManager tm,RobotModeGuard modes,
   com.hsmibot.house.service.HouseNavigationSpeedService speeds){
  this.access=access;this.policies=policies;this.modes=modes;this.missions=missions;this.missionSteps=missionSteps;this.robots=robots;this.workflows=workflows;this.tasks=tasks;
  this.steps=steps;this.execution=execution;this.teleop=teleop;this.goals=goals;this.mqtt=mqtt;this.json=json;this.clock=clock;
  this.speeds=speeds;
  reads=new TransactionTemplate(tm);reads.setReadOnly(true);
 }

 /** Lock order House -> Robot -> Mission (start) -> Command, the same as Mission creation and start. */
 @Transactional public DirectGoalView create(Long accountId,Long houseId,Long robotId,DirectGoalRequest req,String requestKey){
  access.lock(houseId);var member=access.member(accountId,houseId);
  policies.require(accountId,houseId,HousePolicyService.Permission.MISSION_RUN);
  var robot=robots.findByRobotIdAndHouseHouseId(robotId,houseId).orElseThrow(()->error(404,"ROBOT_NOT_FOUND","Robot không thuộc House."));
  robots.lock(robotId).orElseThrow();
  if(requestKey!=null&&!requestKey.matches("[A-Za-z0-9_.:-]{1,128}"))throw error(400,"INVALID_REQUEST","Idempotency-Key không hợp lệ.");
  int timeout=req.timeoutSeconds()==null?600:req.timeoutSeconds();
  double houseSpeed=speeds.resolve(houseId).normalMaxLinear();
  double speed=req.maxSpeed()==null?houseSpeed:req.maxSpeed();
  if(timeout<1||timeout>600)throw error(400,"INVALID_REQUEST","timeoutSeconds phải 1..600.");
  if(!(speed>0&&speed<=0.25))throw error(400,"INVALID_REQUEST","maxSpeed phải trong (0, 0.25].");
  speed=Math.min(speed,houseSpeed);
  var fingerprint=fingerprint(req,timeout,speed);
  if(requestKey!=null){var old=missions.findByRobotRobotIdAndRequestedByAccountIdAndRequestKey(robotId,accountId,requestKey);
   if(old.isPresent()){if(!directGoal(old.get())||!fingerprint.equals(old.get().getRequestFingerprint()))throw error(409,"MISSION_REQUEST_KEY_CONFLICT","Khóa đã dùng với nội dung khác.");return view(old.get());}}
  var goal=goals.validate(houseId,robotId,req.mapId(),req.x(),req.y(),req.yaw());
  if(missions.existsByRobotRobotIdAndStatusIn(robotId,BUSY))throw error(409,"ROBOT_BUSY","Robot đang có Mission chờ hoặc đang chạy.");
  if(teleop.controlActive(robotId))throw error(409,"TELEOP_ACTIVE","Robot đang được điều khiển Teleop.");
  modes.requireNavigation(robotId);
  if(!mqtt.isEnabled()||!Objects.equals(mqtt.getRobotDatabaseId(),robotId))throw error(503,"ROBOT_EXECUTION_UNAVAILABLE","Chưa cấu hình MQTT cho Robot này.");
  var workflow=systemWorkflow(member.getHouse(),member.getAccount());
  var task=tasks.findByWorkflowWorkflowIdOrderBySequenceNo(workflow.getWorkflowId()).getFirst();
  var step=steps.findByWorkflowTaskWorkflowTaskIdOrderBySequenceNo(task.getWorkflowTaskId()).getFirst();
  var target=new LinkedHashMap<String,Object>();target.put("mapId",goal.map().getMapId());target.put("x",goal.x());target.put("y",goal.y());target.put("yaw",goal.yaw());
  var config=new LinkedHashMap<String,Object>();config.put("schemaVersion",1);config.put("target",target);config.put("maxSpeed",speed);
  var stepView=new StepView(step.getTaskStepId(),step.getStepName(),"NAVIGATE","MOVE_TO_POINT",step.getDescription(),1,timeout,0,0,DefinitionStatus.ENABLED,config,Map.of(),Map.of());
  var snapshot=new WorkflowView(workflow.getWorkflowId(),houseId,workflow.getWorkflowKey(),workflow.getVersionNo(),null,workflow.getWorkflowName(),
    workflow.getDescription(),workflow.getStatus(),false,Map.of(),null,null,workflow.getCreatedAt(),workflow.getUpdatedAt(),
    List.of(new TaskView(task.getWorkflowTaskId(),task.getTaskName(),task.getTaskType(),task.getDescription(),1,true,DefinitionStatus.ENABLED,List.of(stepView))),null);
  var record=new LinkedHashMap<String,Object>(target);record.put("timeoutSeconds",timeout);record.put("maxSpeed",speed);
  var m=new Mission();m.setRobot(robot);m.setRequestedBy(member.getAccount());m.setWorkflow(workflow);
  m.setMissionName(String.format(Locale.ROOT,"Direct Goal (%.2f, %.2f)",goal.x(),goal.y()));m.setTriggerType(TRIGGER);
  m.setTargetPositionX(BigDecimal.valueOf(goal.x()));m.setTargetPositionY(BigDecimal.valueOf(goal.y()));
  m.setStatus("QUEUED");m.setCreatedAt(now());m.setExecutionSnapshot(Map.of("workflow",snapshot,"directGoal",record));
  m.setRequestKey(requestKey);m.setRequestFingerprint(fingerprint);
  missions.saveAndFlush(m);execution.initialize(m,snapshot);
  // Same transaction: if the start is refused the Mission row rolls back instead of waiting in the queue.
  execution.start(accountId,m.getMissionId());
  return view(m);
 }
 @Transactional(readOnly=true) public DirectGoalView get(Long accountId,Long houseId,Long robotId,Long missionId){
  access.member(accountId,houseId);robot(houseId,robotId);return view(find(houseId,robotId,missionId));
 }
 @Transactional(readOnly=true) public DirectGoalView current(Long accountId,Long houseId,Long robotId){
  access.member(accountId,houseId);robot(houseId,robotId);
  return view(missions.findFirstByRobotRobotIdAndWorkflowWorkflowTypeOrderByMissionIdDesc(robotId,Workflow.SYSTEM_DIRECT_GOAL).orElseThrow(DirectGoalService::notFound));
 }
 /** Same rules as Mission cancel: MEMBER only its own goal; a dispatched goal waits for the Robot's terminal result. */
 public DirectGoalView cancel(Long accountId,Long houseId,Long robotId,Long missionId,String reason){
  reads.executeWithoutResult(s->{access.member(accountId,houseId);policies.require(accountId,houseId,HousePolicyService.Permission.MISSION_RUN);robot(houseId,robotId);find(houseId,robotId,missionId);});
  execution.cancel(accountId,missionId,reason);
  return reads.execute(s->view(find(houseId,robotId,missionId)));
 }

 /** The House row is locked by the caller, so two first goals cannot create two system Workflows. */
 private Workflow systemWorkflow(House house,Account account){
  var existing=workflows.findFirstByHouseHouseIdAndWorkflowTypeOrderByWorkflowIdAsc(house.getHouseId(),Workflow.SYSTEM_DIRECT_GOAL);
  if(existing.isPresent())return existing.get();
  var now=now();var w=new Workflow();w.setHouse(house);w.setWorkflowKey(UUID.randomUUID());w.setVersionNo(1);
  w.setWorkflowName("Direct Goal (hệ thống)");w.setDescription("Nguồn Mission nội bộ cho Direct Goal; không hiển thị hoặc chỉnh sửa.");
  w.setWorkflowType(Workflow.SYSTEM_DIRECT_GOAL);w.setStatus(WorkflowStatus.ACTIVE);w.setTemplate(false);w.setVariableContract(Map.of());
  w.setCreatedBy(account);w.setCreatedAt(now);w=workflows.saveAndFlush(w);
  var t=new WorkflowTask();t.setWorkflow(w);t.setTaskName("Direct Goal");t.setTaskType("SEQUENCE");t.setSequenceNo(1);t.setRequired(true);
  t.setStatus(DefinitionStatus.ENABLED);t.setCreatedAt(now);t=tasks.saveAndFlush(t);
  var s=new TaskStep();s.setWorkflowTask(t);s.setSequenceNo(1);s.setStepName("Đi tới điểm đích");s.setStepType("NAVIGATE");s.setAction("MOVE_TO_POINT");
  s.setStatus(DefinitionStatus.ENABLED);s.setStaticConfig(Map.of("schemaVersion",1,"directGoal",true));s.setInputContract(Map.of());s.setOutputMapping(Map.of());
  s.setTimeoutSeconds(600);s.setRetryCount(0);s.setRetryDelaySeconds(0);s.setCreatedAt(now);steps.saveAndFlush(s);
  return w;
 }
 private void robot(Long houseId,Long robotId){robots.findByRobotIdAndHouseHouseId(robotId,houseId).orElseThrow(()->error(404,"ROBOT_NOT_FOUND","Robot không thuộc House."));}
 private Mission find(Long houseId,Long robotId,Long missionId){
  return missions.findInHouse(missionId,houseId).filter(m->m.getRobot().getRobotId().equals(robotId)&&directGoal(m)).orElseThrow(DirectGoalService::notFound);
 }
 private static boolean directGoal(Mission m){return m.getWorkflow()!=null&&Workflow.SYSTEM_DIRECT_GOAL.equals(m.getWorkflow().getWorkflowType());}
 DirectGoalView view(Mission m){
  var goal=m.getExecutionSnapshot()==null||!(m.getExecutionSnapshot().get("directGoal") instanceof Map<?,?> g)?Map.of():g;
  var code=missionSteps.ordered(m.getMissionId()).stream().map(com.hsmibot.mission.entity.MissionStep::getErrorMessage)
    .filter(e->e!=null&&CODE.matcher(e).matches()).findFirst().orElse(null);
  return new DirectGoalView(m.getMissionId(),m.getRobot().getHouse().getHouseId(),m.getRobot().getRobotId(),
    goal.get("mapId") instanceof Number id?id.longValue():null,number(goal.get("x")),number(goal.get("y")),number(goal.get("yaw")),
    m.getStatus(),goalStatus(m.getStatus()),code,m.getErrorMessage(),m.getCreatedAt(),m.getStartedAt(),m.getCompletedAt());
 }
 static String goalStatus(String missionStatus){
  return switch(missionStatus){
   case "QUEUED"->"PENDING";case "RUNNING","PAUSED"->"RUNNING";case "CANCEL_REQUESTED"->"CANCELING";case "RECONCILING"->"RECONCILING";
   case "COMPLETED"->"SUCCEEDED";case "FAILED"->"FAILED";case "CANCELLED"->"CANCELED";default->"RECONCILING";
  };
 }
 private static double number(Object v){return v instanceof Number n?n.doubleValue():0;}
 private String fingerprint(DirectGoalRequest req,int timeout,double speed){
  var body=new LinkedHashMap<String,Object>();body.put("kind",TRIGGER);body.put("mapId",req.mapId());body.put("x",req.x());body.put("y",req.y());
  body.put("yaw",req.yaw());body.put("timeoutSeconds",timeout);body.put("maxSpeed",speed);
  try{return HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(json.writeValueAsBytes(body)));}
  catch(java.security.NoSuchAlgorithmException e){throw new IllegalStateException(e);}
 }
 private LocalDateTime now(){return LocalDateTime.ofInstant(clock.instant(),ZoneOffset.UTC);}
 private static com.hsmibot.common.api.ApiException notFound(){return error(404,"DIRECT_GOAL_NOT_FOUND","Không tìm thấy Direct Goal.");}
}
