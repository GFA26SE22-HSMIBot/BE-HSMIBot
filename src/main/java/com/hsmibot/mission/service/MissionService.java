package com.hsmibot.mission.service;

import com.hsmibot.common.api.ApiException;
import com.hsmibot.house.service.HouseAccess;
import com.hsmibot.mission.api.MissionDtos;
import com.hsmibot.mission.entity.*;
import com.hsmibot.mission.repository.*;
import com.hsmibot.robot.entity.Robot;
import com.hsmibot.robot.repository.RobotRepository;
import com.hsmibot.mapping.repository.ZoneRepository;
import com.hsmibot.workflow.dto.WorkflowDtos;
import com.hsmibot.workflow.entity.DefinitionStatus;
import com.hsmibot.workflow.entity.Workflow;
import com.hsmibot.workflow.entity.WorkflowStatus;
import com.hsmibot.workflow.entity.WorkflowTask;
import com.hsmibot.workflow.entity.TaskStep;
import org.springframework.data.domain.*;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.LocalDateTime;
import java.time.Clock;
import java.time.ZoneOffset;

@Service
public class MissionService {
    private final HouseAccess access;
    private final MissionRepository missions;
    private final RobotRepository robots;
    private final MissionEventRepository events;
    private final ZoneRepository zones;
    private final Clock clock;
    private final com.hsmibot.house.service.HousePolicyService policies;
    private final com.hsmibot.workflow.service.WorkflowService workflows;
    private final com.hsmibot.workflow.repository.WorkflowRepository definitions;
    private final com.hsmibot.mission.execution.MissionExecutionService execution;
    private final tools.jackson.databind.json.JsonMapper json;
    private final com.hsmibot.workflow.repository.WorkflowTaskRepository workflowTasks;
    private final com.hsmibot.workflow.repository.TaskStepRepository workflowSteps;
    private final MissionActorResolver actors;
    private final org.springframework.beans.factory.ObjectProvider<com.hsmibot.robot.service.RobotTelemetryService> telemetry;
    private final com.hsmibot.house.service.HouseNavigationSpeedService speeds;
    public MissionService(HouseAccess a,MissionRepository m,RobotRepository r,MissionEventRepository e,ZoneRepository z,Clock c,
      com.hsmibot.house.service.HousePolicyService p,com.hsmibot.workflow.service.WorkflowService w,
      com.hsmibot.workflow.repository.WorkflowRepository d,com.hsmibot.mission.execution.MissionExecutionService x,tools.jackson.databind.json.JsonMapper j,
      com.hsmibot.workflow.repository.WorkflowTaskRepository wt,com.hsmibot.workflow.repository.TaskStepRepository ws,
      MissionActorResolver ar,
      org.springframework.beans.factory.ObjectProvider<com.hsmibot.robot.service.RobotTelemetryService> telemetry,
      com.hsmibot.house.service.HouseNavigationSpeedService speeds){
      access=a;missions=m;robots=r;events=e;zones=z;clock=c;policies=p;workflows=w;definitions=d;execution=x;json=j;workflowTasks=wt;workflowSteps=ws;actors=ar;this.telemetry=telemetry;this.speeds=speeds;
    }
    @Transactional public MissionDtos.View create(Long accountId,Long houseId,MissionDtos.Create req){return create(accountId,houseId,req,null);}
    @Transactional public MissionDtos.View create(Long accountId,Long houseId,MissionDtos.Create req,String requestKey){
      access.lock(houseId);var member=access.member(accountId,houseId);
      policies.require(accountId,houseId,com.hsmibot.house.service.HousePolicyService.Permission.MISSION_RUN);
      var robot=robots.findByRobotIdAndHouseHouseId(req.robotId(),houseId).orElseThrow(()->error(404,"ROBOT_NOT_FOUND","Robot không thuộc House."));
      robots.lock(req.robotId()).orElseThrow();
      if(req.workflowId()==null)throw error(400,"WORKFLOW_REQUIRED","Mỗi Mission cần workflowId thuộc House.");
      if(req.targetX()!=null||req.targetY()!=null)throw error(400,"MISSION_PARAMETERS_DENIED","Tọa độ lấy từ Workflow snapshot.");
      if(member.getRole()==com.hsmibot.house.entity.MemberRole.MEMBER&&req.triggerType()!=null&&!"MANUAL".equals(req.triggerType()))throw error(403,"MISSION_PARAMETERS_DENIED","MEMBER chỉ chạy thủ công.");
      if(requestKey!=null&&!requestKey.matches("[A-Za-z0-9_.:-]{1,128}"))throw error(400,"INVALID_REQUEST","Idempotency-Key không hợp lệ.");
      var fingerprint=fingerprint(req);
      if(requestKey!=null){var old=missions.findByRobotRobotIdAndRequestedByAccountIdAndRequestKey(req.robotId(),accountId,requestKey);if(old.isPresent()){if(!fingerprint.equals(old.get().getRequestFingerprint()))throw error(409,"MISSION_REQUEST_KEY_CONFLICT","Khóa đã dùng với nội dung khác.");return view(old.get());}}
      var definition=definitions.findByHouseHouseIdAndWorkflowId(houseId,req.workflowId()).filter(w->!com.hsmibot.workflow.entity.Workflow.hidden(w)).orElseThrow(()->error(404,"WORKFLOW_NOT_FOUND","Workflow không thuộc House."));
      if(definition.getStatus()!=com.hsmibot.workflow.entity.WorkflowStatus.ACTIVE)throw error(409,"WORKFLOW_NOT_ACTIVE","Workflow phải ACTIVE.");
      var snapshot=workflows.get(accountId,houseId,req.workflowId());
      if(snapshot.tasks().stream().flatMap(t->t.steps().stream()).anyMatch(s->"CAPTURE_MEDIA".equals(s.action())))
          throw error(409,"WORKFLOW_ACTION_RETIRED","Workflow still contains CAPTURE_MEDIA; use independent capture requests.");
      var m=new Mission();m.setRobot(robot);m.setRequestedBy(member.getAccount());m.setWorkflow(definition);
      m.setMissionName(req.name());
      m.setTriggerType(req.triggerType()==null?"MANUAL":req.triggerType());m.setStatus("QUEUED");m.setCreatedAt(now());
      m.setExecutionSnapshot(java.util.Map.of("workflow",snapshot));m.setRequestKey(requestKey);m.setRequestFingerprint(fingerprint);
      try{missions.saveAndFlush(m);}
      catch(org.springframework.dao.DataIntegrityViolationException e){
          // PostgreSQL admits one unfinished Mission per Robot (uq_mission_active_robot).
          if(String.valueOf(e.getMostSpecificCause().getMessage()).contains("uq_mission_active_robot"))
              throw error(409,"ROBOT_BUSY","Robot đã có Mission chưa kết thúc.");
          throw e;
      }
      execution.initialize(m,snapshot);return view(m);
    }

