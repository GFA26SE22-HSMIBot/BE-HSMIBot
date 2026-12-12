package com.hsmibot.workflow.service;

import com.hsmibot.common.api.*;
import com.hsmibot.house.entity.*;
import com.hsmibot.house.service.HouseAccess;
import com.hsmibot.mapping.entity.RobotMap;
import com.hsmibot.mapping.repository.*;
import com.hsmibot.workflow.dto.WorkflowDtos.*;
import com.hsmibot.workflow.entity.*;
import com.hsmibot.workflow.repository.*;
import org.springframework.data.domain.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;
import java.time.*;
import java.util.*;

@Service
public class WorkflowService {
 private static final Set<String> TYPES=Set.of("STRING","INTEGER","NUMBER","BOOLEAN","OBJECT");
 private static final Set<String> SOURCES=Set.of("STATIC_CONFIG","GLOBAL","PREVIOUS_STEP_OUTPUT");
 private static final Set<String> SCOPES=Set.of("GLOBAL","TASK_LOCAL");
 private final StepCapabilityRegistry capabilities;
 private final com.hsmibot.mission.execution.StepHandlerRegistry handlers;
 private final HouseAccess access; private final com.hsmibot.house.service.HousePolicyService policies; private final WorkflowRepository workflows; private final WorkflowTaskRepository tasks;
 private final TaskStepRepository steps; private final MapRepository maps; private final EndpointRepository endpoints;
 private final ZoneRepository zones; private final JsonMapper json; private final Clock clock; private final JdbcTemplate jdbc;
 private final com.hsmibot.mapping.service.ZoneEndpointResolver zoneEndpoints;
 private final com.hsmibot.mapping.service.KeepOutLookup keepOut;
 private final com.hsmibot.mapping.service.ActiveMaps activeMaps;
 public WorkflowService(HouseAccess access,WorkflowRepository workflows,WorkflowTaskRepository tasks,
   TaskStepRepository steps,MapRepository maps,EndpointRepository endpoints,ZoneRepository zones,
   JsonMapper json,Clock clock,JdbcTemplate jdbc,StepCapabilityRegistry capabilities,com.hsmibot.mission.execution.StepHandlerRegistry handlers,
   com.hsmibot.mapping.service.ZoneEndpointResolver zoneEndpoints,com.hsmibot.mapping.service.KeepOutLookup keepOut,com.hsmibot.mapping.service.ActiveMaps activeMaps){
   this(access,null,workflows,tasks,steps,maps,endpoints,zones,json,clock,jdbc,capabilities,handlers,zoneEndpoints,keepOut,activeMaps);
 }
 @org.springframework.beans.factory.annotation.Autowired
 public WorkflowService(HouseAccess access,com.hsmibot.house.service.HousePolicyService policies,WorkflowRepository workflows,WorkflowTaskRepository tasks,
   TaskStepRepository steps,MapRepository maps,EndpointRepository endpoints,ZoneRepository zones,
   JsonMapper json,Clock clock,JdbcTemplate jdbc,StepCapabilityRegistry capabilities,com.hsmibot.mission.execution.StepHandlerRegistry handlers,
   com.hsmibot.mapping.service.ZoneEndpointResolver zoneEndpoints,com.hsmibot.mapping.service.KeepOutLookup keepOut,com.hsmibot.mapping.service.ActiveMaps activeMaps){this.policies=policies;this.activeMaps=activeMaps;this.zoneEndpoints=zoneEndpoints;this.keepOut=keepOut;this.capabilities=capabilities;this.handlers=handlers;this.access=access;this.workflows=workflows;this.tasks=tasks;this.steps=steps;
   this.maps=maps;this.endpoints=endpoints;this.zones=zones;this.json=json;this.clock=clock;this.jdbc=jdbc;}

 private HouseMember requireWorkflowManager(Long accountId,Long houseId){
   if(policies==null)return access.owner(accountId,houseId);
   var member=access.member(accountId,houseId);
   policies.require(accountId,houseId,com.hsmibot.house.service.HousePolicyService.Permission.WORKFLOW_MANAGE);
   return member;
 }

