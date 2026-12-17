package com.hsmibot.navigation;

import com.hsmibot.account.entity.*;
import com.hsmibot.account.repository.AccountRepository;
import com.hsmibot.common.api.ApiException;
import com.hsmibot.house.entity.*;
import com.hsmibot.house.repository.*;
import com.hsmibot.house.service.HousePolicyService;
import com.hsmibot.mapping.entity.*;
import com.hsmibot.mapping.repository.*;
import com.hsmibot.mission.api.MissionDtos;
import com.hsmibot.mission.execution.MissionExecutionService;
import com.hsmibot.mission.repository.MissionRepository;
import com.hsmibot.mission.service.MissionService;
import com.hsmibot.navigation.NavigationDtos.DirectGoalRequest;
import com.hsmibot.robot.entity.Robot;
import com.hsmibot.robot.repository.RobotRepository;
import com.hsmibot.robot.service.TeleopService;
import com.hsmibot.workflow.entity.*;
import com.hsmibot.workflow.mqtt.*;
import com.hsmibot.workflow.repository.*;
import com.hsmibot.workflow.service.WorkflowService;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** H2 + MockMvc + MQTT wire double: no broker socket or robot process; Direct Goal through the real Mission runtime. */
@SpringBootTest(properties={"app.robot.mqtt.enabled=false","app.schedule.enabled=false","app.auth.allow-account-header=false"})
@AutoConfigureMockMvc @ActiveProfiles("test")
class DirectGoalIntegrationTest {
 @Autowired AccountRepository accounts; @Autowired HouseRepository houses; @Autowired HouseMemberRepository members;
 @Autowired HousePolicyService policies;
 @Autowired RobotRepository robots; @Autowired MapRepository maps; @Autowired EndpointRepository endpoints; @Autowired ZoneRepository zones;
 @Autowired WorkflowRepository workflows; @Autowired WorkflowTaskRepository tasks; @Autowired TaskStepRepository definitions;
 @Autowired GatewayCommandRepository commands; @Autowired MissionRepository missionRows;
 @Autowired DirectGoalService goals; @Autowired MissionService missions; @Autowired MissionExecutionService execution;
 @Autowired WorkflowService workflowService; @Autowired MqttCommandService mqtt; @Autowired MqttInbound inbound;
 @Autowired MqttCancelPublisher cancels; @Autowired MqttSettings settings; @Autowired JsonMapper json;
 @Autowired MockMvc mvc; @Autowired PlatformTransactionManager manager;
 @MockitoBean MqttWire wire;
 @MockitoBean com.hsmibot.media.service.MediaUploadRecovery uploadRecovery;
 @MockitoBean com.hsmibot.mapping.service.MapStorage configurationStorage;
 @MockitoSpyBean TeleopService teleop;
 Long owner,member,otherMember,house,robot,map,workflow;