    /** Available Robots for a voice command that needs user selection. */
    public java.util.List<VoiceRobotOption> voiceRobotOptions(Long houseId) {
      return robots.findByHouseHouseIdOrderByRobotId(houseId).stream()
          .map(r -> new VoiceRobotOption(r.getRobotId(), r.getRobotName()==null||r.getRobotName().isBlank()?"Robot "+r.getRobotId():r.getRobotName()))
          .toList();
    }

    public record VoiceRobotOption(Long id, String label) {}

    /** Current non-terminal activity for a voice-command preflight. */
    @Transactional(readOnly=true)
    public java.util.Optional<MissionDtos.View> activeVoiceMission(Long accountId, Long houseId, Long robotId) {
      policies.require(accountId, houseId, com.hsmibot.house.service.HousePolicyService.Permission.ROBOT_COMMAND);
      robots.findByRobotIdAndHouseHouseId(robotId, houseId).orElseThrow(() -> error(404,"ROBOT_NOT_FOUND","Robot không thuộc House."));
      return activeMission(robotId, houseId);
    }

    /** Current activity preflight for manual Teleop; membership matches Teleop admission. */
    @Transactional(readOnly=true)
    public java.util.Optional<MissionDtos.View> activeTeleopMission(Long accountId, Long houseId, Long robotId) {
      policies.require(accountId, houseId, com.hsmibot.house.service.HousePolicyService.Permission.TELEOP);
      robots.findByRobotIdAndHouseHouseId(robotId, houseId).orElseThrow(() -> error(404,"ROBOT_NOT_FOUND","Robot không thuộc House."));
      return activeMission(robotId, houseId);
    }