 @Transactional public WorkflowView create(Long accountId,Long houseId,WorkflowWrite body){
   var owner=requireWorkflowManager(accountId,houseId);var now=now();var w=new Workflow();w.setHouse(owner.getHouse());
   w.setWorkflowKey(UUID.randomUUID());w.setVersionNo(1);w.setStatus(WorkflowStatus.DRAFT);w.setCreatedBy(owner.getAccount());
   w.setCreatedAt(now);write(w,body);bindMap(w,body.mapId());return view(workflows.saveAndFlush(w),true);
 }
 @Transactional public WorkflowView createComposite(Long accountId,Long houseId,WorkflowCompositeWrite body){
   var owner=requireWorkflowManager(accountId,houseId);var now=now();var w=new Workflow();w.setHouse(owner.getHouse());
   w.setWorkflowKey(UUID.randomUUID());w.setVersionNo(1);w.setStatus(WorkflowStatus.DRAFT);w.setCreatedBy(owner.getAccount());
   w.setCreatedAt(now);w.setWorkflowName(body.name());w.setDescription(body.description());
   w.setTemplate(Boolean.TRUE.equals(body.template()));
   w.setVariableContract(normalize(read(body.variableContract()),32768,"variableContract"));
   w=workflows.saveAndFlush(w);
   var taskList=new ArrayList<CompositeTaskWrite>();
   if(body.tasks()!=null&&!body.tasks().isEmpty()) taskList.addAll(body.tasks());
   else if(body.steps()!=null&&!body.steps().isEmpty()) taskList.add(new CompositeTaskWrite("Lộ trình thực hiện","SEQUENCE","",true,DefinitionStatus.ENABLED,body.steps()));
   int taskSeq=1;
   for(var tw:taskList){
     var t=new WorkflowTask();t.setWorkflow(w);
     t.setTaskName(tw.name()!=null&&!tw.name().isBlank()?tw.name():"Công việc "+taskSeq);
     t.setTaskType(tw.taskType()!=null&&!tw.taskType().isBlank()?tw.taskType():"SEQUENCE");
     t.setDescription(tw.description());t.setSequenceNo(taskSeq++);
     t.setRequired(tw.required()==null||tw.required());
     t.setStatus(tw.status()!=null?tw.status():DefinitionStatus.ENABLED);
     t.setCreatedAt(now);t=tasks.saveAndFlush(t);
     if(tw.steps()!=null){
       int stepSeq=1;
       for(var sw:tw.steps()){
         var s=new TaskStep();s.setWorkflowTask(t);
         s.setSequenceNo(stepSeq++);s.setCreatedAt(now);
         write(s,sw);steps.saveAndFlush(s);
       }
     }
   }
   bindMap(w,body.mapId());workflows.saveAndFlush(w);
   if(Boolean.TRUE.equals(body.activateNow())){
     return activate(accountId,houseId,w.getWorkflowId());
   }
   return view(w,true);
 }
 @Transactional public WorkflowView updateComposite(Long accountId,Long houseId,Long workflowId,WorkflowCompositeWrite body){
   requireWorkflowManager(accountId,houseId);var now=now();var w=editable(houseId,workflowId);
   w.setWorkflowName(body.name());w.setDescription(body.description());
   if(body.variableContract()!=null) w.setVariableContract(normalize(read(body.variableContract()),32768,"variableContract"));
   w.setUpdatedBy(access.account(accountId));w.setUpdatedAt(now);w=workflows.saveAndFlush(w);
   var existingTasks=tasks.findByWorkflowWorkflowIdOrderBySequenceNo(workflowId);
   for(var et:existingTasks){
     steps.deleteAll(steps.findByWorkflowTaskWorkflowTaskIdOrderBySequenceNo(et.getWorkflowTaskId()));
   }
   steps.flush();
   tasks.deleteAll(existingTasks);
   tasks.flush();
   var taskList=new ArrayList<CompositeTaskWrite>();
   if(body.tasks()!=null&&!body.tasks().isEmpty()) taskList.addAll(body.tasks());
   else if(body.steps()!=null&&!body.steps().isEmpty()) taskList.add(new CompositeTaskWrite("Lộ trình thực hiện","SEQUENCE","",true,DefinitionStatus.ENABLED,body.steps()));
   int taskSeq=1;
   for(var tw:taskList){
     var t=new WorkflowTask();t.setWorkflow(w);
     t.setTaskName(tw.name()!=null&&!tw.name().isBlank()?tw.name():"Công việc "+taskSeq);
     t.setTaskType(tw.taskType()!=null&&!tw.taskType().isBlank()?tw.taskType():"SEQUENCE");
     t.setDescription(tw.description());t.setSequenceNo(taskSeq++);
     t.setRequired(tw.required()==null||tw.required());
     t.setStatus(tw.status()!=null?tw.status():DefinitionStatus.ENABLED);
     t.setCreatedAt(now);t=tasks.saveAndFlush(t);
     if(tw.steps()!=null){
       int stepSeq=1;
       for(var sw:tw.steps()){
         var s=new TaskStep();s.setWorkflowTask(t);
         s.setSequenceNo(stepSeq++);s.setCreatedAt(now);
         write(s,sw);steps.saveAndFlush(s);
       }
     }
   }
   bindMap(w,body.mapId());workflows.saveAndFlush(w);
   if(Boolean.TRUE.equals(body.activateNow())){
     return activate(accountId,houseId,w.getWorkflowId());
   }
   return view(w,true);
 }
 @Transactional(readOnly=true) public PageView<WorkflowView> list(Long accountId,Long houseId,WorkflowStatus status,int page,int size){
   var member=access.member(accountId,houseId);var pageable=HouseAccess.page(page,size);
   boolean canManage=member.getRole()==MemberRole.OWNER||(policies!=null&&policies.hasPermission(accountId,houseId,com.hsmibot.house.service.HousePolicyService.Permission.WORKFLOW_MANAGE));
   if(!canManage){ if(status!=null&&status!=WorkflowStatus.ACTIVE) throw error(403,"WORKFLOW_ACCESS_DENIED","Thành viên chỉ được xem workflow đang hoạt động.");status=WorkflowStatus.ACTIVE; }
   Page<Workflow> result=!canManage?workflows.memberVisible(houseId,pageable):status==null?workflows.userVisible(houseId,pageable):workflows.userVisible(houseId,status,pageable);
   var items=result.getContent().stream().map(w->view(w,false)).toList();return new PageView<>(items,page,size,result.getTotalElements(),result.getTotalPages());
 }
 @Transactional(readOnly=true) public WorkflowView get(Long accountId,Long houseId,Long workflowId){
   var member=access.member(accountId,houseId);var w=find(houseId,workflowId);
   boolean canManage=member.getRole()==MemberRole.OWNER||(policies!=null&&policies.hasPermission(accountId,houseId,com.hsmibot.house.service.HousePolicyService.Permission.WORKFLOW_MANAGE));
   if(!canManage&&(w.getStatus()!=WorkflowStatus.ACTIVE||!workflows.memberCanRead(houseId,workflowId)))throw error(403,"WORKFLOW_ACCESS_DENIED","Thành viên chỉ được xem workflow đang hoạt động.");
   return view(w,true);
 }
 @Transactional public WorkflowView update(Long accountId,Long houseId,Long workflowId,WorkflowWrite body){
   requireWorkflowManager(accountId,houseId);var w=editable(houseId,workflowId);write(w,body);bindMap(w,body.mapId());w.setUpdatedBy(access.account(accountId));w.setUpdatedAt(now());return view(workflows.saveAndFlush(w),true);
 }
 @Transactional public Deleted delete(Long accountId,Long houseId,Long workflowId){
   requireWorkflowManager(accountId,houseId);var w=editable(houseId,workflowId);
   long uses=jdbc.queryForObject("select count(*) from mission where workflow_id=?",Long.class,workflowId);
   if(uses>0||workflows.existsByPreviousWorkflowWorkflowId(workflowId))throw error(409,"WORKFLOW_IN_USE","Workflow đã được sử dụng hoặc có version kế tiếp.");
   workflows.delete(w);return new Deleted(workflowId);
 }
 @Transactional public TaskView addTask(Long accountId,Long houseId,Long workflowId,TaskWrite body){
   requireWorkflowManager(accountId,houseId);var w=editable(houseId,workflowId);var t=new WorkflowTask();t.setWorkflow(w);
   t.setSequenceNo((int)tasks.countByWorkflowWorkflowId(workflowId)+1);t.setCreatedAt(now());write(t,body);return task(tasks.saveAndFlush(t),true);
 }
 @Transactional public TaskView updateTask(Long accountId,Long houseId,Long workflowId,Long taskId,TaskWrite body){
   requireWorkflowManager(accountId,houseId);editable(houseId,workflowId);var t=task(workflowId,taskId);write(t,body);t.setUpdatedAt(now());return task(tasks.saveAndFlush(t),true);
 }
 @Transactional public Deleted deleteTask(Long accountId,Long houseId,Long workflowId,Long taskId){
   requireWorkflowManager(accountId,houseId);editable(houseId,workflowId);var t=task(workflowId,taskId);tasks.delete(t);compactTasks(workflowId);return new Deleted(taskId);
 }
 @Transactional public StepView addStep(Long accountId,Long houseId,Long workflowId,Long taskId,StepWrite body){
   requireWorkflowManager(accountId,houseId);editable(houseId,workflowId);var t=task(workflowId,taskId);var s=new TaskStep();s.setWorkflowTask(t);
   s.setSequenceNo((int)steps.countByWorkflowTaskWorkflowTaskId(taskId)+1);s.setCreatedAt(now());write(s,body);return step(steps.saveAndFlush(s));
 }
 @Transactional public StepView updateStep(Long accountId,Long houseId,Long workflowId,Long taskId,Long stepId,StepWrite body){
   requireWorkflowManager(accountId,houseId);editable(houseId,workflowId);task(workflowId,taskId);var s=step(taskId,stepId);write(s,body);s.setUpdatedAt(now());return step(steps.saveAndFlush(s));
 }
 @Transactional public Deleted deleteStep(Long accountId,Long houseId,Long workflowId,Long taskId,Long stepId){
   requireWorkflowManager(accountId,houseId);editable(houseId,workflowId);task(workflowId,taskId);steps.delete(step(taskId,stepId));compactSteps(taskId);return new Deleted(stepId);
 }
 @Transactional public WorkflowView reorderTasks(Long accountId,Long houseId,Long workflowId,OrderWrite order){
   requireWorkflowManager(accountId,houseId);editable(houseId,workflowId);var list=tasks.findByWorkflowWorkflowIdOrderBySequenceNo(workflowId);reorder(order.ids(),list,WorkflowTask::getWorkflowTaskId,WorkflowTask::setSequenceNo,tasks::saveAllAndFlush);return view(find(houseId,workflowId),true);
 }
 @Transactional public WorkflowView reorderSteps(Long accountId,Long houseId,Long workflowId,Long taskId,OrderWrite order){
   requireWorkflowManager(accountId,houseId);editable(houseId,workflowId);task(workflowId,taskId);var list=steps.findByWorkflowTaskWorkflowTaskIdOrderBySequenceNo(taskId);reorder(order.ids(),list,TaskStep::getTaskStepId,TaskStep::setSequenceNo,steps::saveAllAndFlush);return view(find(houseId,workflowId),true);
 }
 @Transactional public WorkflowView newVersion(Long accountId,Long houseId,Long workflowId){
   var owner=requireWorkflowManager(accountId,houseId);var source=find(houseId,workflowId);
   if(source.getStatus()==WorkflowStatus.DRAFT||source.getStatus()==WorkflowStatus.ARCHIVED)throw error(409,"WORKFLOW_VERSION_CONFLICT","Chỉ tạo version từ ACTIVE hoặc INACTIVE.");
   var lineage=workflows.lockLineage(houseId,source.getWorkflowKey());int next=lineage.stream().mapToInt(Workflow::getVersionNo).max().orElse(0)+1;
   var copy=new Workflow();copy.setHouse(source.getHouse());copy.setWorkflowKey(source.getWorkflowKey());copy.setVersionNo(next);copy.setPreviousWorkflow(source);
   copy.setStatus(WorkflowStatus.DRAFT);copy.setWorkflowName(source.getWorkflowName());copy.setDescription(source.getDescription());copy.setWorkflowType(source.getWorkflowType());
   copy.setTemplate(source.getTemplate());copy.setMap(source.getMap());copy.setVariableContract(normalize(source.getVariableContract(),32768,"variableContract"));copy.setCreatedBy(owner.getAccount());copy.setCreatedAt(now());copy=workflows.saveAndFlush(copy);
   var idMap=new HashMap<Long,Long>();var originals=tasks.findByWorkflowWorkflowIdOrderBySequenceNo(source.getWorkflowId());
   for(var oldTask:originals){var nt=new WorkflowTask();nt.setWorkflow(copy);nt.setTaskName(oldTask.getTaskName());nt.setTaskType(oldTask.getTaskType());nt.setDescription(oldTask.getDescription());nt.setSequenceNo(oldTask.getSequenceNo());nt.setRequired(oldTask.getRequired());nt.setStatus(oldTask.getStatus());nt.setCreatedAt(now());nt=tasks.saveAndFlush(nt);
     for(var old:steps.findByWorkflowTaskWorkflowTaskIdOrderBySequenceNo(oldTask.getWorkflowTaskId())){var ns=cloneStep(old,nt);ns=steps.saveAndFlush(ns);idMap.put(old.getTaskStepId(),ns.getTaskStepId());}}
   for(var nt:tasks.findByWorkflowWorkflowIdOrderBySequenceNo(copy.getWorkflowId()))for(var ns:steps.findByWorkflowTaskWorkflowTaskIdOrderBySequenceNo(nt.getWorkflowTaskId())){ns.setInputContract(remap(ns.getInputContract(),idMap));steps.save(ns);}steps.flush();
   return view(copy,true);
 }
 @Transactional(readOnly=true) public ValidationView validate(Long accountId,Long houseId,Long workflowId){requireWorkflowManager(accountId,houseId);return validation(find(houseId,workflowId));}
 @Transactional public WorkflowView activate(Long accountId,Long houseId,Long workflowId){
   requireWorkflowManager(accountId,houseId);var target=find(houseId,workflowId);var lineage=workflows.lockLineage(houseId,target.getWorkflowKey());
   target=lineage.stream().filter(w->w.getWorkflowId().equals(workflowId)).findFirst().orElseThrow();
   if(target.getStatus()!=WorkflowStatus.DRAFT)throw error(409,"WORKFLOW_NOT_EDITABLE","Chỉ DRAFT được kích hoạt.");bindMap(target,null);var result=validation(target);
   if(!result.valid())throw error(409,"WORKFLOW_VALIDATION_FAILED",result.issues().getFirst().message());
   for(var w:lineage)if(w.getStatus()==WorkflowStatus.ACTIVE){w.setStatus(WorkflowStatus.INACTIVE);w.setUpdatedAt(now());w.setUpdatedBy(access.account(accountId));workflows.saveAndFlush(w);}
   target.setStatus(WorkflowStatus.ACTIVE);target.setUpdatedAt(now());target.setUpdatedBy(access.account(accountId));return view(workflows.saveAndFlush(target),true);
 }
 @Transactional public WorkflowView deactivate(Long accountId,Long houseId,Long workflowId){requireWorkflowManager(accountId,houseId);var w=locked(houseId,workflowId);if(w.getStatus()!=WorkflowStatus.ACTIVE)throw error(409,"WORKFLOW_VERSION_CONFLICT","Chỉ ACTIVE được vô hiệu hóa.");w.setStatus(WorkflowStatus.INACTIVE);w.setUpdatedBy(access.account(accountId));w.setUpdatedAt(now());return view(workflows.saveAndFlush(w),true);}
 @Transactional public WorkflowView archive(Long accountId,Long houseId,Long workflowId){requireWorkflowManager(accountId,houseId);var w=locked(houseId,workflowId);if(w.getStatus()!=WorkflowStatus.INACTIVE)throw error(409,"WORKFLOW_VERSION_CONFLICT","Chỉ INACTIVE được lưu trữ.");w.setStatus(WorkflowStatus.ARCHIVED);w.setUpdatedBy(access.account(accountId));w.setUpdatedAt(now());return view(workflows.saveAndFlush(w),true);}
 public Capabilities capabilities(){return new Capabilities(Map.of("stepType","NAVIGATE","actions",List.of("MOVE_TO_POINT","PATROL_ZONE","DOCK"),"maxSpeedMps",0.20),List.copyOf(TYPES),List.copyOf(SOURCES),List.copyOf(SCOPES),"1",capabilities.catalog());}

