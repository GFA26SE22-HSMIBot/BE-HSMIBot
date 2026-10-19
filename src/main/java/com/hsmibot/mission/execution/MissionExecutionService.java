package com.hsmibot.mission.execution;

import com.hsmibot.house.service.*;
import com.hsmibot.house.entity.MemberRole;
import com.hsmibot.mission.entity.*;
import com.hsmibot.mission.repository.*;
import com.hsmibot.robot.repository.RobotRepository;
import com.hsmibot.workflow.dto.WorkflowDtos.*;
import com.hsmibot.workflow.entity.DefinitionStatus;
import com.hsmibot.workflow.library.HouseWorkflowBindingRepository;
import com.hsmibot.workflow.service.StepCapabilityRegistry;
import com.hsmibot.mapping.repository.MapRepository;
import lombok.RequiredArgsConstructor;
import io.swagger.v3.oas.annotations.media.Schema;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.data.domain.*;
import tools.jackson.databind.json.JsonMapper;
import java.time.*;
import java.util.*;
import static com.hsmibot.house.service.HouseAccess.error;

/** Durable state owner. All mutations use House -> Robot -> Mission lock order. */
@Service @RequiredArgsConstructor
@Transactional
public class MissionExecutionService {
    private final HouseAccess access;
    private final HousePolicyService policies;
    private final MissionRepository missions;
    private final RobotRepository robots;
    private final MissionTaskRepository tasks;
    private final MissionStepRepository steps;
    private final RobotReservationRepository reservations;
    private final StepDispatchRepository dispatches;
    private final ExecutionHistoryRepository journal;
    private final MissionStatusHistoryRepository history;
    private final HouseWorkflowBindingRepository bindings;
    private final StepCapabilityRegistry capabilities;
    private final StepHandlerRegistry handlers;
    private final MapRepository maps;
    private final com.hsmibot.workflow.repository.WorkflowTaskRepository definitionTasks;
    private final com.hsmibot.workflow.repository.TaskStepRepository definitionSteps;
    private final RobotExecutionPort port;
    private final JsonMapper json;
    private final Clock clock;
    private final com.hsmibot.mission.service.MissionStateMachine machine;
    private static final Set<String> TERMINAL=Set.of("COMPLETED","FAILED","CANCELLED");
    private static final List<String> UNRESOLVED=List.of("DISPATCHING","DISPATCHED","RUNNING","CANCEL_REQUESTED","RECONCILING");