 Long account(String name){var a=new Account();a.setEmail(UUID.randomUUID()+"@example.com");a.setFullName(name);a.setStatus(AccountStatus.ACTIVE);a.setEmailVerifiedAt(Instant.now());return accounts.saveAndFlush(a).getAccountId();}
 void join(House h,Long accountId,MemberRole role){var m=new HouseMember();m.setHouse(h);m.setAccount(accounts.findById(accountId).orElseThrow());m.setRole(role);m.setStatus(MemberStatus.ACTIVE);m.setDisplayName(role.name());members.save(m);}
 @BeforeEach void fixture(){
  new TransactionTemplate(manager).executeWithoutResult(tx->{
   owner=account("Owner");member=account("Member");otherMember=account("Other member");
   var h=new House();h.setOwnerAccount(accounts.findById(owner).orElseThrow());h.setHouseName("Goal house");h.setStatus("ACTIVE");house=houses.saveAndFlush(h).getHouseId();
   join(h,owner,MemberRole.OWNER);join(h,member,MemberRole.MEMBER);join(h,otherMember,MemberRole.MEMBER);
   var m=new RobotMap();m.setHouse(h);m.setMapName("Apartment");m.setStatus("READY");m.setRobotMapKey("map_apartment_20261104");m.setFrameId("map");
   m.setResolution(new BigDecimal("0.5"));m.setOriginX(new BigDecimal("-2"));m.setOriginY(new BigDecimal("-1"));m.setWidth(20);m.setHeight(10);m.setOriginYaw(BigDecimal.ZERO);
   m.setBundleKey(UUID.randomUUID().toString());map=maps.saveAndFlush(m).getMapId();
   zone(m,"ZONE_A","KEEP_OUT","[{\"x\":5,\"y\":1},{\"x\":7,\"y\":1},{\"x\":7,\"y\":3},{\"x\":5,\"y\":3}]");
   zone(m,"ZONE_SLOW","SPEED","[{\"x\":0,\"y\":0},{\"x\":1,\"y\":0},{\"x\":1,\"y\":1},{\"x\":0,\"y\":1}]");
   var e=new Endpoint();e.setMap(m);e.setEndpointKey("EP_DOOR");e.setEndpointName("Cửa");e.setEndpointType("WAYPOINT");e.setFrameId("map");e.setStatus("ACTIVE");
   e.setPositionX(new BigDecimal("1.4"));e.setPositionY(new BigDecimal("2.0"));e.setOrientation(new BigDecimal("0.5"));endpoints.saveAndFlush(e);
   var r=new Robot();r.setHouse(h);r.setStatus("OFFLINE");r.setSerialNumber(UUID.randomUUID().toString());houses.findById(house).ifPresent(x->{x.setActiveMapId(m.getMapId());houses.saveAndFlush(x);});robot=robots.saveAndFlush(r).getRobotId();
   var w=new Workflow();w.setHouse(h);w.setWorkflowKey(UUID.randomUUID());w.setVersionNo(1);w.setWorkflowName("Go to door");w.setWorkflowType("PATROL");w.setStatus(WorkflowStatus.ACTIVE);w.setTemplate(false);w.setVariableContract(Map.of());workflow=workflows.saveAndFlush(w).getWorkflowId();
   var t=new WorkflowTask();t.setWorkflow(w);t.setSequenceNo(1);t.setTaskName("Move");t.setStatus(DefinitionStatus.ENABLED);t.setRequired(true);tasks.saveAndFlush(t);
   var s=new TaskStep();s.setWorkflowTask(t);s.setSequenceNo(1);s.setStepName("Move to door");s.setStepType("NAVIGATE");s.setAction("MOVE_TO_POINT");s.setStatus(DefinitionStatus.ENABLED);
   s.setStaticConfig(Map.of("schemaVersion",1,"endpointKey","EP_DOOR"));s.setInputContract(Map.of());s.setOutputMapping(Map.of());s.setTimeoutSeconds(30);s.setRetryCount(0);definitions.saveAndFlush(s);
  });
  settings.setEnabled(true);settings.setRobotDatabaseId(robot);settings.setNavigationEnabled(true);
  when(wire.ready()).thenReturn(true);
  when(configurationStorage.read(anyString(),anyString())).thenReturn("offline fixture bytes".getBytes(java.nio.charset.StandardCharsets.UTF_8));
 }
 @AfterEach void disable(){settings.setEnabled(false);settings.setNavigationEnabled(false);}
 void zone(RobotMap m,String key,String type,String polygon){var z=new Zone();z.setMap(m);z.setZoneKey(key);z.setZoneName(key);z.setZoneType(type);z.setFrameId("map");z.setStatus("ACTIVE");z.setBoundaryData(polygon);zones.saveAndFlush(z);}

 DirectGoalRequest goal(double x,double y,double yaw){return new DirectGoalRequest(map,x,y,yaw,null,null);}
 Long started(DirectGoalRequest req){return goals.create(owner,house,robot,req,null).missionId();}
 GatewayCommand command(Long mission){return commands.forMission(mission).getFirst();}
 byte[] result(Long mission,GatewayCommand c,boolean success,String error){
  var n=new TransactionTemplate(manager).execute(tx->json.createObjectNode().put("schemaVersion",2).put("type","STEP_RESULT").put("robotId","hsmibot")
   .put("commandId",c.getCommandId()).put("missionId",mission).put("missionStepId",commands.findById(c.getCommandId()).orElseThrow().getMissionStep().getMissionStepId())
   .put("status",success?"SUCCEEDED":"FAILED"));
  if(success){n.putObject("output").put("action","MOVE_TO_POINT");n.putNull("error");}else{n.putNull("output");n.put("error",error);}
  return n.toString().getBytes();
 }
 NavigationDtos.DirectGoalView view(Long id){return goals.get(owner,house,robot,id);}
 long missionCount(){return missionRows.count();}
 static String code(Throwable t){return ((ApiException)t).code();}
 /** H2 queues a second Mission and refuses its start; PostgreSQL (uq_mission_active_robot) refuses it at creation. It never runs. */
 void normalMissionCannotRun(){
  assertThatThrownBy(()->execution.start(owner,missions.create(owner,house,new MissionDtos.Create(robot,"Nav","MANUAL",null,null,workflow)).id()))
   .satisfies(e->assertThat(code(e)).isEqualTo("ROBOT_BUSY"));
 }

