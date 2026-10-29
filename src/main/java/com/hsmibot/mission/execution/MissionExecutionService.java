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
 private final com.hsmibot.mapping.repository.MapRepository maps;
 private final com.hsmibot.mapping.repository.EndpointRepository endpoints;
 private final com.hsmibot.workflow.mqtt.MqttContract contract;
 private final com.hsmibot.workflow.mqtt.MqttCancelPublisher cancels;
 // Lazy: the lease depends on MqttCommandService, which depends on this service.
 private final org.springframework.beans.factory.ObjectProvider<com.hsmibot.workflow.mqtt.NavigationLease> lease;
 private static final Set<String> TERMINAL=Set.of("COMPLETED","FAILED","CANCELLED");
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
 public void start(Long accountId,Long id){
  var m=lock(id);control(accountId,m);
  if(!"QUEUED".equals(m.getStatus()))throw error(409,"MISSION_INVALID_TRANSITION","Chỉ bắt đầu Mission QUEUED.");
  var enabled=steps.ordered(id).stream().filter(s->"PENDING".equals(s.getStatus())).toList();
  if(enabled.isEmpty())throw error(409,"WORKFLOW_NOT_EXECUTABLE","Mission không có Step thực thi.");
  boolean navigation=enabled.size()==1&&isNavigation(enabled.getFirst());
  if(enabled.size()!=1||!(navigation||isWait(enabled.getFirst())))
   throw error(409,"MQTT_SLICE_UNSUPPORTED","MQTT hiện hỗ trợ một Step: CONDITION/WAIT duration_seconds=1 hoặc NAVIGATE/MOVE_TO_POINT.");
  if(!mqtt.isEnabled()||!Objects.equals(mqtt.getRobotDatabaseId(),m.getRobot().getRobotId()))
   throw error(503,"ROBOT_EXECUTION_UNAVAILABLE","Chưa cấu hình MQTT cho Robot này.");
  if(navigation&&!mqtt.navigationAuthorized())
   throw error(409,"NAVIGATION_DISABLED","Điều hướng MQTT chưa được cấp quyền có thời hạn.");
  var s=enabled.getFirst();var d=json.readValue(s.getInputData(),StepView.class);
  var c=new GatewayCommand();c.setRobot(m.getRobot());c.setMissionStep(s);c.setCommandKey("mission-step:"+s.getMissionStepId());
  c.setAction(s.getAction());c.setStatus("QUEUED");c.setCreatedAt(now());
  int timeout=d.timeoutSeconds()==null?120:d.timeoutSeconds();
  if(navigation){
   var input=navigationInput(m,d,timeout);c.setPayload(input.toString());
   // Expiry adds transit margin; the Robot fences its own goal at timeout_seconds.
   c.setExpiresAt(now().plusSeconds(timeout+10L));
  }else{c.setPayload(s.getInputData());c.setExpiresAt(now().plusSeconds(timeout));}
  commands.saveAndFlush(c);
  s.setStatus("QUEUED");m.setStatus("RUNNING");m.setStartedAt(now());
  if(navigation)lease.getObject().start(m.getMissionId(),c.getCommandId(),timeout);
 }
 private boolean isNavigation(MissionStep s){return "NAVIGATE".equals(s.getStepType())&&"MOVE_TO_POINT".equals(s.getAction());}
 /** Resolve the snapshot's endpointKey on the House's READY Map into the Robot's absolute map pose. */
 private tools.jackson.databind.JsonNode navigationInput(Mission m,StepView d,int timeout){
  if(timeout<1||timeout>120)throw error(409,"NAVIGATION_TIMEOUT_UNSUPPORTED","MOVE_TO_POINT cần timeoutSeconds 1..120.");
  if(!(d.staticConfig().get("endpointKey") instanceof String key)||key.isBlank())throw error(409,"WORKFLOW_ENDPOINT_NOT_FOUND","endpointKey là bắt buộc.");
  var map=maps.findByHouseHouseId(m.getRobot().getHouse().getHouseId()).filter(x->"READY".equals(x.getStatus()))
   .orElseThrow(()->error(409,"ROBOT_MAP_UNAVAILABLE","House chưa có Map READY."));
  var endpoint=endpoints.findByMapMapIdAndEndpointKey(map.getMapId(),key).filter(e->"ACTIVE".equals(e.getStatus()))
   .orElseThrow(()->error(409,"WORKFLOW_ENDPOINT_NOT_FOUND","Endpoint không tồn tại hoặc không ACTIVE trên Map của House."));
  if(endpoint.getFrameId()!=null&&!"map".equals(endpoint.getFrameId()))throw error(409,"NAVIGATION_FRAME_UNSUPPORTED","Endpoint phải thuộc frame map.");
  double yaw=endpoint.getOrientation()==null?0:endpoint.getOrientation().doubleValue();
  double speed=d.staticConfig().get("maxSpeed") instanceof Number n?n.doubleValue():0.1;
  var input=json.createObjectNode().put("x",endpoint.getPositionX().doubleValue()).put("y",endpoint.getPositionY().doubleValue())
   .put("yaw",Math.atan2(Math.sin(yaw),Math.cos(yaw))).put("timeout_seconds",timeout).put("frame_id","map")
   .put("max_speed",Math.min(speed,0.2)); // the Robot enforces 0.2 m/s; never request more
  try{return com.hsmibot.workflow.mqtt.NavigationPayload.validate(input);}
  catch(com.hsmibot.common.api.ApiException e){throw error(409,"NAVIGATION_TARGET_INVALID","Tọa độ hoặc tốc độ Endpoint vượt giới hạn điều hướng.");}
 }
 private boolean isWait(MissionStep s){
  var d=json.readValue(s.getInputData(),StepView.class);var config=d.staticConfig();
  Object duration=config.get("duration_seconds");
  return "CONDITION".equals(s.getStepType())&&"WAIT".equals(s.getAction())
   &&duration instanceof Number n&&n.doubleValue()==1&&!(n instanceof Float)&&!(n instanceof Double)
   &&config.keySet().stream().allMatch(k->Set.of("schemaVersion","duration_seconds").contains(k))
   &&d.inputContract().isEmpty()&&d.outputMapping().isEmpty()&&(d.retryCount()==null||d.retryCount()==0);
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
   cs.stream().filter(c->c.getAttempts()>0&&"DELIVERED".equals(c.getStatus())&&com.hsmibot.workflow.mqtt.MqttContract.isNavigation(c))
    .forEach(c->cancels.afterCommit(c.getCommandId(),contract.cancel(c)));
  }else{
   cs.stream().filter(c->"QUEUED".equals(c.getStatus())).forEach(c->c.setStatus("CANCELED"));
   finish(m,"CANCELLED",reason);
  }
 }
 public void unsupportedControl(Long accountId,Long id){control(accountId,lock(id));throw error(409,"MISSION_PAUSE_UNSUPPORTED","Chưa hỗ trợ pause/resume Robot.");}
 public void complete(MissionStep s,String wireStatus,String output,String errorMessage){
  var m=s.getMissionTask().getMission();
  // Only a requested cancel turns the Robot's CANCELED_BY_BACKEND failure into CANCELLED.
  boolean canceled="FAILED".equals(wireStatus)&&com.hsmibot.workflow.mqtt.MqttContract.CANCELED_BY_BACKEND.equals(errorMessage)
   &&"CANCEL_REQUESTED".equals(m.getStatus());
  var status=canceled?"CANCELLED":"SUCCEEDED".equals(wireStatus)?"COMPLETED":"FAILED";
  s.setStatus(status);s.setOutputData(output);s.setErrorMessage(errorMessage);s.setCompletedAt(now());
  var t=s.getMissionTask();t.setStatus(status);t.setCompletedAt(now());t.setOutputData(output);t.setErrorMessage(errorMessage);
  m.setContextJson(json.writeValueAsString(Map.of("steps",Map.of(s.getMissionStepId().toString(),output==null?"null":output))));
  finish(m,status,errorMessage);
 }
 public void expire(GatewayCommand c){
  c.setStatus("EXPIRED");var s=c.getMissionStep();var m=s.getMissionTask().getMission();
  if(c.getAttempts()==0)finish(m,"CANCELLED","Command hết hạn trước khi gửi.");
  else{s.setStatus("RECONCILING");s.setErrorMessage("Command hết hạn; chưa có bằng chứng Robot kết thúc.");m.setStatus("RECONCILING");m.setErrorMessage(s.getErrorMessage());}
 }
 private void finish(Mission m,String status,String message){
  m.setStatus(status);m.setErrorMessage(message);m.setCompletedAt(now());if("CANCELLED".equals(status))m.setCancelledAt(now());
  for(var s:steps.ordered(m.getMissionId()))if(!Set.of("COMPLETED","FAILED","CANCELLED","SKIPPED").contains(s.getStatus())){s.setStatus("CANCELLED".equals(status)?"CANCELLED":"SKIPPED");s.setCompletedAt(now());}
  for(var t:tasks.findByMissionMissionIdOrderBySequenceNo(m.getMissionId()))if(!Set.of("COMPLETED","FAILED","CANCELLED","SKIPPED").contains(t.getStatus())){t.setStatus(status);t.setCompletedAt(now());}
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
