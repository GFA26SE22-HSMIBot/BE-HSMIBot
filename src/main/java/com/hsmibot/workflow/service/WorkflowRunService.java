package com.hsmibot.workflow.service;

import com.hsmibot.common.api.ApiException;
import com.hsmibot.house.service.HouseAccess;
import com.hsmibot.robot.entity.Robot;
import com.hsmibot.robot.repository.RobotRepository;
import com.hsmibot.workflow.domain.RunStatus;
import com.hsmibot.workflow.dto.WorkflowRunDtos.*;
import com.hsmibot.workflow.entity.*;
import com.hsmibot.workflow.repository.*;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.LocalDateTime;
import java.util.*;
import tools.jackson.databind.JsonNode;
import com.hsmibot.mapping.repository.EndpointRepository;
import com.hsmibot.mapping.repository.ZoneRepository;

@Service
public class WorkflowRunService {
    private final WorkflowRepository workflows; private final WorkflowTaskRepository tasks; private final TaskStepRepository steps;
    private final WorkflowRunRepository runs; private final TaskRunRepository taskRuns; private final StepRunRepository stepRuns;
    private final GatewayCommandRepository commands; private final RobotRepository robots; private final HouseAccess access;
    private final StepActionValidator validator; private final WorkflowStateMachine machine; private final WorkflowEventService events;
    private final WorkflowRunHistoryRepository history; private final CapabilityRegistry registry; private final WorkflowContextService context;
    private final EndpointRepository endpoints; private final ZoneRepository zones; private final WorkflowGraphService graph;
    public WorkflowRunService(WorkflowRepository w,WorkflowTaskRepository t,TaskStepRepository s,WorkflowRunRepository r,
                              TaskRunRepository tr,StepRunRepository sr,GatewayCommandRepository c,RobotRepository robots,
                              HouseAccess access,StepActionValidator validator,WorkflowStateMachine machine,
                              WorkflowEventService events,WorkflowRunHistoryRepository history,EndpointRepository endpoints,ZoneRepository zones,CapabilityRegistry registry,WorkflowContextService context,WorkflowGraphService graph){this.workflows=w;this.tasks=t;this.steps=s;this.runs=r;this.taskRuns=tr;this.stepRuns=sr;this.commands=c;this.robots=robots;this.access=access;this.validator=validator;this.machine=machine;this.events=events;this.history=history;this.endpoints=endpoints;this.zones=zones;this.registry=registry;this.context=context;this.graph=graph;}