 @Test void createStartsAMissionAndPublishesOneWorkflowWithOneMoveToPoint() throws Exception{
  var body=json.readTree(mvc.perform(post("/api/houses/"+house+"/robots/"+robot+"/navigation/goals").with(jwt().jwt(j->j.subject(owner.toString())))
    .contentType("application/json").content("{\"mapId\":"+map+",\"x\":1.25,\"y\":-0.5,\"yaw\":1.5708}"))
   .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString()).path("data");
  Long id=body.path("missionId").asLong();
  assertThat(body.path("goalStatus").asText()).isEqualTo("RUNNING");assertThat(body.path("missionStatus").asText()).isEqualTo("RUNNING");
  assertThat(body.path("mapId").asLong()).isEqualTo(map);assertThat(body.path("x").asDouble()).isEqualTo(1.25);
  assertThat(body.path("yaw").asDouble()).isEqualTo(1.5708);assertThat(body.path("errorCode").isNull()).isTrue();
  assertThat(body.propertyNames()).containsExactlyInAnyOrder("missionId","houseId","robotId","mapId","x","y","yaw","missionStatus","goalStatus","errorCode","errorMessage","createdAt","startedAt","completedAt");
  assertThat(commands.forMission(id)).hasSize(1);
  var publication=mqtt.prepare(id);assertThat(mqtt.prepare(id)).as("one WORKFLOW, no renewal").isNull();
  var message=json.readTree(publication.payload());
  assertThat(message.path("type").asText()).isEqualTo("WORKFLOW");assertThat(message.path("commands").size()).isEqualTo(1);
  var cmd=message.path("commands").get(0);
  assertThat(cmd.path("stepType").asText()).isEqualTo("NAVIGATE");assertThat(cmd.path("action").asText()).isEqualTo("MOVE_TO_POINT");
  var input=cmd.path("input");
  // The Map's SPEED Zone travels with the goal: the Robot lowers its limit inside it (route plan, speed_zones).
  assertThat(input.propertyNames()).containsExactlyInAnyOrder("x","y","yaw","timeout_seconds","frame_id","max_speed","max_angular","speed_zones");
  assertThat(input.path("speed_zones").toString()).isEqualTo("[{\"max_speed\":0.15,\"max_angular\":0.5,\"polygon\":[[0.0,0.0],[0.0,1.0],[1.0,1.0],[1.0,0.0]]}]");
  assertThat(input.path("x").asDouble()).isEqualTo(1.25);assertThat(input.path("y").asDouble()).isEqualTo(-0.5);
  assertThat(input.path("yaw").asDouble()).isEqualTo(1.5708);assertThat(input.path("timeout_seconds").asInt()).isEqualTo(600);
  assertThat(input.path("max_speed").asDouble()).isEqualTo(0.2);assertThat(input.path("max_angular").asDouble()).isEqualTo(0.5);assertThat(input.path("frame_id").asText()).isEqualTo("map");
  var c=command(id);assertThat(c.getExpiresAt()).as("60 s COMMAND_ACK window, independent of the 600 s deadline").isEqualTo(c.getCreatedAt().plusSeconds(60+com.hsmibot.mission.execution.MissionExecutionService.DELIVERY_SLACK_SECONDS));
  mvc.perform(get("/api/houses/"+house+"/robots/"+robot+"/navigation/goals/current").with(jwt().jwt(j->j.subject(member.toString()))))
   .andExpect(status().isOk()).andExpect(jsonPath("$.data.missionId").value(id));
  mvc.perform(get("/api/houses/"+house+"/robots/"+robot+"/navigation/goals/"+id).with(jwt().jwt(j->j.subject(owner.toString()))))
   .andExpect(status().isOk()).andExpect(jsonPath("$.data.goalStatus").value("RUNNING"));
 }
 @Test void requestedTimeoutSpeedAndYawAreNormalizedIntoTheCommand(){
  var id=started(new DirectGoalRequest(map,2.0,1.0,4.0,120,0.2));
  var input=json.readTree(command(id).getPayload());
  assertThat(input.path("timeout_seconds").asInt()).isEqualTo(120);assertThat(input.path("max_speed").asDouble()).isEqualTo(0.2);
  assertThat(input.path("yaw").asDouble()).isCloseTo(4.0-2*Math.PI,within(1e-9));
 }
 @Test void invalidTargetsAreRejectedAndNothingIsCreated(){
  long before=missionCount();
  assertThatThrownBy(()->started(goal(8.0,0,0))).satisfies(e->assertThat(code(e)).isEqualTo("COORDINATE_OUT_OF_BOUNDS")); // x >= originX + width*res
  assertThatThrownBy(()->started(goal(-2.01,0,0))).satisfies(e->assertThat(code(e)).isEqualTo("COORDINATE_OUT_OF_BOUNDS"));
  assertThatThrownBy(()->started(goal(0,4.0,0))).satisfies(e->assertThat(code(e)).isEqualTo("COORDINATE_OUT_OF_BOUNDS"));
  assertThatThrownBy(()->started(goal(6,2,0))).satisfies(e->assertThat(code(e)).isEqualTo("GOAL_IN_KEEP_OUT_ZONE"));
  assertThatThrownBy(()->started(goal(5,2,0))).as("boundary counts as inside").satisfies(e->assertThat(code(e)).isEqualTo("GOAL_IN_KEEP_OUT_ZONE"));
  assertThatThrownBy(()->goals.create(owner,house,robot,new DirectGoalRequest(map+999,1.0,1.0,0.0,null,null),null)).satisfies(e->assertThat(code(e)).isEqualTo("MAP_MISMATCH"));
  new TransactionTemplate(manager).executeWithoutResult(tx->maps.findById(map).orElseThrow().setOriginYaw(new BigDecimal("0.1")));
  assertThatThrownBy(()->started(goal(1,1,0))).satisfies(e->assertThat(code(e)).isEqualTo("MAP_ROTATION_UNSUPPORTED"));
  new TransactionTemplate(manager).executeWithoutResult(tx->{var m=maps.findById(map).orElseThrow();m.setOriginYaw(BigDecimal.ZERO);m.setStatus("INACTIVE");});
  assertThatThrownBy(()->started(goal(1,1,0))).satisfies(e->assertThat(code(e)).isEqualTo("ROBOT_MAP_UNAVAILABLE"));
  assertThat(missionCount()).isEqualTo(before);
 }
 @Test void aSpeedZoneDoesNotBlockAGoal(){assertThat(view(started(goal(0.5,0.5,0))).goalStatus()).isEqualTo("RUNNING");}
 @Test void httpValidatesTimeoutAndSpeedBounds() throws Exception{
  for(String bad:List.of("\"timeoutSeconds\":601","\"timeoutSeconds\":0","\"maxSpeed\":0.26","\"maxSpeed\":0"))
   mvc.perform(post("/api/houses/"+house+"/robots/"+robot+"/navigation/goals").with(jwt().jwt(j->j.subject(owner.toString())))
     .contentType("application/json").content("{\"mapId\":"+map+",\"x\":1,\"y\":1,\"yaw\":0,"+bad+"}")).andExpect(status().isBadRequest());
  mvc.perform(post("/api/houses/"+house+"/robots/"+robot+"/navigation/goals").contentType("application/json").content("{}")).andExpect(status().isUnauthorized());
 }
 @Test void teleopAndUnconfiguredMqttRejectTheGoal(){
  long before=missionCount();
  doReturn(true).when(teleop).controlActive(robot);
  assertThatThrownBy(()->started(goal(1,1,0))).satisfies(e->assertThat(code(e)).isEqualTo("TELEOP_ACTIVE"));
  doReturn(false).when(teleop).controlActive(robot);
  settings.setEnabled(false);
  assertThatThrownBy(()->started(goal(1,1,0))).satisfies(e->assertThat(code(e)).isEqualTo("ROBOT_EXECUTION_UNAVAILABLE"));
  assertThat(missionCount()).isEqualTo(before);
 }
 @Test void succeededResultCompletesTheGoal(){
  var id=started(goal(1,1,0));var c=command(id);mqtt.prepare(id);
  inbound.accept(settings.results(),result(id,c,true,null),false,1,wire);
  var v=view(id);assertThat(v.goalStatus()).isEqualTo("SUCCEEDED");assertThat(v.missionStatus()).isEqualTo("COMPLETED");assertThat(v.completedAt()).isNotNull();
  verify(wire).publish(eq(settings.resultAcks()),contains("ACCEPTED"),anyLong());
 }
 @Test void navigationTimeoutFailsTheGoalWithItsErrorCode(){
  var id=started(goal(1,1,0));var c=command(id);mqtt.prepare(id);
  inbound.accept(settings.results(),result(id,c,false,"NAVIGATION_EXECUTION_TIMEOUT"),false,1,wire);
  var v=view(id);assertThat(v.goalStatus()).isEqualTo("FAILED");assertThat(v.errorCode()).isEqualTo("NAVIGATION_EXECUTION_TIMEOUT");
 }
 void grantMissionRun(Long accountId){
  Long mid=members.findByHouseHouseIdAndAccountAccountId(house,accountId).orElseThrow().getHouseMemberId();
  policies.updateMemberPermissions(owner,house,mid,new HousePolicyService.MemberPermissionUpdate(false,false,false,false,true,false,false,0L));
 }