 private ValidationView validation(Workflow w){var issues=new ArrayList<ValidationIssue>();RobotMap map=w.getMap()!=null?w.getMap():activeMaps.find(w.getHouse().getHouseId()).orElse(null);if(map==null||!"READY".equals(map.getStatus()))issues.add(issue("map","WORKFLOW_MAP_NOT_FOUND","Workflow cần Map READY (Map gắn với Workflow hoặc Map đang dùng của House)."));
   var ts=tasks.findByWorkflowWorkflowIdOrderBySequenceNo(w.getWorkflowId());if(ts.stream().noneMatch(t->t.getStatus()==DefinitionStatus.ENABLED))issues.add(issue("tasks","WORKFLOW_VALIDATION_FAILED","Workflow cần ít nhất một Task ENABLED."));checkSequence(ts.stream().map(WorkflowTask::getSequenceNo).toList(),"tasks",issues);
   var tree=new LinkedHashMap<Long,List<TaskStep>>();var executionOrder=new HashMap<Long,Integer>();var sequence=new ArrayList<StepView>();int rank=0;
   for(var t:ts){var ss=steps.findByWorkflowTaskWorkflowTaskIdOrderBySequenceNo(t.getWorkflowTaskId());tree.put(t.getWorkflowTaskId(),ss);if(t.getStatus()==DefinitionStatus.ENABLED)for(var s:ss)if(s.getStatus()==DefinitionStatus.ENABLED){executionOrder.put(s.getTaskStepId(),rank++);sequence.add(step(s));}}
   validateVariableContract(read(w.getVariableContract()),issues);
   for(var t:ts){var ss=tree.get(t.getWorkflowTaskId());if(t.getStatus()==DefinitionStatus.ENABLED&&t.getRequired()&&ss.stream().noneMatch(s->s.getStatus()==DefinitionStatus.ENABLED))issues.add(issue("tasks."+t.getWorkflowTaskId(),"WORKFLOW_VALIDATION_FAILED","Task bắt buộc cần Step ENABLED."));checkSequence(ss.stream().map(TaskStep::getSequenceNo).toList(),"tasks."+t.getWorkflowTaskId()+".steps",issues);if(t.getStatus()==DefinitionStatus.ENABLED)for(var s:ss)if(s.getStatus()==DefinitionStatus.ENABLED){validateStep(s,map,sequence,issues);validateInputReferences(s,executionOrder,issues);}}
   return new ValidationView(issues.isEmpty(),List.copyOf(issues));}
 /** NAVIGATE is checked against the House Map here; every other action is validated by its installed execution handler. */
 private void validateStep(TaskStep s,RobotMap map,List<StepView> sequence,List<ValidationIssue> issues){String path="steps."+s.getTaskStepId();if("CAPTURE_MEDIA".equals(s.getAction())){issues.add(issue(path+".action","WORKFLOW_ACTION_RETIRED","CAPTURE_MEDIA moved to independent capture requests."));return;}if(!"NAVIGATE".equals(s.getStepType())){var handler=handlers.find(s.getStepType(),s.getAction());if(handler.isEmpty()){issues.add(issue(path+".action","WORKFLOW_ACTION_NOT_EXECUTABLE","Chưa có handler thực thi "+s.getStepType()+"/"+s.getAction()+"."));return;}for(var problem:handler.get().validate(step(s),sequence))issues.add(issue(path,"WORKFLOW_STATIC_CONFIG_INVALID",problem));return;}var c=read(s.getStaticConfig());number(c,"maxSpeed",0.0,0.20,path,issues,false);String a=s.getAction();
   if("MOVE_TO_POINT".equals(a)){String key=text(c,"endpointKey");if(key==null)issues.add(issue(path+".staticConfig.endpointKey","WORKFLOW_STATIC_CONFIG_INVALID","endpointKey là bắt buộc."));else if(map!=null){var ep=endpoints.findByMapMapIdAndEndpointKey(map.getMapId(),key).filter(e->"ACTIVE".equals(e.getStatus()));if(ep.isEmpty())issues.add(issue(path,"WORKFLOW_ENDPOINT_NOT_FOUND","Endpoint không tồn tại trên Map của House."));else{String type=ep.get().getEndpointType();if(type!=null&&com.hsmibot.mission.route.MissionRoutePlanner.NON_NAVIGABLE_ENDPOINT_TYPES.contains(type))issues.add(issue(path,"EXIT_ENDPOINT_NOT_NAVIGABLE","Endpoint EXIT không dùng cho MOVE_TO_POINT."));else if(keepOut.inside(map,ep.get().getPositionX().doubleValue(),ep.get().getPositionY().doubleValue()))issues.add(issue(path,"TARGET_IN_KEEP_OUT","Endpoint nằm trong Zone cấm vào."));}}allow(c,Set.of("schemaVersion","endpointKey","maxSpeed"),path,issues);
   }else if("PATROL_ZONE".equals(a)){String key=text(c,"zoneKey");var zone=map==null||key==null?Optional.<com.hsmibot.mapping.entity.Zone>empty():zones.findByMapMapIdAndZoneKey(map.getMapId(),key).filter(z->"ACTIVE".equals(z.getStatus()));if(key!=null&&zone.isEmpty())issues.add(issue(path,"WORKFLOW_ZONE_NOT_FOUND","Zone không tồn tại trên Map của House."));else if(zone.isPresent()){String zoneType=zone.get().getZoneType();if(!"SPEED".equals(zoneType)&&!"FREE_SPEED".equals(zoneType))issues.add(issue(path,"PATROL_ZONE_TYPE_INVALID","PATROL_ZONE chỉ dùng Zone SPEED hoặc FREE_SPEED."));int count=zoneEndpoints.endpoints(zone.get()).size();if(count==0)issues.add(issue(path,"PATROL_ZONE_NO_ENDPOINTS","Zone chưa được gán Endpoint ACTIVE nào."));else if(count>com.hsmibot.mission.execution.PatrolZoneHandler.MAX_ENDPOINTS)issues.add(issue(path,"PATROL_ZONE_TOO_MANY_ENDPOINTS","Zone có hơn "+com.hsmibot.mission.execution.PatrolZoneHandler.MAX_ENDPOINTS+" Endpoint."));else if(zoneEndpoints.endpoints(zone.get()).stream().anyMatch(e->{String type=e.getEndpointType();return keepOut.inside(map,e.getPositionX().doubleValue(),e.getPositionY().doubleValue())||(type!=null&&com.hsmibot.mission.route.MissionRoutePlanner.NON_NAVIGABLE_ENDPOINT_TYPES.contains(type));}))issues.add(issue(path,"EXIT_ENDPOINT_NOT_NAVIGABLE","Zone tuần tra chứa Endpoint EXIT hoặc điểm trong KEEP_OUT."));}handlers.find(s.getStepType(),a).ifPresent(h->h.validate(step(s),sequence).forEach(problem->issues.add(issue(path,"WORKFLOW_STATIC_CONFIG_INVALID",problem))));
   }else if("DOCK".equals(a)){String key=text(c,"dockEndpointKey");var dock=map==null||key==null?Optional.<com.hsmibot.mapping.entity.Endpoint>empty():endpoints.findByMapMapIdAndEndpointKey(map.getMapId(),key).filter(e->"ACTIVE".equals(e.getStatus()));if(key==null)issues.add(issue(path,"WORKFLOW_STATIC_CONFIG_INVALID","dockEndpointKey là bắt buộc."));else if(map!=null&&dock.isEmpty())issues.add(issue(path,"WORKFLOW_ENDPOINT_NOT_FOUND","Dock endpoint không tồn tại trên Map của House."));else if(dock.isPresent()&&dock.get().getEndpointType()!=null&&!com.hsmibot.mission.route.MissionRoutePlanner.DOCK_ENDPOINT_TYPES.contains(dock.get().getEndpointType()))issues.add(issue(path,"DOCK_ENDPOINT_TYPE_INVALID","DOCK cần Endpoint loại CHARGER hoặc PARK."));else if(map!=null&&dock.isPresent()&&keepOut.inside(map,dock.get().getPositionX().doubleValue(),dock.get().getPositionY().doubleValue()))issues.add(issue(path,"TARGET_IN_KEEP_OUT","Dock endpoint nằm trong Zone cấm vào."));allow(c,Set.of("schemaVersion","dockEndpointKey","maxSpeed"),path,issues);handlers.find(s.getStepType(),a).ifPresent(h->h.validate(step(s),sequence).forEach(problem->issues.add(issue(path,"WORKFLOW_STATIC_CONFIG_INVALID",problem))));
   }else issues.add(issue(path+".action","WORKFLOW_STATIC_CONFIG_INVALID","Action NAVIGATE không được hỗ trợ."));
   if(!(c.get("schemaVersion") instanceof Number n)||n.intValue()!=1)issues.add(issue(path+".staticConfig.schemaVersion","WORKFLOW_STATIC_CONFIG_INVALID","schemaVersion phải bằng 1."));
   validateInputContract(read(s.getInputContract()),path+".inputContract",issues);validateOutputMapping(read(s.getOutputMapping()),path+".outputMapping",issues);
 }
 @SuppressWarnings("unchecked") private void validateVariableContract(Map<String,Object> c,List<ValidationIssue> issues){if(c.isEmpty())return;contractRoot(c,"variables","variableContract",issues);Object vars=c.get("variables");if(vars instanceof Map<?,?> all){if(all.size()>100)issues.add(issue("variableContract.variables","WORKFLOW_VARIABLE_CONTRACT_INVALID","Tối đa 100 biến."));for(var e:all.entrySet()){String key=String.valueOf(e.getKey());if(!key.matches("[A-Za-z][A-Za-z0-9_]{0,63}"))issues.add(issue("variableContract.variables."+key,"WORKFLOW_VARIABLE_CONTRACT_INVALID","Tên biến không hợp lệ."));if(!(e.getValue() instanceof Map<?,?> raw)){issues.add(issue("variableContract.variables."+key,"WORKFLOW_VARIABLE_CONTRACT_INVALID","Khai báo biến phải là object."));continue;}var d=(Map<String,Object>)raw;if(!TYPES.contains(text(d,"type")))issues.add(issue("variableContract.variables."+key+".type","WORKFLOW_VARIABLE_CONTRACT_INVALID","Kiểu biến không được hỗ trợ."));if(!(d.get("required") instanceof Boolean)||!(d.get("allowMissionOverride") instanceof Boolean)||!(d.get("snapshotInResult") instanceof Boolean))issues.add(issue("variableContract.variables."+key,"WORKFLOW_VARIABLE_CONTRACT_INVALID","required, allowMissionOverride và snapshotInResult phải là boolean."));}}}
 @SuppressWarnings("unchecked") private void validateInputContract(Map<String,Object> c,String path,List<ValidationIssue> issues){if(c.isEmpty())return;contractRoot(c,"parameters",path,issues);if(c.get("parameters") instanceof Map<?,?> all)for(var e:all.entrySet()){if(!(e.getValue() instanceof Map<?,?> raw)){issues.add(issue(path,"WORKFLOW_INPUT_CONTRACT_INVALID","Parameter phải là object."));continue;}var d=(Map<String,Object>)raw;if(!TYPES.contains(text(d,"type")))issues.add(issue(path+"."+e.getKey(),"WORKFLOW_INPUT_CONTRACT_INVALID","Kiểu parameter không hợp lệ."));Object src=d.get("source");if(!(src instanceof Map<?,?> sm)||!SOURCES.contains(text((Map<String,Object>)sm,"kind")))issues.add(issue(path+"."+e.getKey()+".source","WORKFLOW_INPUT_CONTRACT_INVALID","Nguồn input không hợp lệ."));}}
 @SuppressWarnings("unchecked") private void validateInputReferences(TaskStep step,Map<Long,Integer> order,List<ValidationIssue> issues){var c=read(step.getInputContract());if(!(c.get("parameters") instanceof Map<?,?> all))return;Integer current=order.get(step.getTaskStepId());for(var e:all.entrySet()){if(!(e.getValue() instanceof Map<?,?> raw))continue;Object source=((Map<String,Object>)raw).get("source");if(!(source instanceof Map<?,?> sm))continue;var src=(Map<String,Object>)sm;if(!"PREVIOUS_STEP_OUTPUT".equals(text(src,"kind")))continue;Object value=src.get("stepId");if(!(value instanceof Number n)||current==null||!order.containsKey(n.longValue())||order.get(n.longValue())>=current)issues.add(issue("steps."+step.getTaskStepId()+".inputContract."+e.getKey()+".source.stepId","WORKFLOW_INPUT_CONTRACT_INVALID","stepId phải tham chiếu Step ENABLED đứng trước trong cùng Workflow."));}}
 @SuppressWarnings("unchecked") private void validateOutputMapping(Map<String,Object> c,String path,List<ValidationIssue> issues){if(c.isEmpty())return;contractRoot(c,"bindings",path,issues);if(c.get("bindings") instanceof Map<?,?> all)for(var e:all.entrySet()){if(!(e.getValue() instanceof Map<?,?> raw)){issues.add(issue(path,"WORKFLOW_OUTPUT_MAPPING_INVALID","Binding phải là object."));continue;}var d=(Map<String,Object>)raw;if(!TYPES.contains(text(d,"type")))issues.add(issue(path+"."+e.getKey(),"WORKFLOW_OUTPUT_MAPPING_INVALID","Kiểu output không hợp lệ."));Object target=d.get("target");if(!(target instanceof Map<?,?> tm)||!SCOPES.contains(text((Map<String,Object>)tm,"scope")))issues.add(issue(path+"."+e.getKey()+".target","WORKFLOW_OUTPUT_MAPPING_INVALID","Scope output không hợp lệ."));}}
 private void contractRoot(Map<String,Object> c,String child,String path,List<ValidationIssue> issues){if(c.isEmpty())return;Object v=c.get("schemaVersion");if(!(v instanceof Number n)||n.intValue()!=1)issues.add(issue(path,"WORKFLOW_INPUT_CONTRACT_INVALID","schemaVersion phải bằng 1."));if(!(c.get(child) instanceof Map))issues.add(issue(path,"WORKFLOW_INPUT_CONTRACT_INVALID",child+" phải là JSON object."));}
 private void allow(Map<String,Object> c,Set<String> allowed,String path,List<ValidationIssue> issues){for(String k:c.keySet())if(!allowed.contains(k))issues.add(issue(path+"."+k,"WORKFLOW_STATIC_CONFIG_INVALID","Field không được hỗ trợ."));}
 private void number(Map<String,Object> c,String key,double min,double max,String path,List<ValidationIssue> issues,boolean required){Object v=c.get(key);if(v==null){if(required)issues.add(issue(path,"WORKFLOW_STATIC_CONFIG_INVALID",key+" là bắt buộc."));return;}if(!(v instanceof Number n)||!Double.isFinite(n.doubleValue())||n.doubleValue()<=min||n.doubleValue()>max)issues.add(issue(path+"."+key,"WORKFLOW_STATIC_CONFIG_INVALID",key+" không hợp lệ."));}
 private void range(Map<String,Object> c,String key,double min,double max,String path,List<ValidationIssue> issues,boolean required){Object v=c.get(key);if(v==null){if(required)issues.add(issue(path,"WORKFLOW_STATIC_CONFIG_INVALID",key+" là bắt buộc."));return;}if(!(v instanceof Number n)||!Double.isFinite(n.doubleValue())||n.doubleValue()<min||n.doubleValue()>max)issues.add(issue(path+"."+key,"WORKFLOW_STATIC_CONFIG_INVALID",key+" không hợp lệ."));}
 private void checkSequence(List<Integer> values,String path,List<ValidationIssue> issues){for(int i=0;i<values.size();i++)if(values.get(i)==null||values.get(i)!=i+1){issues.add(issue(path,"WORKFLOW_VALIDATION_FAILED","sequenceNo phải liên tục từ 1."));break;}}

