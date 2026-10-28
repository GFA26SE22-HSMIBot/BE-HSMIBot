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
  // Preserve the approved MQTT capability boundary: this refactor does not enable robot motion.
  if(enabled.size()!=1||!isWait(enabled.getFirst()))throw error(409,"MQTT_SLICE_UNSUPPORTED","MQTT hiện chỉ hỗ trợ một CONDITION/WAIT duration_seconds=1.");
  if(!mqtt.isEnabled()||!Objects.equals(mqtt.getRobotDatabaseId(),m.getRobot().getRobotId()))
   throw error(503,"ROBOT_EXECUTION_UNAVAILABLE","Chưa cấu hình MQTT cho Robot này.");
  var s=enabled.getFirst();var d=json.readValue(s.getInputData(),StepView.class);
  var c=new GatewayCommand();c.setRobot(m.getRobot());c.setMissionStep(s);c.setCommandKey("mission-step:"+s.getMissionStepId());
  c.setAction(s.getAction());c.setPayload(s.getInputData());c.setStatus("QUEUED");c.setCreatedAt(now());
  c.setExpiresAt(now().plusSeconds(d.timeoutSeconds()==null?120:d.timeoutSeconds()));commands.saveAndFlush(c);
  s.setStatus("QUEUED");m.setStatus("RUNNING");m.setStartedAt(now());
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
  var m=lock(id);control(accountId,m);
  if(reason!=null&&reason.length()>500)throw error(400,"INVALID_REQUEST","Lý do tối đa 500 ký tự.");
  if(TERMINAL.contains(m.getStatus()))throw error(409,"MISSION_INVALID_TRANSITION","Mission đã kết thúc.");
  m.setCancelRequestedAt(now());m.setErrorMessage(reason);
  var cs=commands.forMission(id);
  if(cs.stream().anyMatch(c->c.getAttempts()>0&&!"ACKED".equals(c.getStatus()))){
   m.setStatus("CANCEL_REQUESTED"); // MQTT v2 has no cancellation command; retain occupancy until genuine result.
  }else{
   cs.stream().filter(c->"QUEUED".equals(c.getStatus())).forEach(c->c.setStatus("CANCELED"));
   finish(m,"CANCELLED",reason);
  }
 }
 public void unsupportedControl(Long accountId,Long id){control(accountId,lock(id));throw error(409,"MISSION_PAUSE_UNSUPPORTED","Chưa hỗ trợ pause/resume Robot.");}
 public void complete(MissionStep s,String wireStatus,String output,String errorMessage){
  var m=s.getMissionTask().getMission();var status="SUCCEEDED".equals(wireStatus)?"COMPLETED":"FAILED";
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