 @Test void cancelWaitsForTheRobotAndEndsCanceledNeverSucceeded(){
  assertThatThrownBy(()->goals.create(member,house,robot,goal(1,1,0),null)).satisfies(e->assertThat(code(e)).isEqualTo("HOUSE_POLICY_DENIED"));
  grantMissionRun(member); grantMissionRun(otherMember);
  var id=goals.create(member,house,robot,goal(1,1,0),null).missionId();var c=command(id);mqtt.prepare(id);
  assertThatThrownBy(()->goals.cancel(otherMember,house,robot,id,null)).satisfies(e->assertThat(code(e)).isEqualTo("MISSION_CONTROL_DENIED"));
  var canceling=goals.cancel(member,house,robot,id,"operator stop");
  assertThat(canceling.goalStatus()).isEqualTo("CANCELING");assertThat(canceling.missionStatus()).isEqualTo("CANCEL_REQUESTED");
  cancels.drain();verify(wire,atLeastOnce()).publish(eq(settings.cancels()),anyString(),eq(MqttCancelPublisher.EXPIRY_SECONDS));
  inbound.accept(settings.results(),result(id,c,false,MqttContract.CANCELED_BY_BACKEND),false,1,wire);
  var v=view(id);assertThat(v.goalStatus()).isEqualTo("CANCELED");assertThat(v.missionStatus()).isEqualTo("CANCELLED");
  assertThat(v.errorCode()).isEqualTo("CANCELED_BY_BACKEND");
  assertThatThrownBy(()->goals.cancel(owner,house,robot,id,null)).satisfies(e->assertThat(code(e)).isEqualTo("MISSION_INVALID_TRANSITION"));
 }
 @Test void ownerCancelsBeforePublicationLocally() throws Exception{
  grantMissionRun(member);
  var id=goals.create(member,house,robot,goal(1,1,0),null).missionId();
  mvc.perform(post("/api/houses/"+house+"/robots/"+robot+"/navigation/goals/"+id+"/cancel").with(jwt().jwt(j->j.subject(owner.toString()))))
   .andExpect(status().isOk()).andExpect(jsonPath("$.data.goalStatus").value("CANCELED"));
  cancels.drain();verify(wire,never()).publish(eq(settings.cancels()),anyString(),anyLong());
 }
 @Test void aRunningNormalMissionBlocksTheGoalAndARunningGoalBlocksMissionStart(){
  var normal=missions.create(owner,house,new MissionDtos.Create(robot,"Nav","MANUAL",null,null,workflow)).id();
  assertThatThrownBy(()->started(goal(1,1,0))).as("a QUEUED Mission occupies the Robot for a Direct Goal").satisfies(e->assertThat(code(e)).isEqualTo("ROBOT_BUSY"));
  execution.start(owner,normal);
  assertThatThrownBy(()->started(goal(1,1,0))).satisfies(e->assertThat(code(e)).isEqualTo("ROBOT_BUSY"));
  execution.cancel(owner,normal,"done");
  var goal=started(goal(1,1,0));
  normalMissionCannotRun();
  assertThat(view(goal).goalStatus()).isEqualTo("RUNNING");
 }
 @Test void theSystemWorkflowIsReusedHiddenAndUnusableForMissions(){
  var first=started(goal(1,1,0));execution.cancel(owner,first,null);started(goal(2,1,0));
  var system=new TransactionTemplate(manager).execute(tx->workflows.findAll().stream().filter(w->Workflow.hidden(w)&&w.getHouse().getHouseId().equals(house)).map(Workflow::getWorkflowId).toList());
  assertThat(system).hasSize(1);Long hidden=system.getFirst();
  assertThat(workflowService.list(owner,house,null,0,50).items()).extracting(w->w.workflowId()).contains(workflow).doesNotContain(hidden);
  assertThat(workflowService.list(owner,house,WorkflowStatus.ACTIVE,0,50).items()).extracting(w->w.workflowId()).doesNotContain(hidden);
  assertThat(workflowService.list(member,house,null,0,50).items()).extracting(w->w.workflowId()).doesNotContain(hidden);
  for(var call:List.<Runnable>of(()->workflowService.get(owner,house,hidden),()->workflowService.deactivate(owner,house,hidden),
    ()->workflowService.archive(owner,house,hidden),()->workflowService.newVersion(owner,house,hidden),()->workflowService.delete(owner,house,hidden),
    ()->missions.create(owner,house,new MissionDtos.Create(robot,"Sneaky","MANUAL",null,null,hidden))))
   assertThatThrownBy(call::run).satisfies(e->assertThat(code(e)).isEqualTo("WORKFLOW_NOT_FOUND"));
 }
 @Test void aUserWorkflowCannotCarryARawMapTarget(){
  new TransactionTemplate(manager).executeWithoutResult(tx->{var s=definitions.findAll().stream().filter(d->"Move to door".equals(d.getStepName())).findFirst().orElseThrow();
   s.setStaticConfig(Map.of("schemaVersion",1,"target",Map.of("mapId",map,"x",1.0,"y",1.0,"yaw",0.0)));});
  var id=missions.create(owner,house,new MissionDtos.Create(robot,"Raw","MANUAL",null,null,workflow)).id();
  assertThatThrownBy(()->execution.start(owner,id)).satisfies(e->assertThat(code(e)).isEqualTo("WORKFLOW_STATIC_CONFIG_INVALID"));
  assertThat(commands.forMission(id)).isEmpty();
 }
 @Test void workflowValidationStillRequiresAnEndpointKeyAndRejectsTargetOrDirectGoal(){
  var draft=workflowService.create(owner,house,new com.hsmibot.workflow.dto.WorkflowDtos.WorkflowWrite("Raw goal",null,false,Map.of())).workflowId();
  var task=workflowService.addTask(owner,house,draft,new com.hsmibot.workflow.dto.WorkflowDtos.TaskWrite("Move","SEQUENCE",null,true,DefinitionStatus.ENABLED)).taskId();
  workflowService.addStep(owner,house,draft,task,new com.hsmibot.workflow.dto.WorkflowDtos.StepWrite("Raw","NAVIGATE","MOVE_TO_POINT",null,600,0,0,DefinitionStatus.ENABLED,
    Map.of("schemaVersion",1,"target",Map.of("mapId",map,"x",1.0,"y",1.0,"yaw",0.0),"directGoal",true),Map.of(),Map.of()));
  var result=workflowService.validate(owner,house,draft);
  assertThat(result.valid()).isFalse();
  assertThat(result.issues()).extracting(i->i.path()).anyMatch(p->p.endsWith("endpointKey")).anyMatch(p->p.endsWith(".target")).anyMatch(p->p.endsWith(".directGoal"));
  assertThatThrownBy(()->workflowService.activate(owner,house,draft)).satisfies(e->assertThat(code(e)).isEqualTo("WORKFLOW_VALIDATION_FAILED"));
 }
 @Test void idempotencyKeyReturnsTheSameGoalAndRejectsADifferentBody(){
  var first=goals.create(owner,house,robot,goal(1,1,0),"goal-1");
  assertThat(goals.create(owner,house,robot,goal(1,1,0),"goal-1").missionId()).isEqualTo(first.missionId());
  assertThatThrownBy(()->goals.create(owner,house,robot,goal(2,1,0),"goal-1")).satisfies(e->assertThat(code(e)).isEqualTo("MISSION_REQUEST_KEY_CONFLICT"));
 }
 @Test void duplicateResultIsIdempotentAndAConflictingOneIsRejected(){
  var id=started(goal(1,1,0));var c=command(id);mqtt.prepare(id);
  inbound.accept(settings.results(),result(id,c,true,null),false,1,wire);
  inbound.accept(settings.results(),result(id,c,true,null),false,1,wire);
  verify(wire,times(2)).publish(eq(settings.resultAcks()),contains("ACCEPTED"),anyLong());
  assertThatThrownBy(()->inbound.accept(settings.results(),result(id,c,false,"NAV2_EXECUTION_FAILED"),false,1,wire))
   .satisfies(e->assertThat(code(e)).isEqualTo("MQTT_RESULT_CONFLICT"));
  assertThat(view(id).goalStatus()).isEqualTo("SUCCEEDED");assertThat(commands.forMission(id)).hasSize(1);
 }
 @Test void anUnacknowledgedSentGoalIsUnknownKeepsTheRobotAndSettlesOnlyOnRobotEvidence(){
  var id=started(goal(1,1,0));var c=command(id);mqtt.prepare(id);
  // The outbox's expiry decision for a goal that was sent but never acknowledged: its physical state is unknown.
  new TransactionTemplate(manager).executeWithoutResult(tx->execution.expire(commands.findById(c.getCommandId()).orElseThrow()));
  var unknown=view(id);assertThat(unknown.goalStatus()).isEqualTo("RECONCILING");assertThat(unknown.missionStatus()).isEqualTo("RECONCILING");
  assertThatThrownBy(()->started(goal(2,1,0))).as("an UNKNOWN goal still owns the Robot").satisfies(e->assertThat(code(e)).isEqualTo("ROBOT_BUSY"));
  normalMissionCannotRun();
  verify(wire,never()).publish(eq(settings.cancels()),anyString(),anyLong());
  inbound.accept(settings.results(),result(id,c,false,"NAV2_EXECUTION_FAILED"),false,1,wire);
  var settled=view(id);assertThat(settled.goalStatus()).isEqualTo("FAILED");assertThat(settled.errorCode()).isEqualTo("NAV2_EXECUTION_FAILED");
 }
 @Test void outsidersAndOtherRobotsSeeNothing() throws Exception{
  var id=started(goal(1,1,0));
  var outsider=new TransactionTemplate(manager).execute(tx->account("Outsider"));
  mvc.perform(get("/api/houses/"+house+"/robots/"+robot+"/navigation/goals/"+id).with(jwt().jwt(j->j.subject(outsider.toString())))).andExpect(status().isForbidden());
  mvc.perform(get("/api/houses/"+house+"/robots/"+(robot+999)+"/navigation/goals/current").with(jwt().jwt(j->j.subject(owner.toString())))).andExpect(status().isNotFound());
  execution.cancel(owner,id,null);
  var mission=missions.create(owner,house,new MissionDtos.Create(robot,"Nav","MANUAL",null,null,workflow)).id();
  mvc.perform(get("/api/houses/"+house+"/robots/"+robot+"/navigation/goals/"+mission).with(jwt().jwt(j->j.subject(owner.toString()))))
   .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("DIRECT_GOAL_NOT_FOUND"));
 }
 @Test void openApiDocumentsTheGoalOperations() throws Exception{
  var api=json.readTree(mvc.perform(get("/v3/api-docs")).andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).path("paths");
  var base="/api/houses/{houseId}/robots/{robotId}/navigation/goals";
  assertThat(api.path(base).path("post").path("operationId").asText()).isEqualTo("createDirectGoal");
  assertThat(api.path(base+"/current").path("get").path("operationId").asText()).isEqualTo("getCurrentDirectGoal");
  assertThat(api.path(base+"/{missionId}").path("get").path("operationId").asText()).isEqualTo("getDirectGoal");
  assertThat(api.path(base+"/{missionId}/cancel").path("post").path("operationId").asText()).isEqualTo("cancelDirectGoal");
  assertThat(api.path(base).path("post").path("security").toString()).contains("bearerAuth");
 }
}