 private static Long mapId(Workflow w){return w.getMap()==null?null:w.getMap().getMapId();}
 /**
  * An explicit mapId must be a Map of the same House. Without one the current Map stays; a still unbound workflow with
  * a NAVIGATE step is bound to the House Active Map (if any), so endpointKey/zoneKey never resolve on an arbitrary Map.
  */
 private void bindMap(Workflow w,Long mapId){
   Long houseId=w.getHouse().getHouseId();
   if(mapId!=null){w.setMap(maps.findByMapIdAndHouseHouseId(mapId,houseId).orElseThrow(()->error(404,"MAP_NOT_FOUND","Map không thuộc House.")));return;}
   if(w.getMap()!=null||w.getWorkflowId()==null||!navigates(w.getWorkflowId()))return;
   activeMaps.find(houseId).ifPresent(w::setMap);
 }
 private boolean navigates(Long workflowId){
   return steps.findByWorkflowTaskWorkflowWorkflowIdOrderByWorkflowTaskSequenceNoAscSequenceNoAsc(workflowId).stream().anyMatch(s->"NAVIGATE".equals(s.getStepType()));
 }
 private void write(Workflow w,WorkflowWrite b){w.setWorkflowName(b.name());w.setDescription(b.description());w.setTemplate(b.template());w.setVariableContract(normalize(b.variableContract(),32768,"variableContract"));}
 private void write(WorkflowTask t,TaskWrite b){t.setTaskName(b.name());t.setTaskType(b.taskType());t.setDescription(b.description());t.setRequired(b.required());t.setStatus(b.status());}
 private void write(TaskStep s,StepWrite b){if("CAPTURE_MEDIA".equalsIgnoreCase(b.action()))throw error(400,"WORKFLOW_ACTION_RETIRED","Use independent capture requests.");s.setStepName(b.name());s.setStepType(b.stepType());s.setAction(b.action());s.setDescription(b.description());s.setTimeoutSeconds(b.timeoutSeconds());s.setRetryCount(b.retryCount());s.setRetryDelaySeconds(b.retryDelaySeconds());s.setStatus(b.status());s.setConditionExpression(null);s.setStaticConfig(normalize(b.staticConfig(),16384,"staticConfig"));s.setInputContract(normalize(b.inputContract(),32768,"inputContract"));s.setOutputMapping(normalize(b.outputMapping(),16384,"outputMapping"));}
 private TaskStep cloneStep(TaskStep o,WorkflowTask t){var n=new TaskStep();n.setWorkflowTask(t);n.setStepName(o.getStepName());n.setStepType(o.getStepType());n.setAction(o.getAction());n.setDescription(o.getDescription());n.setSequenceNo(o.getSequenceNo());n.setStaticConfig(normalize(o.getStaticConfig(),16384,"staticConfig"));n.setInputContract(normalize(o.getInputContract(),32768,"inputContract"));n.setOutputMapping(normalize(o.getOutputMapping(),16384,"outputMapping"));n.setTimeoutSeconds(o.getTimeoutSeconds());n.setRetryCount(o.getRetryCount());n.setRetryDelaySeconds(o.getRetryDelaySeconds());n.setStatus(o.getStatus());n.setCreatedAt(now());return n;}
 private Map<String,Object> remap(Map<String,Object> raw,Map<Long,Long> ids){var value=normalize(raw,32768,"inputContract");remapNode(value,ids);return value;}
 @SuppressWarnings("unchecked") private void remapNode(Object v,Map<Long,Long> ids){if(v instanceof Map<?,?> m){var x=(Map<String,Object>)m;if(x.get("stepId") instanceof Number n&&ids.containsKey(n.longValue()))x.put("stepId",ids.get(n.longValue()));for(var child:x.values())remapNode(child,ids);}else if(v instanceof List<?> l)for(var child:l)remapNode(child,ids);}
 private void compactTasks(Long wid){var list=tasks.findByWorkflowWorkflowIdOrderBySequenceNo(wid);for(int i=0;i<list.size();i++)list.get(i).setSequenceNo(100000+i);tasks.saveAllAndFlush(list);for(int i=0;i<list.size();i++)list.get(i).setSequenceNo(i+1);tasks.saveAllAndFlush(list);}
 private void compactSteps(Long tid){var list=steps.findByWorkflowTaskWorkflowTaskIdOrderBySequenceNo(tid);for(int i=0;i<list.size();i++)list.get(i).setSequenceNo(100000+i);steps.saveAllAndFlush(list);for(int i=0;i<list.size();i++)list.get(i).setSequenceNo(i+1);steps.saveAllAndFlush(list);}
 private <T> void reorder(List<Long> ids,List<T> values,java.util.function.Function<T,Long> id,java.util.function.BiConsumer<T,Integer> set,java.util.function.Consumer<List<T>> flush){if(ids.size()!=values.size()||new HashSet<>(ids).size()!=ids.size()||!new HashSet<>(values.stream().map(id).toList()).equals(new HashSet<>(ids)))throw error(400,"WORKFLOW_STEP_ORDER_INVALID","Danh sách thứ tự phải chứa đúng toàn bộ ID một lần.");var byId=new HashMap<Long,T>();values.forEach(v->byId.put(id.apply(v),v));for(int i=0;i<values.size();i++)set.accept(values.get(i),100000+i);flush.accept(values);var ordered=new ArrayList<T>();for(int i=0;i<ids.size();i++){var v=byId.get(ids.get(i));set.accept(v,i+1);ordered.add(v);}flush.accept(ordered);}
 private Workflow editable(Long hid,Long wid){var w=locked(hid,wid);if(w.getStatus()!=WorkflowStatus.DRAFT)throw error(409,"WORKFLOW_NOT_EDITABLE","Chỉ workflow DRAFT được chỉnh sửa.");return w;}
 /** System workflows (Direct Goal) do not exist for the Workflow API. */
 private Workflow locked(Long hid,Long wid){return workflows.lock(hid,wid).filter(w->!Workflow.hidden(w)).orElseThrow(()->notFound());}
 private Workflow find(Long h,Long w){return workflows.findByHouseHouseIdAndWorkflowId(h,w).filter(x->!Workflow.hidden(x)).orElseThrow(()->notFound());}
 private WorkflowTask task(Long w,Long t){return tasks.findByWorkflowWorkflowIdAndWorkflowTaskId(w,t).orElseThrow(()->error(404,"WORKFLOW_TASK_NOT_FOUND","Không tìm thấy Task trong Workflow."));}
 private TaskStep step(Long t,Long s){return steps.findByWorkflowTaskWorkflowTaskIdAndTaskStepId(t,s).orElseThrow(()->error(404,"WORKFLOW_STEP_NOT_FOUND","Không tìm thấy Step trong Task."));}
 private WorkflowView view(Workflow w,boolean tree){
    if(!tree)return new WorkflowView(w.getWorkflowId(),w.getHouse().getHouseId(),w.getWorkflowKey(),w.getVersionNo(),w.getPreviousWorkflow()==null?null:w.getPreviousWorkflow().getWorkflowId(),w.getWorkflowName(),w.getDescription(),w.getStatus(),w.getTemplate(),read(w.getVariableContract()),w.getCreatedBy()==null?null:w.getCreatedBy().getAccountId(),w.getUpdatedBy()==null?null:w.getUpdatedBy().getAccountId(),w.getCreatedAt(),w.getUpdatedAt(),List.of(),mapId(w));
    var taskList=tasks.findByWorkflowWorkflowIdOrderBySequenceNo(w.getWorkflowId());
    var allSteps=steps.findByWorkflowTaskWorkflowWorkflowIdOrderByWorkflowTaskSequenceNoAscSequenceNoAsc(w.getWorkflowId());
    var stepsByTask=allSteps.stream().collect(java.util.stream.Collectors.groupingBy(s->s.getWorkflowTask().getWorkflowTaskId(),java.util.LinkedHashMap::new,java.util.stream.Collectors.toList()));
    var tv=taskList.stream().map(t->new TaskView(t.getWorkflowTaskId(),t.getTaskName(),t.getTaskType(),t.getDescription(),t.getSequenceNo(),t.getRequired(),t.getStatus(),stepsByTask.getOrDefault(t.getWorkflowTaskId(),List.of()).stream().map(this::step).toList())).toList();
    return new WorkflowView(w.getWorkflowId(),w.getHouse().getHouseId(),w.getWorkflowKey(),w.getVersionNo(),w.getPreviousWorkflow()==null?null:w.getPreviousWorkflow().getWorkflowId(),w.getWorkflowName(),w.getDescription(),w.getStatus(),w.getTemplate(),read(w.getVariableContract()),w.getCreatedBy()==null?null:w.getCreatedBy().getAccountId(),w.getUpdatedBy()==null?null:w.getUpdatedBy().getAccountId(),w.getCreatedAt(),w.getUpdatedAt(),tv,mapId(w));
 }
 private TaskView task(WorkflowTask t,boolean children){return new TaskView(t.getWorkflowTaskId(),t.getTaskName(),t.getTaskType(),t.getDescription(),t.getSequenceNo(),t.getRequired(),t.getStatus(),children?steps.findByWorkflowTaskWorkflowTaskIdOrderBySequenceNo(t.getWorkflowTaskId()).stream().map(this::step).toList():List.of());}
 private StepView step(TaskStep s){return new StepView(s.getTaskStepId(),s.getStepName(),s.getStepType(),s.getAction(),s.getDescription(),s.getSequenceNo(),s.getTimeoutSeconds(),s.getRetryCount(),s.getRetryDelaySeconds(),s.getStatus(),read(s.getStaticConfig()),read(s.getInputContract()),read(s.getOutputMapping()));}
 private Map<String,Object> normalize(Map<String,Object> value,int max,String field){try{byte[] bytes=json.writeValueAsBytes(value);if(bytes.length>max)throw error(400,"WORKFLOW_STATIC_CONFIG_INVALID",field+" vượt giới hạn "+max+" byte.");return json.readValue(new String(bytes,java.nio.charset.StandardCharsets.UTF_8),new TypeReference<LinkedHashMap<String,Object>>(){});}catch(ApiException e){throw e;}catch(RuntimeException e){throw error(400,"INVALID_REQUEST",field+" không phải JSON object hợp lệ.");}}
 private Map<String,Object> read(Map<String,Object> value){return value==null?new LinkedHashMap<>():value;}
 private static String text(Map<String,Object> m,String key){Object v=m.get(key);return v instanceof String s&&!s.isBlank()?s:null;}
 private LocalDateTime now(){return LocalDateTime.ofInstant(clock.instant(),ZoneOffset.UTC);}
 private static ValidationIssue issue(String p,String c,String m){return new ValidationIssue(p,c,m);}
 private static ApiException notFound(){return error(404,"WORKFLOW_NOT_FOUND","Không tìm thấy Workflow trong House.");}
 private static ApiException error(int s,String c,String m){return new ApiException(HttpStatus.valueOf(s),c,m);}
}