    private java.util.Optional<MissionDtos.View> activeMission(Long robotId, Long houseId) {
      var active=missions.findFirstByRobotRobotIdAndStatusInOrderByCreatedAtAscMissionIdAsc(robotId,
          java.util.List.of("QUEUED","RUNNING","PAUSED","CANCEL_REQUESTED","RECONCILING"));
      return active.filter(m -> houseId.equals(m.getRobot().getHouse().getHouseId())).map(this::view);
    }

    /** Build a hidden one-command Workflow, create its Mission and dispatch it through the regular executor. */
    @Transactional
    public MissionDtos.View createVoiceMission(Long accountId, Long houseId, Long robotId,
        com.hsmibot.mapping.entity.RobotMap map, String intent, String targetName,
        String endpointKey, String zoneKey) {
      return createVoiceMission(accountId, houseId, robotId, map, intent,
          java.util.List.of(new VoiceMissionTarget(targetName, endpointKey, zoneKey)));
    }

    public record VoiceMissionTarget(String name, String endpointKey, String zoneKey) {}

    /** Create one ordered Workflow/Mission containing all voice-selected locations. */
    @Transactional
    public MissionDtos.View createVoiceMission(Long accountId, Long houseId, Long robotId,
        com.hsmibot.mapping.entity.RobotMap map, String intent, java.util.List<VoiceMissionTarget> targets) {
      if (targets == null || targets.isEmpty() || targets.size() > 12)
        throw error(400, "VOICE_TARGETS_INVALID", "C\u1EA7n ch\u1ECDn t\u1EEB 1 \u0111\u1EBFn 12 v\u1ECB tr\u00ED.");
      access.lock(houseId);
      var owner=access.member(accountId,houseId);
      policies.require(accountId,houseId,com.hsmibot.house.service.HousePolicyService.Permission.ROBOT_COMMAND);
      Robot robot;
      if(robotId==null){
        var candidates=robots.findByHouseHouseIdOrderByRobotId(houseId);
        if(candidates.size()!=1)throw error(409,"VOICE_MISSION_ROBOT_SELECTION_REQUIRED","H\u00E3y ch\u1ECDn Robot thu\u1ED9c nh\u00E0 n\u00E0y.");
        robot=candidates.getFirst();robotId=robot.getRobotId();
      }else robot=robots.findByRobotIdAndHouseHouseId(robotId,houseId)
          .orElseThrow(()->error(404,"ROBOT_NOT_FOUND","Robot kh\u00F4ng thu\u1ED9c nh\u00E0 n\u00E0y."));
      robots.lock(robotId).orElseThrow();
      if(map==null||map.getHouse()==null||!houseId.equals(map.getHouse().getHouseId()))
        throw error(409,"ACTIVE_MAP_NOT_SET","C\u1EA7n c\u00F3 b\u1EA3n \u0111\u1ED3 \u0111ang ho\u1EA1t \u0111\u1ED9ng v\u00E0 s\u1EB5n s\u00E0ng \u0111\u1EC3 t\u1EA1o quy tr\u00ECnh t\u1EEB l\u1EC7nh tho\u1EA1i.");

      boolean patrol="PATROL_LOCATION".equals(intent);
      boolean dock="RETURN_TO_DOCK".equals(intent)||"RETURN_TO_WAIT".equals(intent);
      String action=patrol?"PATROL_ZONE":dock?"DOCK":"MOVE_TO_POINT";
      double voiceSpeed=speeds.resolve(houseId).normalMaxLinear();
      var names=new java.util.ArrayList<String>();
      var configs=new java.util.ArrayList<java.util.Map<String,Object>>();
      for (var target : targets) {
        String stepName= dock ? ("RETURN_TO_WAIT".equals(intent)?"V\u1EC1 \u0111i\u1EC3m ch\u1EDD ":"V\u1EC1 tr\u1EA1m s\u1EA1c ")+target.name()
            : (patrol?"Tu\u1EA7n tra ":"Di chuy\u1EC3n \u0111\u1EBFn ")+target.name();
        var config=new java.util.LinkedHashMap<String,Object>();
        config.put("schemaVersion",1);
        if(patrol){
          if(target.zoneKey()==null||target.zoneKey().isBlank())
            throw error(409,"VOICE_TARGET_NOT_EXECUTABLE","V\u1ECB tr\u00ED tu\u1EA7n tra ph\u1EA3i thu\u1ED9c m\u1ED9t khu v\u1EF1c \u0111ang ho\u1EA1t \u0111\u1ED9ng.");
          config.put("zoneKey",target.zoneKey());
          config.put("maxSpeed",voiceSpeed);
        }else if(dock){
          if(target.endpointKey()==null||target.endpointKey().isBlank())
            throw error(409,"VOICE_TARGET_NOT_EXECUTABLE","DOCK c\u1EA7n m\u1ED9t endpoint \u0111\u00EDch c\u1EE5 th\u1EC3.");
          config.put("dockEndpointKey",target.endpointKey());
          config.put("maxSpeed",voiceSpeed);
        }else{
          if(target.endpointKey()==null||target.endpointKey().isBlank())
            throw error(409,"VOICE_TARGET_NOT_EXECUTABLE","\u0110i\u1EC1u h\u01B0\u1EDBng c\u1EA7n m\u1ED9t \u0111i\u1EC3m \u0111\u1EBFn c\u1EE5 th\u1EC3.");
          config.put("endpointKey",target.endpointKey());
          config.put("maxSpeed",voiceSpeed);
        }
        names.add(stepName);
        configs.add(config);
      }
      String taskName=(patrol?"Tu\u1EA7n tra: ":"Di chuy\u1EC3n theo l\u1ED9 tr\u00ECnh: ")+
          targets.stream().map(VoiceMissionTarget::name).collect(java.util.stream.Collectors.joining(" \u2192 "));
      var created=now();
      var workflow=new Workflow();workflow.setHouse(owner.getHouse());workflow.setMap(map);
      workflow.setWorkflowKey(java.util.UUID.randomUUID());workflow.setVersionNo(1);
      workflow.setWorkflowName((patrol?"Quy tr\u00ECnh tu\u1EA7n tra - ":"Quy tr\u00ECnh di chuy\u1EC3n - ")+
          String.join(", ",targets.stream().map(VoiceMissionTarget::name).toList()));
      if(workflow.getWorkflowName().length()>180)workflow.setWorkflowName(workflow.getWorkflowName().substring(0,180));
      workflow.setDescription("Quy tr\u00ECnh do h\u1EC7 th\u1ED1ng t\u1EF1 \u0111\u1ED9ng t\u1EA1o t\u1EEB l\u1EC7nh tho\u1EA1i.");
      workflow.setWorkflowType(Workflow.SYSTEM_VOICE_COMMAND);workflow.setStatus(WorkflowStatus.ACTIVE);workflow.setTemplate(false);
      workflow.setVariableContract(java.util.Map.of());workflow.setCreatedBy(owner.getAccount());workflow.setCreatedAt(created);
      workflow=definitions.saveAndFlush(workflow);
      var task=new WorkflowTask();task.setWorkflow(workflow);task.setTaskName(taskName);task.setTaskType("SEQUENCE");
      task.setSequenceNo(1);task.setRequired(true);task.setStatus(DefinitionStatus.ENABLED);task.setCreatedAt(created);
      task=workflowTasks.saveAndFlush(task);
      var stepViews=new java.util.ArrayList<WorkflowDtos.StepView>();
      for (int index=0; index<targets.size(); index++) {
        String stepName=names.get(index);
        var config=configs.get(index);
        var step=new TaskStep();step.setWorkflowTask(task);step.setSequenceNo(index+1);step.setStepName(stepName);
        step.setStepType("NAVIGATE");step.setAction(action);step.setDescription("B\u01B0\u1EDBc \u0111\u01B0\u1EE3c t\u1EF1 \u0111\u1ED9ng t\u1EA1o t\u1EEB l\u1EC7nh tho\u1EA1i.");
        step.setStaticConfig(config);step.setInputContract(java.util.Map.of());step.setOutputMapping(java.util.Map.of());
        step.setTimeoutSeconds(patrol?90:600);step.setRetryCount(0);step.setRetryDelaySeconds(0);
        step.setStatus(DefinitionStatus.ENABLED);step.setCreatedAt(created);step=workflowSteps.saveAndFlush(step);
        stepViews.add(new WorkflowDtos.StepView(step.getTaskStepId(),stepName,"NAVIGATE",action,step.getDescription(),
            index+1,step.getTimeoutSeconds(),0,0,DefinitionStatus.ENABLED,config,java.util.Map.of(),java.util.Map.of()));
      }
      var taskView=new WorkflowDtos.TaskView(task.getWorkflowTaskId(),task.getTaskName(),task.getTaskType(),null,1,true,
          DefinitionStatus.ENABLED,stepViews);
      var snapshot=new WorkflowDtos.WorkflowView(workflow.getWorkflowId(),houseId,workflow.getWorkflowKey(),1,null,
          workflow.getWorkflowName(),workflow.getDescription(),WorkflowStatus.ACTIVE,false,java.util.Map.of(),
          accountId,null,workflow.getCreatedAt(),workflow.getUpdatedAt(),java.util.List.of(taskView),map.getMapId());
      var mission=new Mission();mission.setRobot(robot);mission.setRequestedBy(owner.getAccount());mission.setWorkflow(workflow);
      mission.setMissionName(taskName);mission.setTriggerType("VOICE_COMMAND");mission.setStatus("QUEUED");mission.setCreatedAt(created);
      mission.setExecutionSnapshot(java.util.Map.of("workflow",snapshot));
      try{missions.saveAndFlush(mission);}
      catch(org.springframework.dao.DataIntegrityViolationException e){
        if(String.valueOf(e.getMostSpecificCause().getMessage()).contains("uq_mission_active_robot"))
          throw error(409,"ROBOT_BUSY","Robot \u0111ang c\u00F3 m\u1ED9t nhi\u1EC7m v\u1EE5 ch\u01B0a ho\u00E0n t\u1EA5t.");
        throw e;
      }
      execution.initialize(mission,snapshot);
      execution.start(accountId,mission.getMissionId());
      return execution.currentView(accountId,mission.getMissionId());
    }