    @Transactional public View create(Long accountId,Long workflowId,Create req){
        Workflow w=workflows.findById(workflowId).orElseThrow(()->err(404,"WORKFLOW_NOT_FOUND","Không tìm thấy workflow."));
        Robot robot=robots.findById(req.robotId()).orElseThrow(()->err(404,"ROBOT_NOT_FOUND","Không tìm thấy robot.")); access.member(accountId,robot.getHouse().getHouseId());
        if(!w.getHouse().getHouseId().equals(robot.getHouse().getHouseId()))throw err(403,"WORKFLOW_HOUSE_MISMATCH","Workflow và robot phải thuộc cùng House.");
        graph.validateTransport(robot, steps.findByWorkflowTaskWorkflowWorkflowIdOrderByWorkflowTaskSequenceNoAscSequenceNoAsc(workflowId));
        WorkflowRun run=new WorkflowRun();run.setWorkflow(w);run.setRobot(robot);run.setRequestedByAccountId(accountId);run.setStatus(RunStatus.Workflow.QUEUED.name());run=runs.save(run);context.initialize(run);
        boolean firstStep=true; for(WorkflowTask wt:tasks.findByWorkflowWorkflowIdOrderBySequenceNoAsc(workflowId)){TaskRun tr=new TaskRun();tr.setWorkflowRun(run);tr.setWorkflowTask(wt);tr.setSequenceNo(wt.getSequenceNo());tr.setStatus(RunStatus.Task.QUEUED.name());tr=taskRuns.save(tr);for(TaskStep st:steps.findByWorkflowTaskWorkflowTaskIdOrderBySequenceNoAsc(wt.getWorkflowTaskId())){if(st.getAction()==null)throw err(400,"WORKFLOW_STEP_ACTION_MISSING","Step chưa có action chuẩn hóa.");JsonNode params=validator.validate(st.getStepType(),st.getAction(),st.getParamIn());validateResources(robot,st.getAction(),params);StepRun sr=new StepRun();sr.setTaskRun(tr);sr.setTaskStep(st);sr.setStepType(st.getStepType().toUpperCase());sr.setAction(st.getAction().toUpperCase());sr.setStatus(RunStatus.Step.CREATED.name());sr.setAttempt(0);sr.setIdempotencyKey("workflow-run:"+run.getRunId()+":task-step:"+st.getTaskStepId());sr.setInputData(st.getParamIn());sr=stepRuns.save(sr);events.record(run,tr,sr,"STEP_STATUS_CHANGED",null,sr.getStatus());if(firstStep){graph.activateFirst(sr);firstStep=false;}}}
        events.record(run,null,null,"RUN_STATUS_CHANGED",null,"QUEUED"); return view(run);
    }
    @Transactional public View start(Long accountId,Long id){WorkflowRun r=locked(accountId,id);String from=r.getStatus();machine.workflow(from,"RUNNING");r.setStatus("RUNNING");if(r.getStartedAt()==null)r.setStartedAt(LocalDateTime.now());r=runs.save(r);events.record(r,null,null,"RUN_STATUS_CHANGED",from,r.getStatus());return view(r);}
    @Transactional public View reconcile(Long accountId,Long id){WorkflowRun r=locked(accountId,id);String from=r.getStatus();machine.workflow(from,"RECONCILING");r.setStatus("RECONCILING");r.setErrorMessage("Cần đối soát trạng thái với Robot Gateway.");r=runs.save(r);events.record(r,null,null,"RUN_STATUS_CHANGED",from,r.getStatus());return view(r);}
    @Transactional(readOnly=true) public View get(Long accountId,Long id){return view(owned(accountId,id));}
    @Transactional(readOnly=true) public Page<HistoryView> history(Long accountId,Long id,Pageable page){WorkflowRun r=owned(accountId,id);return history.findByWorkflowRunIdAndHouseIdOrderByOccurredAtDesc(id,r.getRobot().getHouse().getHouseId(),page).map(h->new HistoryView(h.getHistoryId(),h.getWorkflowRunId(),h.getTaskRunId(),h.getStepRunId(),h.getEventType(),h.getFromStatus(),h.getToStatus(),h.getPayload(),h.getOccurredAt()));}
    @Transactional(readOnly=true) public Robot capability(Long accountId,Long robotId){var r=robots.findById(robotId).orElseThrow(()->err(404,"ROBOT_NOT_FOUND","Không tìm thấy robot."));access.member(accountId,r.getHouse().getHouseId());return r;}
    @Transactional public View cancel(Long accountId,Long id){WorkflowRun r=locked(accountId,id);if(Set.of("SUCCEEDED","FAILED","CANCELED").contains(r.getStatus()))return view(r);String runFrom=r.getStatus();machine.workflow(runFrom,"CANCELED");r.setStatus("CANCELED");r.setCompletedAt(LocalDateTime.now());r=runs.save(r);events.record(r,null,null,"RUN_STATUS_CHANGED",runFrom,"CANCELED");for(TaskRun t:taskRuns.findByWorkflowRunRunIdOrderBySequenceNoAsc(id)){String taskFrom=t.getStatus();if(!Set.of("SUCCEEDED","FAILED","CANCELED","SKIPPED").contains(taskFrom)){machine.task(taskFrom,"CANCELED");t.setStatus("CANCELED");t.setCompletedAt(LocalDateTime.now());taskRuns.save(t);events.record(r,t,null,"TASK_STATUS_CHANGED",taskFrom,"CANCELED");}for(StepRun s:stepRuns.findByTaskRunTaskRunIdOrderByCreatedAtAsc(t.getTaskRunId())){String stepFrom=s.getStatus();if(!Set.of("SUCCEEDED","FAILED","CANCELED").contains(stepFrom)){machine.step(stepFrom,"CANCELED");s.setStatus("CANCELED");s.setCompletedAt(LocalDateTime.now());stepRuns.save(s);events.record(r,t,s,"STEP_STATUS_CHANGED",stepFrom,"CANCELED");}commands.findByStepRunStepRunId(s.getStepRunId()).ifPresent(c->{if(Set.of("QUEUED","DELIVERED").contains(c.getStatus())){c.setStatus("CANCELED");commands.save(c);}});}}return view(r);}
    private void validateResources(Robot robot,String action,JsonNode params){
        if(robot.getCurrentMap()==null && Set.of("MOVE_TO_POINT","PATROL_ZONE","DOCK").contains(action.toUpperCase(Locale.ROOT))) throw err(409,"ROBOT_MAP_UNAVAILABLE","Robot chưa có Map hiện hành.");
        if(robot.getCurrentMap()==null)return;
        Long mapId=robot.getCurrentMap().getMapId(); String key;
        switch(action.toUpperCase(Locale.ROOT)){
            case "MOVE_TO_POINT" -> {key=params.get("endpoint_id").asText();if(!endpointExists(mapId,key))throw err(400,"WORKFLOW_ENDPOINT_INVALID","Endpoint không thuộc Map hiện hành của Robot.");}
            case "DOCK" -> {key=params.get("dock_endpoint_id").asText();if(!endpointExists(mapId,key))throw err(400,"WORKFLOW_DOCK_ENDPOINT_INVALID","Dock endpoint không thuộc Map hiện hành của Robot.");}
            case "PATROL_ZONE" -> {key=params.get("zone_id").asText();if(!zoneExists(mapId,key))throw err(400,"WORKFLOW_ZONE_INVALID","Zone không thuộc Map hiện hành của Robot.");}
            default -> { }
        }
    }
    private boolean endpointExists(Long mapId,String value){try{return endpoints.findByMapMapIdAndEndpointId(mapId,Long.valueOf(value)).isPresent();}catch(NumberFormatException e){return endpoints.findByMapMapIdAndEndpointKey(mapId,value).isPresent();}}
    private boolean zoneExists(Long mapId,String value){try{return zones.findByMapMapIdAndZoneId(mapId,Long.valueOf(value)).isPresent();}catch(NumberFormatException e){return zones.findByMapMapIdAndZoneKey(mapId,value).isPresent();}}
    private WorkflowRun locked(Long accountId,Long id){WorkflowRun r=runs.lockById(id).orElseThrow(()->err(404,"WORKFLOW_RUN_NOT_FOUND","Không tìm thấy workflow run."));access.member(accountId,r.getRobot().getHouse().getHouseId());return r;}
    private WorkflowRun owned(Long accountId,Long id){WorkflowRun r=runs.findById(id).orElseThrow(()->err(404,"WORKFLOW_RUN_NOT_FOUND","Không tìm thấy workflow run."));access.member(accountId,r.getRobot().getHouse().getHouseId());return r;}
    private View view(WorkflowRun r){List<TaskView> ts=taskRuns.findByWorkflowRunRunIdOrderBySequenceNoAsc(r.getRunId()).stream().map(t->new TaskView(t.getTaskRunId(),t.getWorkflowTask().getWorkflowTaskId(),t.getSequenceNo(),t.getStatus(),t.getStartedAt(),t.getCompletedAt(),t.getErrorMessage(),stepRuns.findByTaskRunTaskRunIdOrderByCreatedAtAsc(t.getTaskRunId()).stream().map(s->new StepView(s.getStepRunId(),s.getTaskStep().getTaskStepId(),s.getAttempt(),s.getStepType(),s.getAction(),s.getStatus(),s.getIdempotencyKey(),s.getStartedAt(),s.getCompletedAt(),s.getErrorMessage())).toList())).toList();return new View(r.getRunId(),r.getWorkflow().getWorkflowId(),r.getRobot().getRobotId(),r.getStatus(),r.getCreatedAt(),r.getStartedAt(),r.getCompletedAt(),r.getErrorMessage(),ts);}
    private ApiException err(int s,String c,String m){return new ApiException(HttpStatus.valueOf(s),c,m);}
}