    public Map<String,Object> validateSnapshot(Long houseId,Long robotId,Map<String,Object> source) {
        var workflow=json.convertValue(source.get("workflow"),WorkflowView.class);
        if(!workflow.variableContract().isEmpty())throw error(409,"WORKFLOW_RUNTIME_CONTRACT_UNSUPPORTED","Global variables chưa hỗ trợ trong giai đoạn đầu.");
        int count=0;
        for(var task:workflow.tasks())if(task.status()==DefinitionStatus.ENABLED)
            for(var step:task.steps())if(step.status()==DefinitionStatus.ENABLED){
                capabilities.requireExecutable(step.stepType(),step.action());handlers.params(step);count++;
            }
        if(count==0)throw error(409,"WORKFLOW_NOT_EXECUTABLE","Workflow không có Step thực thi.");
        if(!port.available(robotId))throw error(503,"ROBOT_EXECUTION_UNAVAILABLE","Chưa cấu hình bộ thực thi Robot.");
        var map=maps.findByHouseHouseId(houseId).orElseThrow(()->error(409,"WORKFLOW_MAP_NOT_FOUND","House cần Map READY."));
        var result=new LinkedHashMap<String,Object>(source);
        result.put("executionContractVersion",1);
        result.put("map",Map.of("mapId",map.getMapId(),"robotMapKey",map.getRobotMapKey(),"frameId",map.getFrameId()));
        return result;
    }
    public void requireFree(Long robotId) {
        robots.lock(robotId).orElseThrow(()->error(404,"ROBOT_NOT_FOUND","Không tìm thấy Robot."));
        if(reservations.existsById(robotId)){
            var existing=reservations.findById(robotId).orElseThrow();
            var status=missions.findById(existing.getMissionId()).orElseThrow().getStatus();
            throw error(409,"RECONCILING".equals(status)?"ROBOT_RECONCILIATION_REQUIRED":"ROBOT_BUSY","Robot đang bận hoặc cần đối soát.");
        }
        if(missions.existsByRobotRobotIdAndStatusIn(robotId,List.of("RUNNING","PAUSED","CANCEL_REQUESTED","RECONCILING")))
            throw error(409,"ROBOT_RECONCILIATION_REQUIRED","Mission cũ của Robot chưa được đối soát.");
    }
    public void initialize(Mission m) {
        var reservation=new RobotReservation();reservation.setRobotId(m.getRobot().getRobotId());reservation.setMissionId(m.getMissionId());reservations.saveAndFlush(reservation);
        var workflow=json.convertValue(m.getExecutionSnapshot().get("workflow"),WorkflowView.class);
        for(var def:workflow.tasks()){
            var task=new MissionTask();task.setMission(m);task.setWorkflowTask(definitionTasks.getReferenceById(def.taskId()));task.setTaskName(def.name());task.setTaskType(def.taskType());task.setSequenceNo(def.sequenceNo());
            task.setStatus(def.status()==DefinitionStatus.ENABLED?"PENDING":"SKIPPED");task.setInputData(json.writeValueAsString(def));tasks.save(task);
            for(var definition:def.steps()){
                var step=new MissionStep();step.setMissionTask(task);step.setTaskStep(definitionSteps.getReferenceById(definition.stepId()));step.setSequenceNo(definition.sequenceNo());step.setStepType(definition.stepType());step.setAction(definition.action());
                step.setStatus(def.status()==DefinitionStatus.ENABLED&&definition.status()==DefinitionStatus.ENABLED?"PENDING":"SKIPPED");step.setRetryCount(0);
                var input=new LinkedHashMap<String,Object>();input.put("definition",definition);
                if("PENDING".equals(step.getStatus()))input.put("params",handlers.params(definition));
                step.setInputData(json.writeValueAsString(input));steps.save(step);
            }
        }
        log(m,null,"EXECUTION_INITIALIZED",Map.of("runId",m.getExecutionRunId()));
    }
    private Mission lock(Long id) {
        access.lock(missions.houseId(id).orElseThrow(()->error(404,"MISSION_NOT_FOUND","Không tìm thấy Mission.")));
        var robotId=missions.findById(id).orElseThrow().getRobot().getRobotId();robots.lock(robotId).orElseThrow();
        return missions.lock(id).orElseThrow();
    }
    private void control(Long accountId,Mission m) {
        var member=access.member(accountId,m.getRobot().getHouse().getHouseId());
        if(member.getRole()==MemberRole.OWNER)return;
        if(m.getRequestedBy()==null||!accountId.equals(m.getRequestedBy().getAccountId())||m.getBindingId()==null)
            throw error(403,"MISSION_CONTROL_DENIED","Chỉ điều khiển Mission do mình tạo qua Binding được phép.");
        var binding=bindings.findByHouseIdAndBindingId(member.getHouse().getHouseId(),m.getBindingId()).orElseThrow(()->error(403,"MISSION_CONTROL_DENIED","Binding không còn hợp lệ."));
        if(!binding.isMemberExecutionEnabled())throw error(403,"MISSION_CONTROL_DENIED","MEMBER không còn quyền điều khiển Binding.");
    }
    public RobotExecutionPort.Command start(Long accountId,Long id) {
        var m=lock(id);control(accountId,m);
        if(m.getExecutionRunId()==null)throw error(409,"MISSION_EXECUTION_SOURCE_REQUIRED","Mission cần Binding và snapshot thực thi hợp lệ.");
        if(!"QUEUED".equals(m.getStatus()))throw error(409,"MISSION_INVALID_TRANSITION","Chỉ Mission QUEUED được bắt đầu.");
        if(!port.available(m.getRobot().getRobotId()))throw error(503,"ROBOT_EXECUTION_UNAVAILABLE","Chưa cấu hình bộ thực thi Robot.");
        requireReservation(m);state(m,"RUNNING","EXECUTOR_STARTED");m.setStartedAt(now());
        return prepare(m);
    }
    private void requireReservation(Mission m) {
        var r=reservations.findById(m.getRobot().getRobotId()).orElseThrow(()->error(409,"ROBOT_RESERVATION_MISSING","Không có reservation thực thi."));
        if(!r.getMissionId().equals(m.getMissionId()))throw error(409,"ROBOT_BUSY","Robot thuộc Mission khác.");
    }
    @SuppressWarnings("unchecked")
    private RobotExecutionPort.Command prepare(Mission m) {
        var all=steps.ordered(m.getMissionId());
        if(all.stream().anyMatch(s->UNRESOLVED.contains(s.getStatus())))return null;
        var step=all.stream().filter(s->"PENDING".equals(s.getStatus())).findFirst().orElse(null);
        if(step==null){finish(m,"COMPLETED",null);return null;}
        var input=json.readValue(step.getInputData(),Map.class);var params=(Map<String,Object>)input.get("params");
        var request=new RobotExecutionPort.Request(m.getExecutionRunId(),"step-"+step.getMissionStepId(),step.getStepType(),step.getAction(),params);
        var dispatch=new StepDispatch();dispatch.setDispatchId(UUID.randomUUID().toString());dispatch.setMissionId(m.getMissionId());dispatch.setMissionStepId(step.getMissionStepId());dispatch.setRobotId(m.getRobot().getRobotId());
        dispatch.setRunId(request.workflow_id());dispatch.setExecutionStepId(request.step_id());dispatch.setStatus("DISPATCHING");dispatch.setRequestData(json.writeValueAsString(request));dispatch.setCreatedAt(now());
        dispatch.setDeadline(now().plusSeconds(((Number)params.get("timeout_seconds")).longValue()+10));dispatches.saveAndFlush(dispatch);
        step.setStatus("DISPATCHING");step.setStartedAt(now());var task=step.getMissionTask();task.setStatus("RUNNING");if(task.getStartedAt()==null)task.setStartedAt(now());
        log(m,step,"DISPATCH_INTENT",Map.of("dispatchId",dispatch.getDispatchId()));
        return new RobotExecutionPort.Command(dispatch.getDispatchId(),dispatch.getRobotId(),request);
    }
    public void delivery(String dispatchId,boolean sent,String detail) {
        var m=lock(dispatches.missionId(dispatchId).orElseThrow());var d=dispatches.findById(dispatchId).orElseThrow();
        if(d.getCompletedAt()!=null)return;
        if(!sent){reconcile(m,d,"DISPATCH_UNCERTAIN: "+detail);return;}
        if("DISPATCHING".equals(d.getStatus())){
            d.setStatus("DISPATCHED");steps.findById(d.getMissionStepId()).orElseThrow().setStatus("DISPATCHED");
            log(m,null,"DISPATCH_SENT",Map.of("dispatchId",dispatchId));
        }
    }
    public RobotExecutionPort.Cancellation cancel(Long accountId,Long id,String reason) {
        var m=lock(id);control(accountId,m);
        if(reason!=null&&reason.length()>500)throw error(400,"INVALID_REQUEST","Lý do tối đa 500 ký tự.");
        if(TERMINAL.contains(m.getStatus()))throw error(409,"MISSION_INVALID_TRANSITION","Mission đã kết thúc.");
        var active=dispatches.findByMissionIdOrderByCreatedAt(id).stream().filter(d->d.getCompletedAt()==null).findFirst().orElse(null);
        if(active==null){
            // Only never-dispatched managed missions can be safely cancelled locally.
            if(m.getExecutionRunId()!=null || "QUEUED".equals(m.getStatus())){finish(m,"CANCELLED",reason);return null;}
            throw error(409,"MISSION_RECONCILIATION_REQUIRED","Không có bằng chứng Robot đã dừng Mission cũ.");
        }
        if("CANCEL_REQUESTED".equals(m.getStatus()))return null;
        state(m,"CANCEL_REQUESTED",reason==null?"CANCEL_REQUESTED":reason);active.setStatus("CANCEL_REQUESTED");
        steps.findById(active.getMissionStepId()).orElseThrow().setStatus("CANCEL_REQUESTED");
        log(m,null,"CANCEL_REQUESTED",Map.of("dispatchId",active.getDispatchId()));
        return new RobotExecutionPort.Cancellation(active.getDispatchId(),active.getRobotId(),active.getRunId(),active.getExecutionStepId());
    }
    public void unsupportedControl(Long accountId,Long id) {
        var m=lock(id);control(accountId,m);
        throw error(409,"MISSION_PAUSE_UNSUPPORTED","Chưa hỗ trợ pause/resume thực thi Robot.");
    }
    public void cancelDelivery(String dispatchId,boolean accepted,String detail) {
        var m=lock(dispatches.missionId(dispatchId).orElseThrow());var d=dispatches.findById(dispatchId).orElseThrow();
        log(m,null,accepted?"CANCEL_SENT":"CANCEL_UNCERTAIN",Map.of("dispatchId",dispatchId,"detail",detail==null?"":detail));
        if(!accepted&&d.getCompletedAt()==null)reconcile(m,d,"CANCEL_DELIVERY_UNCERTAIN");
    }
    public RobotExecutionPort.Command result(RobotExecutionPort.Result result) {
        var missionId=dispatches.missionId(result.dispatchId()).orElse(null);
        if(missionId==null)return null; // Unknown transport IDs cannot affect executions.
        var m=lock(missionId);var d=dispatches.findById(result.dispatchId()).orElseThrow();
        if(!d.getRobotId().equals(result.robotId())||!d.getRunId().equals(result.workflowId())||!d.getExecutionStepId().equals(result.stepId())){
            log(m,null,"RESULT_CORRELATION_REJECTED",Map.of("dispatchId",d.getDispatchId()));return null;
        }
        if(!Set.of("SUCCEEDED","FAILED","CANCELED").contains(Objects.toString(result.status(),"")) || result.output()==null)
            throw error(400,"ROBOT_RESULT_INVALID","Kết quả phải có terminal status và output object.");
        var encoded=json.writeValueAsString(result);
        if(encoded.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>262144)throw error(400,"ROBOT_RESULT_INVALID","Result tối đa 256 KiB.");
        if(d.getCompletedAt()!=null){
            var previous=json.readValue(d.getResultData(),RobotExecutionPort.Result.class);
            log(m,null,previous.equals(result)?"RESULT_DUPLICATE":"RESULT_CONFLICT",Map.of("dispatchId",d.getDispatchId(),"result",result));return null;
        }
        var step=steps.findById(d.getMissionStepId()).orElseThrow();
        var status=switch(result.status()){case "SUCCEEDED"->"COMPLETED";case "CANCELED"->"CANCELLED";default->"FAILED";};
        boolean cancellation="CANCEL_REQUESTED".equals(m.getStatus())||dispatches.findByMissionIdOrderByCreatedAt(m.getMissionId()).stream().anyMatch(x->"CANCEL_REQUESTED".equals(x.getStatus()));
        // A cancel intent is also durable in the journal when recovery changed statuses.
        cancellation=cancellation || journal.existsByMissionIdAndKind(m.getMissionId(),"CANCEL_REQUESTED");
        d.setResultData(encoded);d.setCompletedAt(now());d.setStatus(status);dispatches.flush();
        step.setStatus(status);step.setOutputData(json.writeValueAsString(result.output()));step.setErrorMessage(result.error());step.setCompletedAt(now());
        log(m,step,"STEP_"+status,Map.of("dispatchId",d.getDispatchId()));
        if(!"COMPLETED".equals(status)){finish(m,status,result.error());return null;}
        var task=step.getMissionTask();
        if(steps.ordered(m.getMissionId()).stream().filter(s->s.getMissionTask().getMissionTaskId().equals(task.getMissionTaskId())).allMatch(s->Set.of("COMPLETED","SKIPPED").contains(s.getStatus()))){task.setStatus("COMPLETED");task.setCompletedAt(now());task.setOutputData(json.writeValueAsString(WorkflowContext.restore(steps.ordered(m.getMissionId()).stream().filter(s->s.getMissionTask().getMissionTaskId().equals(task.getMissionTaskId())).toList(),json)));}
        if(cancellation){
            boolean remaining=steps.ordered(m.getMissionId()).stream().anyMatch(s->"PENDING".equals(s.getStatus()));
            finish(m,remaining?"CANCELLED":"COMPLETED",null);return null;
        }
        requireReservation(m);
        if(!"RUNNING".equals(m.getStatus()))state(m,"RUNNING","TERMINAL_RESULT_RECONCILED");
        return prepare(m);
    }
    public List<String> unresolvedDispatchIds() { return dispatches.findByStatusIn(UNRESOLVED).stream().map(StepDispatch::getDispatchId).toList(); }
    public void recover(String dispatchId,boolean restart) {
        var m=lock(dispatches.missionId(dispatchId).orElseThrow());var d=dispatches.findById(dispatchId).orElseThrow();
        if(d.getCompletedAt()==null&&(restart||!d.getDeadline().isAfter(now())))reconcile(m,d,restart?"BACKEND_RESTART":"TERMINAL_RESULT_TIMEOUT");
    }
    private void reconcile(Mission m,StepDispatch d,String reason) {
        if(!"RECONCILING".equals(m.getStatus()))state(m,"RECONCILING",reason);
        if(!"RECONCILING".equals(d.getStatus())){d.setStatus("RECONCILING");steps.findById(d.getMissionStepId()).orElseThrow().setStatus("RECONCILING");log(m,null,"RECONCILIATION_REQUIRED",Map.of("dispatchId",d.getDispatchId(),"reason",reason));}
    }
    private void finish(Mission m,String status,String errorMessage) {
        for(var s:steps.ordered(m.getMissionId()))if(!Set.of("COMPLETED","FAILED","CANCELLED","SKIPPED").contains(s.getStatus())){s.setStatus("CANCELLED".equals(status)?"CANCELLED":"SKIPPED");s.setCompletedAt(now());}
        for(var t:tasks.findByMissionMissionIdOrderBySequenceNo(m.getMissionId()))if(!Set.of("COMPLETED","FAILED","CANCELLED","SKIPPED").contains(t.getStatus())){t.setStatus("PENDING".equals(t.getStatus())&&"FAILED".equals(status)?"SKIPPED":status);t.setCompletedAt(now());t.setErrorMessage(errorMessage);}
        state(m,status,"EXECUTION_"+status);m.setErrorMessage(errorMessage);
        if("CANCELLED".equals(status))m.setCancelledAt(now());else m.setCompletedAt(now());
        reservations.deleteByMissionId(m.getMissionId());
    }
    private void state(Mission m,String status,String reason) {
        machine.require(m.getStatus(),MissionStatus.valueOf(status));
        var h=new MissionStatusHistory();h.setMission(m);h.setFromStatus(m.getStatus());h.setToStatus(status);h.setReason(reason==null?null:reason.substring(0,Math.min(500,reason.length())));h.setSource("EXECUTOR");h.setOccurredAt(now());h.setCreatedAt(now());history.save(h);m.setStatus(status);
    }
    private void log(Mission m,MissionStep step,String kind,Object details) {
        var h=new ExecutionHistory();h.setMissionId(m.getMissionId());h.setMissionStepId(step==null?null:step.getMissionStepId());h.setKind(kind);h.setDetails(json.writeValueAsString(details));h.setOccurredAt(now());journal.save(h);
    }
    @Transactional(readOnly=true)
    public com.hsmibot.mission.api.MissionDtos.View currentView(Long accountId,Long id) {
        var m=missions.findById(id).orElseThrow(()->error(404,"MISSION_NOT_FOUND","Không tìm thấy Mission."));control(accountId,m);
        return new com.hsmibot.mission.api.MissionDtos.View(m.getMissionId(),m.getRobot().getHouse().getHouseId(),m.getRobot().getRobotId(),m.getMissionName(),m.getMissionType(),m.getPriority(),m.getStatus(),m.getTriggerType(),m.getCreatedAt(),m.getStartedAt(),m.getCompletedAt(),m.getCancelledAt(),m.getErrorMessage());
    }
    public record StepDetail(
        @Schema(description="ID Step thực thi",example="10") Long id,
        @Schema(description="ID Task thực thi chứa Step",example="5") Long taskId,
        @Schema(description="Thứ tự trong Task, bắt đầu từ 1",example="1") Integer sequenceNo,
        @Schema(description="Step Type đã snapshot",example="NAVIGATE") String type,
        @Schema(description="Action đã snapshot",example="MOVE_TO_POINT") String action,
        @Schema(description="Trạng thái thực thi BE; DISPATCHED không chứng minh robot đang chạy",example="RECONCILING") String status,
        @Schema(description="JSON chuỗi chứa definition snapshot và params đã resolve") String inputData,
        @Schema(description="JSON chuỗi output terminal; null khi chưa có kết quả") String outputData,
        @Schema(description="Lỗi terminal Robot nếu có") String errorMessage,
        @Schema(description="UTC bắt đầu điều phối Step",format="date-time") LocalDateTime startedAt,
        @Schema(description="UTC kết thúc Step nếu có",format="date-time") LocalDateTime completedAt) {}
    public record TaskDetail(
        @Schema(description="ID Task thực thi",example="5") Long id,
        @Schema(description="Tên Task đã snapshot",example="Di chuyển") String name,
        @Schema(description="Thứ tự trong Mission",example="1") Integer sequenceNo,
        @Schema(description="Trạng thái Task",example="RUNNING") String status,
        @Schema(description="JSON chuỗi definition Task snapshot") String inputData,
        @Schema(description="JSON chuỗi tổng hợp output đã lưu") String outputData,
        @Schema(description="Lỗi kết thúc Task nếu có") String errorMessage) {}
    public record DispatchDetail(
        @Schema(description="ID dispatch/attempt duy nhất",format="uuid") String dispatchId,
        @Schema(description="ID Step thực thi",example="10") Long stepId,
        @Schema(description="Trạng thái dispatch, gồm RECONCILING khi chưa biết kết quả") String status,
        @Schema(description="UTC hạn chờ terminal, gồm network grace; quá hạn không giải phóng Robot",format="date-time") LocalDateTime deadline,
        @Schema(description="UTC lưu terminal result",format="date-time") LocalDateTime completedAt) {}
    @io.swagger.v3.oas.annotations.media.Schema(description="Snapshot bất biến và trạng thái thực thi hiện tại; context dựng lại từ dữ liệu bền vững, không phải bằng chứng Robot đã dừng")
    public record Detail(
        @Schema(description="ID Mission",example="1") Long missionId,
        @Schema(description="UUID lần chạy; null cho dữ liệu legacy",format="uuid") String runId,
        @Schema(description="Trạng thái Mission hiện tại",example="RUNNING") String status,
        @Schema(description="Snapshot bất biến nguồn thực thi; null cho Mission legacy") Map<String,Object> snapshot,
        @Schema(description="Các Task theo thứ tự") List<TaskDetail> tasks,
        @Schema(description="Các Step theo thứ tự Task rồi Step") List<StepDetail> steps,
        @Schema(description="Dispatch đã lưu; không chứa secret transport") List<DispatchDetail> dispatches,
        @Schema(description="Context RAM dựng lại từ dữ liệu bền vững") WorkflowContext context) {}
    @Transactional(readOnly=true)
    public Detail detail(Long accountId,Long id) {
        var m=missions.findById(id).orElseThrow(()->error(404,"MISSION_NOT_FOUND","Không tìm thấy Mission."));
        policies.require(accountId,m.getRobot().getHouse().getHouseId(),HousePolicyService.Permission.HISTORY);
        var savedSteps=steps.ordered(id);
        return new Detail(id,m.getExecutionRunId(),m.getStatus(),m.getExecutionSnapshot(),
            tasks.findByMissionMissionIdOrderBySequenceNo(id).stream().map(t->new TaskDetail(t.getMissionTaskId(),t.getTaskName(),t.getSequenceNo(),t.getStatus(),t.getInputData(),t.getOutputData(),t.getErrorMessage())).toList(),
            savedSteps.stream().map(s->new StepDetail(s.getMissionStepId(),s.getMissionTask().getMissionTaskId(),s.getSequenceNo(),s.getStepType(),s.getAction(),s.getStatus(),s.getInputData(),s.getOutputData(),s.getErrorMessage(),s.getStartedAt(),s.getCompletedAt())).toList(),
            dispatches.findByMissionIdOrderByCreatedAt(id).stream().map(d->new DispatchDetail(d.getDispatchId(),d.getMissionStepId(),d.getStatus(),d.getDeadline(),d.getCompletedAt())).toList(),
            WorkflowContext.restore(savedSteps,json));
    }
    @Transactional(readOnly=true)
    public Page<ExecutionHistory> executionHistory(Long accountId,Long id,Pageable page) {
        detail(accountId,id);return journal.findByMissionIdOrderByIdAsc(id,page);
    }
    private LocalDateTime now(){return LocalDateTime.ofInstant(clock.instant(),ZoneOffset.UTC);}
}