    /** Create and start a one-step TTS Mission through the normal Mission Executor and MQTT action handler. */
    @Transactional
    public MissionDtos.View createVoiceTts(Long accountId, Long houseId, Long robotId, String content) {
      if(content==null||content.isBlank()||content.strip().length()>200)
        throw error(400,"VOICE_TTS_CONTENT_INVALID","Nội dung phát phải có từ 1 đến 200 ký tự.");
      access.lock(houseId);
      var owner=access.member(accountId,houseId);
      policies.require(accountId,houseId,com.hsmibot.house.service.HousePolicyService.Permission.ROBOT_COMMAND);
      Robot robot;
      if(robotId==null){
        var candidates=robots.findByHouseHouseIdOrderByRobotId(houseId);
        if(candidates.size()!=1)throw error(409,"VOICE_TTS_ROBOT_SELECTION_REQUIRED","Cần chọn một Robot trong nhà để phát tiếng.");
        robot=candidates.getFirst();robotId=robot.getRobotId();
      }else robot=robots.findByRobotIdAndHouseHouseId(robotId,houseId)
          .orElseThrow(()->error(404,"ROBOT_NOT_FOUND","Robot không thuộc House."));
      robots.lock(robotId).orElseThrow();
      var workflow=voiceTtsWorkflow(owner.getHouse(),owner.getAccount());
      var task=workflowTasks.findByWorkflowWorkflowIdOrderBySequenceNo(workflow.getWorkflowId()).getFirst();
      var definition=workflowSteps.findByWorkflowTaskWorkflowTaskIdOrderBySequenceNo(task.getWorkflowTaskId()).getFirst();
      var stepView=new WorkflowDtos.StepView(definition.getTaskStepId(),definition.getStepName(),"EXECUTE_ACTION","PLAY_AUDIO",
          definition.getDescription(),1,20,0,0,DefinitionStatus.ENABLED,
          java.util.Map.of("schemaVersion",1,"mode","TTS","content",content.strip()),java.util.Map.of(),java.util.Map.of());
      var taskView=new WorkflowDtos.TaskView(task.getWorkflowTaskId(),task.getTaskName(),task.getTaskType(),task.getDescription(),
          1,true,DefinitionStatus.ENABLED,java.util.List.of(stepView));
      var snapshot=new WorkflowDtos.WorkflowView(workflow.getWorkflowId(),houseId,workflow.getWorkflowKey(),workflow.getVersionNo(),null,
          workflow.getWorkflowName(),workflow.getDescription(),workflow.getStatus(),false,java.util.Map.of(),null,null,
          workflow.getCreatedAt(),workflow.getUpdatedAt(),java.util.List.of(taskView),null);
      var mission=new Mission();mission.setRobot(robot);mission.setRequestedBy(owner.getAccount());mission.setWorkflow(workflow);
      mission.setMissionName("Phát nội dung qua loa");mission.setTriggerType("VOICE_TTS");mission.setStatus("QUEUED");mission.setCreatedAt(now());
      mission.setExecutionSnapshot(java.util.Map.of("workflow",snapshot));
      try{missions.saveAndFlush(mission);}
      catch(org.springframework.dao.DataIntegrityViolationException e){
        if(String.valueOf(e.getMostSpecificCause().getMessage()).contains("uq_mission_active_robot"))
          throw error(409,"ROBOT_BUSY","Robot đang có Mission chưa kết thúc.");
        throw e;
      }
      execution.initialize(mission,snapshot);
      execution.start(accountId,mission.getMissionId());
      return execution.currentView(accountId,mission.getMissionId());
    }

    private Workflow voiceTtsWorkflow(com.hsmibot.house.entity.House house,com.hsmibot.account.entity.Account account){
      var existing=definitions.findFirstByHouseHouseIdAndWorkflowTypeOrderByWorkflowIdAsc(house.getHouseId(),Workflow.SYSTEM_VOICE_TTS);
      if(existing.isPresent())return existing.get();
      var created=now();var workflow=new Workflow();workflow.setHouse(house);workflow.setWorkflowKey(java.util.UUID.randomUUID());workflow.setVersionNo(1);
      workflow.setWorkflowName("Voice TTS (system)");workflow.setDescription("Backend-owned source for confirmed voice-to-speaker Mission.");
      workflow.setWorkflowType(Workflow.SYSTEM_VOICE_TTS);workflow.setStatus(WorkflowStatus.ACTIVE);workflow.setTemplate(false);
      workflow.setVariableContract(java.util.Map.of());workflow.setCreatedBy(account);workflow.setCreatedAt(created);
      workflow=definitions.saveAndFlush(workflow);
      var task=new WorkflowTask();task.setWorkflow(workflow);task.setTaskName("Voice TTS");task.setTaskType("SEQUENCE");task.setSequenceNo(1);
      task.setRequired(true);task.setStatus(DefinitionStatus.ENABLED);task.setCreatedAt(created);task=workflowTasks.saveAndFlush(task);
      var step=new TaskStep();step.setWorkflowTask(task);step.setSequenceNo(1);step.setStepName("Phát nội dung qua loa");
      step.setStepType("EXECUTE_ACTION");step.setAction("PLAY_AUDIO");step.setStaticConfig(java.util.Map.of("schemaVersion",1,"mode","TTS","content","VOICE_TTS_DYNAMIC"));
      step.setInputContract(java.util.Map.of());step.setOutputMapping(java.util.Map.of());step.setTimeoutSeconds(20);
      step.setRetryCount(0);step.setRetryDelaySeconds(0);step.setStatus(DefinitionStatus.ENABLED);step.setCreatedAt(created);
      workflowSteps.saveAndFlush(step);
      return workflow;
    }
    @Transactional(readOnly=true)
    public Page<MissionDtos.View> list(Long accountId, Long houseId, String status, Long robotId, LocalDateTime from, LocalDateTime to, Pageable page) {
        policies.require(accountId,houseId,com.hsmibot.house.service.HousePolicyService.Permission.HISTORY); validateWindow(from,to); validateStatus(status);
        return actors.enrichPage(houseId, missions.searchViews(houseId,status,robotId,from,to,page));
    }
    private Mission getAccessible(Long accountId, Long id) { var m=missions.findWithHouse(id).orElseThrow(()->notFound()); access.member(accountId,m.getRobot().getHouse().getHouseId()); return m; }
    @Transactional(readOnly=true)
    public MissionDtos.View get(Long accountId, Long id) { var m=getAccessible(accountId,id);policies.require(accountId,m.getRobot().getHouse().getHouseId(),com.hsmibot.house.service.HousePolicyService.Permission.HISTORY);return view(m); }
    @Transactional(readOnly=true)
    public MissionDtos.View getForControl(Long accountId, Long id) { return view(getAccessible(accountId,id)); }
    public MissionDtos.View transition(Long accountId, Long id, MissionStatus target, String reason) {
        switch(target){
            case RUNNING -> execution.start(accountId,id);
            case CANCELLED -> execution.cancel(accountId,id,reason);
            case PAUSED -> execution.unsupportedControl(accountId,id);
            default -> throw error(409,"MISSION_INVALID_TRANSITION","Trạng thái thực thi chỉ được cập nhật qua Executor.");
        }
        return executionView(accountId,id);
    }
    private MissionDtos.View executionView(Long accountId,Long id){
        // Resolve inside a transaction; control authorization was checked by the execution service.
        return execution.currentView(accountId,id);
    }
    private String fingerprint(MissionDtos.Create req){
        try{return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(json.writeValueAsBytes(req)));}
        catch(java.security.NoSuchAlgorithmException e){throw new IllegalStateException(e);}
    }
    @Transactional
    public MissionDtos.EventView appendEvent(Long accountId, Long id, MissionDtos.Event req) {
        access.lock(missions.houseId(id).orElseThrow(()->notFound()));
        var m=getAccessible(accountId,id);access.owner(accountId,m.getRobot().getHouse().getHouseId()); var existing=events.findByIdempotencyKey(req.idempotencyKey()); if(existing.isPresent()) {
            if(!existing.get().getMission().getMissionId().equals(id))
                throw error(409,"MISSION_EVENT_KEY_CONFLICT","Khóa sự kiện đã được sử dụng cho Mission khác.");
            return eventView(existing.get());
        }
        if(req.zoneId()!=null){ var z=zones.findById(req.zoneId()).orElseThrow(()->notFound()); if(z.getMap()==null || z.getMap().getHouse()==null || !z.getMap().getHouse().getHouseId().equals(m.getRobot().getHouse().getHouseId())) throw notFound(); }
        var e=new MissionEvent(); e.setMission(m); e.setIdempotencyKey(req.idempotencyKey()); e.setEventType(req.eventType()); e.setSeverity(req.severity()); e.setSource(req.source()==null?"ROBOT":req.source());
        e.setTitle(req.title()); e.setDescription(req.description()); e.setDetectedPositionX(req.positionX()); e.setDetectedPositionY(req.positionY()); e.setOccurredAt(req.occurredAt()); e.setEventData(req.eventData());
        if(req.zoneId()!=null)e.setDetectedZone(zones.findById(req.zoneId()).orElseThrow()); events.save(e); return eventView(e);
    }
    @Transactional(readOnly=true)
    public Page<MissionDtos.EventView> eventList(Long accountId, Long houseId, String type, LocalDateTime from, LocalDateTime to, Pageable page) {
        policies.require(accountId,houseId,com.hsmibot.house.service.HousePolicyService.Permission.HISTORY); validateWindow(from,to);
        Pageable deterministicPage = withEventTieBreaker(page);
        return events.search(houseId,type,from,to,deterministicPage).map(this::eventView);
    }
    private static Pageable withEventTieBreaker(Pageable page) {
        if (page == null || page.isUnpaged()) return page;
        Sort sort = page.getSort();
        if (sort.isUnsorted()) return PageRequest.of(page.getPageNumber(), page.getPageSize(), Sort.by(Sort.Direction.DESC, "missionEventId"));
        if (sort.getOrderFor("missionEventId") != null) return page;
        Sort.Direction primary = sort.iterator().next().getDirection();
        return PageRequest.of(page.getPageNumber(), page.getPageSize(), sort.and(Sort.by(primary, "missionEventId")));
    }
    public MissionDtos.View view(Mission m) {
        Long robotId=m.getRobot().getRobotId();
        String phase="RUNNING".equals(m.getStatus())&&telemetry.getObject().localizingMission(robotId,m.getMissionId())?"LOCALIZING":null;
        return actors.toView(m, phase);
    }
    private MissionDtos.EventView eventView(MissionEvent e){return new MissionDtos.EventView(e.getMissionEventId(),e.getMission().getMissionId(),e.getMissionStep()==null?null:e.getMissionStep().getMissionStepId(),e.getEventType(),e.getSeverity(),e.getSource(),e.getTitle(),e.getDescription(),e.getDetectedPositionX(),e.getDetectedPositionY(),e.getDetectedZone()==null?null:e.getDetectedZone().getZoneId(),e.getOccurredAt(),e.getIdempotencyKey());}
    private void validateWindow(LocalDateTime from,LocalDateTime to){if(from!=null&&to!=null&&!from.isBefore(to))throw error(400,"INVALID_REQUEST","from phải trước to.");}
    private void validateStatus(String s){if(s!=null)try{MissionStatus.valueOf(s);}catch(Exception e){throw error(400,"INVALID_REQUEST","status không hợp lệ.");}}
    private LocalDateTime now(){return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);} private ApiException notFound(){return error(404,"MISSION_NOT_FOUND","Không tìm thấy Mission.");}
    private ApiException error(int s,String c,String m){return new ApiException(HttpStatus.valueOf(s),c,m);}
}
