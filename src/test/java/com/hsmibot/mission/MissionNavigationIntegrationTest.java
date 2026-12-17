package com.hsmibot.mission;

import com.hsmibot.account.entity.*;
import com.hsmibot.account.repository.AccountRepository;
import com.hsmibot.house.entity.*;
import com.hsmibot.house.repository.*;
import com.hsmibot.mapping.entity.Endpoint;
import com.hsmibot.mapping.entity.RobotMap;
import com.hsmibot.mapping.repository.EndpointRepository;
import com.hsmibot.mapping.repository.MapRepository;
import com.hsmibot.mission.api.MissionDtos;
import com.hsmibot.mission.execution.MissionExecutionService;
import com.hsmibot.mission.service.MissionService;
import com.hsmibot.robot.entity.Robot;
import com.hsmibot.robot.repository.RobotRepository;
import com.hsmibot.robot.repository.TelemetryRepository;
import com.hsmibot.robot.service.RobotTelemetryService;
import com.hsmibot.workflow.entity.*;
import com.hsmibot.workflow.mqtt.*;
import com.hsmibot.workflow.repository.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import java.util.function.BooleanSupplier;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** H2 + MockMvc + MQTT wire double: no broker socket, PostgreSQL session lock or robot process. */
@SpringBootTest(properties={"app.robot.mqtt.enabled=false","app.schedule.enabled=false","app.auth.allow-account-header=false"})
@AutoConfigureMockMvc @ActiveProfiles("test")
@org.springframework.context.annotation.Import(MissionMultiStepIntegrationTest.Clocks.class)
class MissionNavigationIntegrationTest {
 @Autowired com.hsmibot.support.OffsetClock clock;
 @Autowired AccountRepository accounts; @Autowired HouseRepository houses; @Autowired HouseMemberRepository members;
 @Autowired RobotRepository robots; @Autowired MapRepository maps; @Autowired EndpointRepository endpoints;
 @Autowired WorkflowRepository workflows; @Autowired WorkflowTaskRepository tasks; @Autowired TaskStepRepository definitions;
 @Autowired GatewayCommandRepository commands; @Autowired TelemetryRepository telemetry;
 @Autowired MissionService service; @Autowired MissionExecutionService execution; @Autowired MqttCommandService mqtt;
 @Autowired MqttInbound inbound; @Autowired MqttCancelPublisher cancels; @Autowired MqttContract contract;
 @Autowired MqttSettings settings; @Autowired RobotTelemetryService status; @Autowired JsonMapper json;
 @Autowired MockMvc mvc; @Autowired PlatformTransactionManager manager;
 @Autowired com.hsmibot.mission.repository.MissionEventRepository missionEvents;
 @Autowired com.hsmibot.mission.repository.MissionRepository missionRows;
 @MockitoBean MqttWire wire;
 @MockitoBean com.hsmibot.media.service.MediaUploadRecovery uploadRecovery;
 @Autowired com.hsmibot.configsync.service.ConfigurationSyncService configurations;
 @MockitoBean com.hsmibot.mapping.service.MapStorage configurationStorage;
 Long owner,house,robot,workflow,endpoint,stepDefinition;
 final String boot="0123456789abcdef0123456789abcdef";

 @BeforeEach void fixture(){
  new TransactionTemplate(manager).executeWithoutResult(tx->{
   var a=new Account();a.setEmail(UUID.randomUUID()+"@example.com");a.setFullName("Fixture owner");a.setStatus(AccountStatus.ACTIVE);a.setEmailVerifiedAt(Instant.now());owner=accounts.saveAndFlush(a).getAccountId();
   var h=new House();h.setOwnerAccount(a);h.setHouseName("Fixture house");h.setStatus("ACTIVE");house=houses.saveAndFlush(h).getHouseId();
   var member=new HouseMember();member.setHouse(h);member.setAccount(a);member.setRole(MemberRole.OWNER);member.setStatus(MemberStatus.ACTIVE);member.setDisplayName("Owner");members.save(member);
   var m=new RobotMap();m.setHouse(h);m.setMapName("Classroom");m.setStatus("READY");m.setRobotMapKey("map_classroom");m.setFrameId("map");
   m.setResolution(BigDecimal.ONE);m.setOriginX(BigDecimal.ZERO);m.setOriginY(BigDecimal.ZERO);m.setWidth(10);m.setHeight(10);m.setOriginYaw(BigDecimal.ZERO);m.setBundleKey(UUID.randomUUID().toString());maps.saveAndFlush(m);
   var e=new Endpoint();e.setMap(m);e.setEndpointKey("EP_DOOR");e.setEndpointName("Cửa");e.setEndpointType("WAYPOINT");e.setFrameId("map");e.setStatus("ACTIVE");
   e.setPositionX(new BigDecimal("1.4"));e.setPositionY(new BigDecimal("2.0"));e.setOrientation(new BigDecimal("0.5"));endpoint=endpoints.saveAndFlush(e).getEndpointId();
   var r=new Robot();r.setHouse(h);r.setStatus("OFFLINE");r.setSerialNumber(UUID.randomUUID().toString());houses.findById(house).ifPresent(x->{x.setActiveMapId(m.getMapId());houses.saveAndFlush(x);});robot=robots.saveAndFlush(r).getRobotId();
   var w=new Workflow();w.setHouse(h);w.setWorkflowKey(UUID.randomUUID());w.setVersionNo(1);w.setWorkflowName("Go to door");w.setWorkflowType("PATROL");w.setStatus(WorkflowStatus.ACTIVE);w.setTemplate(false);w.setVariableContract(Map.of());workflow=workflows.saveAndFlush(w).getWorkflowId();
   var t=new WorkflowTask();t.setWorkflow(w);t.setSequenceNo(1);t.setTaskName("Move");t.setStatus(DefinitionStatus.ENABLED);t.setRequired(true);tasks.saveAndFlush(t);
   var s=new TaskStep();s.setWorkflowTask(t);s.setSequenceNo(1);s.setStepName("Move to door");s.setStepType("NAVIGATE");s.setAction("MOVE_TO_POINT");s.setStatus(DefinitionStatus.ENABLED);
   s.setStaticConfig(Map.of("schemaVersion",1,"endpointKey","EP_DOOR","maxSpeed",0.5));s.setInputContract(Map.of());s.setOutputMapping(Map.of());s.setTimeoutSeconds(30);s.setRetryCount(0);stepDefinition=definitions.saveAndFlush(s).getTaskStepId();
  });
  settings.setEnabled(true);settings.setRobotDatabaseId(robot);settings.setNavigationEnabled(true);
  settings.setTelemetryPersistSeconds(1);settings.setTelemetryHistorySeconds(10);settings.setTelemetryOnlineSeconds(5);
  when(wire.ready()).thenReturn(true);
  when(configurationStorage.read(anyString(),anyString())).thenReturn("offline fixture bytes".getBytes(java.nio.charset.StandardCharsets.UTF_8));
 }
 @AfterEach void disable(){settings.setEnabled(false);settings.setNavigationEnabled(false);clock.reset();}

 Long started(){
  var id=service.create(owner,house,new MissionDtos.Create(robot,"Nav","MANUAL",null,null,workflow)).id();
  execution.start(owner,id);return id;
 }
 GatewayCommand command(Long mission){return commands.forMission(mission).getFirst();}
 GatewayCommand reload(Long id){return new TransactionTemplate(manager).execute(tx->{var c=commands.findById(id).orElseThrow();c.getMissionStep().getMissionTask().getMission().getMissionId();return c;});}
 byte[] result(Long mission,GatewayCommand c,boolean success,String error){
  var n=new TransactionTemplate(manager).execute(tx->json.createObjectNode().put("schemaVersion",2).put("type","STEP_RESULT").put("robotId","hsmibot")
   .put("commandId",c.getCommandId()).put("missionId",mission).put("missionStepId",commands.findById(c.getCommandId()).orElseThrow().getMissionStep().getMissionStepId())
   .put("status",success?"SUCCEEDED":"FAILED"));
  if(success){n.putObject("output").put("action","MOVE_TO_POINT");n.putNull("error");}else{n.putNull("output");n.put("error",error);}
  return n.toString().getBytes();
 }
 String missionStatus(Long id){return service.get(owner,id).status();}
 static void await(BooleanSupplier condition) throws InterruptedException{
  long deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(5);
  while(!condition.getAsBoolean()){if(System.nanoTime()>deadline)fail("condition not reached");Thread.sleep(20);}
 }

 @Test void startResolvesEndpointPoseFromTheDatabaseAndCapsSpeed(){
  var id=started();var c=command(id);
  var input=json.readTree(c.getPayload());
  assertThat(input.path("x").asDouble()).isEqualTo(1.4);assertThat(input.path("y").asDouble()).isEqualTo(2.0);
  assertThat(input.path("yaw").asDouble()).isEqualTo(0.5);assertThat(input.path("timeout_seconds").asInt()).isEqualTo(30);
  assertThat(input.path("max_speed").asDouble()).isEqualTo(0.2);assertThat(input.path("max_angular").asDouble()).isEqualTo(0.5);assertThat(input.path("frame_id").asText()).isEqualTo("map");
  assertThat(mqtt.prepare(id)).as("navigation goes out with the WORKFLOW message like every Robot step").isNotNull();
 }
 @Test void startUsesTheSavedHouseLinearSpeed() throws Exception {
  mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put("/api/houses/"+house+"/navigation-speed")
    .with(jwt().jwt(j->j.subject(owner.toString()))).contentType("application/json")
    .content("{\"normalMaxLinear\":0.12,\"normalMaxAngular\":0.40,\"restrictedMaxLinear\":0.10,\"restrictedMaxAngular\":0.30}"))
    .andExpect(status().isOk());
  var input=json.readTree(command(started()).getPayload());
  assertThat(input.path("max_speed").asDouble()).isEqualTo(0.12);
  assertThat(input.path("max_angular").asDouble()).isEqualTo(0.40);
 }
 @Test void theWorkflowMessageCarriesTheV2CommandOnceWithOneSecondExpiry(){
  var id=started();var c=command(id);
  var first=mqtt.prepare(id);assertThat(mqtt.prepare(id)).as("no renewal stream").isNull();
  assertThat(first.expirySeconds()).isEqualTo(1);
  var message=json.readTree(first.payload());
  assertThat(message.path("type").asText()).isEqualTo("WORKFLOW");assertThat(message.path("commands").size()).isEqualTo(1);
  assertThat(message.path("missionMap").path("key").asText()).isEqualTo("map_classroom");
  assertThat(message.path("missionMap").path("sha256").asText()).matches("[0-9a-f]{64}");
  var body=message.path("commands").get(0);
  assertThat(body.path("schemaVersion").asInt()).isEqualTo(2);assertThat(body.path("missionId").asLong()).isEqualTo(id);
  assertThat(body.path("stepType").asText()).isEqualTo("NAVIGATE");assertThat(body.path("action").asText()).isEqualTo("MOVE_TO_POINT");
  assertThat(body.path("input").path("x").asDouble()).isEqualTo(1.4);assertThat(body.has("workflowRunId")).isFalse();
  assertThat(reload(c.getCommandId()).getAttempts()).isEqualTo(1);
 }
 @Test void genuineSuccessCompletesAndWaitShapedSuccessIsRejected(){
  var id=started();var c=command(id);mqtt.prepare(id);
  var waitShaped=new String(result(id,c,true,null)).replace("\"action\":\"MOVE_TO_POINT\"","\"duration_seconds\":1").getBytes();
  assertThatThrownBy(()->inbound.accept(settings.results(),waitShaped,false,1,wire)).isInstanceOf(com.hsmibot.common.api.ApiException.class);
  inbound.accept(settings.results(),result(id,c,true,null),false,1,wire);
  assertThat(missionStatus(id)).isEqualTo("COMPLETED");
  verify(wire).publish(eq(settings.resultAcks()),contains("ACCEPTED"),anyLong());
  assertThat(mqtt.prepare(id)).isNull();
 }
 @Test void dispatchedCancelPublishesCancelAfterCommitAndRobotCancelEndsCancelled(){
  var id=started();var c=command(id);mqtt.prepare(id);
  execution.cancel(owner,id,"operator stop");
  assertThat(missionStatus(id)).isEqualTo("CANCEL_REQUESTED");
  assertThat(cancels.pending(c.getCommandId())).isTrue();
  cancels.drain();
  var sent=org.mockito.ArgumentCaptor.forClass(String.class);
  verify(wire,atLeastOnce()).publish(eq(settings.cancels()),sent.capture(),eq(MqttCancelPublisher.EXPIRY_SECONDS));
  var cancel=json.readTree(sent.getValue());
  assertThat(cancel.propertyNames()).containsExactlyInAnyOrder("schemaVersion","type","robotId","commandId","missionId","missionStepId");
  assertThat(cancel.path("type").asText()).isEqualTo("CANCEL");assertThat(cancel.path("missionId").asLong()).isEqualTo(id);
  inbound.accept(settings.results(),result(id,c,false,MqttContract.CANCELED_BY_BACKEND),false,1,wire);
  assertThat(missionStatus(id)).isEqualTo("CANCELLED");
  assertThat(cancels.pending(c.getCommandId())).isFalse();
 }
 @Test void cancelRequestedRearmsCancelAfterInMemoryWindowDrops(){
  var id=started();var c=command(id);mqtt.prepare(id);
  execution.cancel(owner,id,"operator stop");
  assertThat(missionStatus(id)).isEqualTo("CANCEL_REQUESTED");
  assertThat(cancels.pending(c.getCommandId())).isTrue();
  cancels.resolved(c.getCommandId());
  assertThat(cancels.pending(c.getCommandId())).isFalse();
  assertThat(mqtt.prepare(id)).isNull();
  assertThat(cancels.pending(c.getCommandId())).isTrue();
 }
 @Test void cancelBeforeFirstPublicationCompletesLocallyWithoutCancelMessage(){
  var id=started();execution.cancel(owner,id,"changed mind");
  assertThat(missionStatus(id)).isEqualTo("CANCELLED");
  cancels.drain();verify(wire,never()).publish(eq(settings.cancels()),anyString(),anyLong());
 }
 @Test void canceledErrorWithoutBackendCancelAndOtherFailuresStayFailed(){
  var id=started();var c=command(id);mqtt.prepare(id);
  inbound.accept(settings.results(),result(id,c,false,MqttContract.CANCELED_BY_BACKEND),false,1,wire);
  assertThat(missionStatus(id)).isEqualTo("FAILED");
 }
 @Test void cancelRequestedMapsAnyRobotFailureToCancelled(){
  var id=started();var c=command(id);mqtt.prepare(id);
  execution.cancel(owner,id,"operator stop");
  assertThat(missionStatus(id)).isEqualTo("CANCEL_REQUESTED");
  inbound.accept(settings.results(),result(id,c,false,"ROS_GRAPH_ISOLATION_LOST"),false,1,wire);
  assertThat(missionStatus(id)).isEqualTo("CANCELLED");
  assertThat(service.get(owner,id).errorMessage()).isEqualTo("operator stop");
  assertThat(cancels.pending(c.getCommandId())).isFalse();
 }
 @Test void anExpiredSentNavigationRetainsOccupancyUntilGenuineRobotResult(){
  var id=started();var c=command(id);mqtt.prepare(id);
  pastDeadline(c,1);
  assertThat(mqtt.prepare(id)).isNull();
  assertThat(missionStatus(id)).isEqualTo("RECONCILING");
  inbound.accept(settings.results(),result(id,c,false,"NAVIGATION_EXECUTION_TIMEOUT"),false,1,wire);
  assertThat(missionStatus(id)).isEqualTo("FAILED");
 }
 void stepTimeout(Integer timeoutSeconds){
  new TransactionTemplate(manager).executeWithoutResult(tx->{
   var step=definitions.findById(stepDefinition).orElseThrow();
   step.setTimeoutSeconds(timeoutSeconds);definitions.saveAndFlush(step);});
 }
 Long startedWith(Integer timeoutSeconds){stepTimeout(timeoutSeconds);return started();}
 @Test void navigationTimeoutDefaultsToSixHundredSecondsWhenTheStepLeavesItUnset(){
  var id=startedWith(null);
  assertThat(json.readTree(command(id).getPayload()).path("timeout_seconds").asInt())
   .as("MOVE_TO_POINT defaults to the 600s Nav2 execution deadline").isEqualTo(600);
 }
 @Test void navigationAcceptsSixHundredSecondsAndKeepsTheSixtySecondAckDeadline(){
  var id=startedWith(600);
  var c=command(id);
  assertThat(json.readTree(c.getPayload()).path("timeout_seconds").asInt()).isEqualTo(600);
  // The ACK deadline is the delivery window only and never grows with the execution deadline.
  assertThat(c.getExpiresAt()).isEqualTo(c.getCreatedAt().plusSeconds(60+com.hsmibot.mission.execution.MissionExecutionService.DELIVERY_SLACK_SECONDS));
 }
 @Test void navigationRejectsSixHundredAndOneSeconds(){
  stepTimeout(601);
  var tooLong=service.create(owner,house,new MissionDtos.Create(robot,"Nav","MANUAL",null,null,workflow)).id();
  assertThatThrownBy(()->execution.start(owner,tooLong)).hasMessageContaining("1..600");
  assertThat(commands.forMission(tooLong)).isEmpty();
  assertThat(missionStatus(tooLong)).isEqualTo("QUEUED");
 }
 @Test void theOldOneHundredAndTwentySecondCeilingIsNoLongerABoundAndNeverEndsTheStep(){
  var id=startedWith(300);var c=command(id);mqtt.prepare(id);
  assertThat(json.readTree(c.getPayload()).path("timeout_seconds").asInt()).isEqualTo(300);
  // Past the old 120s ceiling and past expiresAt the Backend still waits for the Robot's terminal result.
  pastDeadline(c,130);
  assertThat(mqtt.prepare(id)).as("the Backend never re-sends or cancels a navigation it already handed over").isNull();
  assertThat(missionStatus(id)).isEqualTo("RECONCILING");
  inbound.accept(settings.results(),result(id,c,true,null),false,1,wire);
  assertThat(missionStatus(id)).as("a late Nav2 success still completes the Mission").isEqualTo("COMPLETED");
 }
 @Test void aNavigationTimeoutAndAUserCancelAreDistinctStepOutcomes(){
  var timedOut=startedWith(600);var first=command(timedOut);mqtt.prepare(timedOut);
  inbound.accept(settings.results(),result(timedOut,first,false,"NAVIGATION_EXECUTION_TIMEOUT"),false,1,wire);
  assertThat(missionStatus(timedOut)).as("a Nav2 execution timeout is a failure, never a cancellation").isEqualTo("FAILED");
  var canceled=startedWith(600);var second=command(canceled);mqtt.prepare(canceled);
  execution.cancel(owner,canceled,"operator stop");
  inbound.accept(settings.results(),result(canceled,second,false,MqttContract.CANCELED_BY_BACKEND),false,1,wire);
  assertThat(missionStatus(canceled)).isEqualTo("CANCELLED");
 }
 @Test void navigationRequiresAnActiveEndpoint(){
  var id=service.create(owner,house,new MissionDtos.Create(robot,"Nav","MANUAL",null,null,workflow)).id();
  new TransactionTemplate(manager).executeWithoutResult(tx->endpoints.findById(endpoint).orElseThrow().setStatus("INACTIVE"));
  assertThatThrownBy(()->execution.start(owner,id)).hasMessageContaining("Endpoint");
  assertThat(commands.forMission(id)).isEmpty();
  assertThat(missionStatus(id)).isEqualTo("QUEUED");
 }
 @Test void pathBlockedAlertsAndStartsRecoveryDockWhenChargerExists() throws Exception{
  new TransactionTemplate(manager).executeWithoutResult(tx->{
   var map=maps.findAll().stream().filter(m->m.getHouse().getHouseId().equals(house)).findFirst().orElseThrow();
   var charger=new Endpoint();charger.setMap(map);charger.setEndpointKey("EP_CHARGER");charger.setEndpointName("Sạc");
   charger.setEndpointType("CHARGER");charger.setFrameId("map");charger.setStatus("ACTIVE");
   charger.setPositionX(new BigDecimal("0.2"));charger.setPositionY(new BigDecimal("0.1"));charger.setOrientation(BigDecimal.ZERO);
   endpoints.saveAndFlush(charger);
  });
  var id=started();var c=command(id);mqtt.prepare(id);
  inbound.accept(settings.results(),result(id,c,false,MqttContract.PATH_BLOCKED),false,1,wire);
  assertThat(missionStatus(id)).isEqualTo("FAILED");
  assertThat(missionEvents.findByIdempotencyKey("obstacle-mission:"+id+":"+MqttContract.PATH_BLOCKED)).isPresent();
  BooleanSupplier recovery=()->missionRows.findAll().stream().anyMatch(m->
    robot.equals(m.getRobot().getRobotId())&&"OBSTACLE_RECOVERY".equals(m.getTriggerType())
      &&m.getExecutionSnapshot()!=null&&id.equals(((Number)((Map<?,?>)m.getExecutionSnapshot().get("obstacleRecovery")).get("fromMissionId")).longValue()));
  await(recovery);
  var dock=missionRows.findAll().stream().filter(m->"OBSTACLE_RECOVERY".equals(m.getTriggerType())
    &&id.equals(((Number)((Map<?,?>)m.getExecutionSnapshot().get("obstacleRecovery")).get("fromMissionId")).longValue()))
    .findFirst().orElseThrow();
  assertThat(dock.getStatus()).isIn("QUEUED","RUNNING","COMPLETED","FAILED","CANCEL_REQUESTED","RECONCILING");
  assertThat(commands.forMission(dock.getMissionId())).isNotEmpty();
 }
 @Test void stuckNoEscapeAlertsWithoutRecoveryDock(){
  var id=started();var c=command(id);mqtt.prepare(id);
  inbound.accept(settings.results(),result(id,c,false,MqttContract.STUCK_NO_ESCAPE),false,1,wire);
  assertThat(missionStatus(id)).isEqualTo("FAILED");
  assertThat(missionEvents.findByIdempotencyKey("obstacle-mission:"+id+":"+MqttContract.STUCK_NO_ESCAPE)).isPresent();
  assertThat(missionRows.findAll().stream().noneMatch(m->"OBSTACLE_RECOVERY".equals(m.getTriggerType())
    &&m.getExecutionSnapshot()!=null&&m.getExecutionSnapshot().get("obstacleRecovery") instanceof Map<?,?> rec
    &&id.equals(((Number)rec.get("fromMissionId")).longValue()))).isTrue();
 }

 String telemetryJson(String bootId,long sequence,String pose,String battery,String nav){
  return "{\"schemaVersion\":2,\"type\":\"TELEMETRY\",\"robotId\":\"hsmibot\",\"bootId\":\""+bootId+"\",\"sequence\":"+sequence
   +",\"sentAt\":\"2026-10-29T05:00:00.250Z\",\"pose\":"+pose+",\"batteryMillivolts\":"+battery+",\"navigation\":"+nav+"}";
 }
 @Test void preparationPhaseIsScopedToTheMissionAndClearsAtCompletion(){
  var id=started();
  mqtt.prepare(id);
  var localization=json.createObjectNode().put("status","UNVERIFIED").put("startPose","CONFIGURED")
   .put("amcl","ACTIVE").put("ageMs",0).putNull("covariance").put("missionId",id);
  var sample=(tools.jackson.databind.node.ObjectNode)json.readTree(telemetryJson(boot,1,"null","7500","null"));
  sample.set("localization",localization);
  inbound.accept(settings.telemetry(),sample.toString().getBytes(),false,0,wire);
  assertThat(service.get(owner,id).executionPhase()).isEqualTo("LOCALIZING");
  sample.put("sequence",2);
  localization.put("missionId",id+1);
  inbound.accept(settings.telemetry(),sample.toString().getBytes(),false,0,wire);
  assertThat(service.get(owner,id).executionPhase()).isNull();

  var gateway=command(id);
  inbound.accept(settings.results(),result(id,gateway,false,"LOCALIZATION_AMBIGUOUS"),false,1,wire);
  assertThat(service.get(owner,id).status()).isEqualTo("FAILED");
  assertThat(service.get(owner,id).errorMessage()).isEqualTo("LOCALIZATION_AMBIGUOUS");
 }
 @Test void telemetryUpdatesStatusRobotRowAndHistoryAndIgnoresReplays() throws Exception{
  var pose="{\"frameId\":\"map\",\"x\":1.234,\"y\":-0.5,\"yaw\":1.5708,\"ageMs\":120}";var nav="{\"armed\":false,\"faulted\":false,\"graphReady\":true}";
  inbound.accept(settings.telemetry(),telemetryJson(boot,1,pose,"7500",nav).getBytes(),false,0,wire);
  var view=json.readTree(mvc.perform(get("/api/robots/"+robot+"/status").with(jwt().jwt(j->j.subject(owner.toString()))))
   .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).path("data");
  assertThat(view.path("online").asBoolean()).isTrue();assertThat(view.path("source").asText()).isEqualTo("MQTT");
  assertThat(view.path("pose").path("x").asDouble()).isEqualTo(1.234);assertThat(view.path("batteryVoltage").decimalValue()).isEqualByComparingTo("7.50");
  await(()->"ONLINE".equals(robots.findById(robot).orElseThrow().getStatus()));
  await(()->telemetry.findAll().stream().anyMatch(t->t.getRobot().getRobotId().equals(robot)));
  inbound.accept(settings.telemetry(),telemetryJson(boot,1,"null","7000",nav).getBytes(),false,0,wire);
  assertThat(status.status(owner,robot).batteryMillivolts()).isEqualTo(7500);
  inbound.accept(settings.telemetry(),telemetryJson("f".repeat(32),1,"null","7000","null").getBytes(),false,0,wire);
  assertThat(status.status(owner,robot).batteryMillivolts()).isEqualTo(7000);
  inbound.accept(settings.telemetry(),telemetryJson(boot,9,pose,"7500",nav).replace("\"schemaVersion\":2","\"schemaVersion\":1").getBytes(),false,0,wire);
  assertThat(status.status(owner,robot).batteryMillivolts()).as("v1 telemetry is rejected").isEqualTo(7000);
 }
 @Test void strictTelemetryContractRejectsShapeAndRangeErrors(){
  var valid=telemetryJson(boot,1,"{\"frameId\":\"map\",\"x\":1,\"y\":2,\"yaw\":0.1,\"ageMs\":1}","7900","{\"armed\":false,\"faulted\":false,\"graphReady\":true}");
  assertThat(contract.telemetry(valid.getBytes()).path("sequence").asLong()).isEqualTo(1);
  for(String bad:List.of(valid.replace("TELEMETRY","COMMAND"),valid.replace(boot,"short"),valid.replace("\"sequence\":1","\"sequence\":0"),
    valid.replace("\"x\":1,","\"x\":1001,"),valid.replace("\"frameId\":\"map\"","\"frameId\":\"odom\""),valid.replace("7900","70000"),
    valid.replace("\"armed\":false","\"armed\":\"no\""),valid.substring(0,valid.length()-1)+",\"extra\":1}",valid+" {}"))
   assertThatThrownBy(()->contract.telemetry(bad.getBytes())).as(bad).isInstanceOf(com.hsmibot.common.api.ApiException.class);
 }
 String withPlan(String telemetry,String plan){return telemetry.substring(0,telemetry.length()-1)+",\"plan\":"+plan+"}";}
 String withHost(String telemetry,String host){return telemetry.substring(0,telemetry.length()-1)+",\"host\":"+host+"}";}
 @Test void optionalHostTelemetryIsExposedOnStatus() throws Exception{
  var valid=telemetryJson(boot,1,"null","7900","null");
  var host="{\"ageMs\":0,\"hostname\":\"hsmibot\",\"model\":\"Raspberry Pi 5 Model B Rev 1.0\",\"serial\":\"d83add36a1b2c3d4\",\"cpuCount\":4,\"cpuPercent\":18.4,\"cpuTempC\":47.2,\"memoryPercent\":41.5,\"uptimeSeconds\":86421}";
  assertThat(contract.telemetry(withHost(valid,host).getBytes()).path("host").path("serial").asText()).isEqualTo("d83add36a1b2c3d4");
  inbound.accept(settings.telemetry(),withHost(telemetryJson("e".repeat(32),1,"null","7900","null"),host).getBytes(),false,0,wire);
  var view=status.status(owner,robot);
  assertThat(view.online()).isTrue();
  assertThat(view.host().hostname()).isEqualTo("hsmibot");
  assertThat(view.host().serial()).isEqualTo("d83add36a1b2c3d4");
  assertThat(view.host().cpuTempC()).isEqualByComparingTo("47.2");
  for(String bad:List.of(host.replace("hsmibot","bad host"),host.replace("d83add36a1b2c3d4","XYZ"),
    host.replace("47.2","200"),host.replace("}",",\"extra\":1}"),"null","[]"))
   assertThatThrownBy(()->contract.telemetry(withHost(valid,bad).getBytes())).as(bad).isInstanceOf(com.hsmibot.common.api.ApiException.class);
 }
 @Test void optionalPlanIsStrictWhenPresent(){
  var valid=telemetryJson(boot,1,"null","7900","null");
  var plan="{\"frameId\":\"map\",\"ageMs\":300,\"points\":[[0.5,1],[1.25,-0.4]]}";
  assertThat(contract.telemetry(withPlan(valid,plan).getBytes()).path("plan").path("points").size()).isEqualTo(2);
  var many=String.join(",",java.util.Collections.nCopies(33,"[0,0]"));
  for(String bad:List.of(plan.replace("map","odom"),plan.replace("[[0.5,1],","["),plan.replace("[0.5,1]","[0.5,1,2]"),
    plan.replace("0.5","1000.5"),plan.replace("300","-1"),plan.replace("}",",\"extra\":1}"),"null","[]",
    "{\"frameId\":\"map\",\"ageMs\":1,\"points\":["+many+"]}",plan.replace("[0.5,1]","[\"0.5\",1]")))
   assertThatThrownBy(()->contract.telemetry(withPlan(valid,bad).getBytes())).as(bad).isInstanceOf(com.hsmibot.common.api.ApiException.class);
 }
 @Test void statusExposesTheLatestPlanOnlyWhileItIsReported() throws Exception{
  var pose="{\"frameId\":\"map\",\"x\":0.5,\"y\":1,\"yaw\":0,\"ageMs\":10}";var nav="{\"armed\":true,\"faulted\":false,\"graphReady\":true}";
  var planBoot="d".repeat(32);
  var sending=withPlan(telemetryJson(planBoot,1,pose,"7500",nav),"{\"frameId\":\"map\",\"ageMs\":300,\"points\":[[0.5,1],[1,1.2],[1.25,-0.4]]}");
  inbound.accept(settings.telemetry(),sending.getBytes(),false,0,wire);
  var robots=json.readTree(mvc.perform(get("/api/houses/"+house+"/robots/status").with(jwt().jwt(j->j.subject(owner.toString()))))
   .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).path("data");
  var plan=java.util.stream.StreamSupport.stream(robots.spliterator(),false)
   .filter(r->r.path("robotId").asLong()==robot).findFirst().orElseThrow().path("plan");
  assertThat(plan.path("frameId").asText()).isEqualTo("map");assertThat(plan.path("ageMs").asInt()).isEqualTo(300);
  assertThat(plan.path("points").size()).isEqualTo(3);
  assertThat(plan.path("points").path(2).path("x").asDouble()).isEqualTo(1.25);assertThat(plan.path("points").path(2).path("y").asDouble()).isEqualTo(-0.4);
  inbound.accept(settings.telemetry(),telemetryJson(planBoot,2,pose,"7500",nav).getBytes(),false,0,wire);
  assertThat(status.status(owner,robot).plan()).as("telemetry without a plan clears it").isNull();
 }
 @Test void ownerRegistersAndMembersListHouseRobots() throws Exception{
  var body="{\"robotName\":\"HSMIBot Pi\",\"serialNumber\":\"HSMI-PI5-"+UUID.randomUUID()+"\",\"model\":\"MK1\"}";
  var created=json.readTree(mvc.perform(post("/api/houses/"+house+"/robots").with(jwt().jwt(j->j.subject(owner.toString())))
   .contentType("application/json").content(body)).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString()).path("data");
  assertThat(created.path("status").asText()).isEqualTo("OFFLINE");assertThat(created.path("currentMapId").isNumber()).isTrue();
  mvc.perform(post("/api/houses/"+house+"/robots").with(jwt().jwt(j->j.subject(owner.toString()))).contentType("application/json").content(body))
   .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("ROBOT_SERIAL_EXISTS"));
  mvc.perform(get("/api/houses/"+house+"/robots").with(jwt().jwt(j->j.subject(owner.toString())))).andExpect(status().isOk())
   .andExpect(jsonPath("$.data.length()").value(2));
  var outsider=new TransactionTemplate(manager).execute(tx->{var a=new Account();a.setEmail(UUID.randomUUID()+"@example.com");a.setFullName("Outsider");
   a.setStatus(AccountStatus.ACTIVE);a.setEmailVerifiedAt(Instant.now());return accounts.saveAndFlush(a).getAccountId();});
  mvc.perform(post("/api/houses/"+house+"/robots").with(jwt().jwt(j->j.subject(outsider.toString()))).contentType("application/json").content(body))
   .andExpect(status().isForbidden());
  mvc.perform(get("/api/robots/"+robot+"/status").with(jwt().jwt(j->j.subject(outsider.toString())))).andExpect(status().isForbidden());
  mvc.perform(get("/api/robots/"+robot+"/status")).andExpect(status().isUnauthorized());
 }
 @Test void commandSubscriptionsRequireQos1WhileTelemetryMayBeDenied(){
  assertThat(PahoMqttWire.commandSubscriptionsGranted(new int[]{1,1,0,1})).isTrue();assertThat(PahoMqttWire.commandSubscriptionsGranted(new int[]{1,1,0x87,1})).isTrue();
  assertThat(PahoMqttWire.commandSubscriptionsGranted(new int[]{1,0,0,1})).isFalse();assertThat(PahoMqttWire.commandSubscriptionsGranted(new int[]{1,1,0,0x87})).isFalse();
 }
 @Test void aDeniedOperationAcksSubscriptionNeverBlocksNavigation(){
  assertThat(PahoMqttWire.commandSubscriptionsGranted(new int[]{1,1,0,1,1})).isTrue();
  assertThat(PahoMqttWire.commandSubscriptionsGranted(new int[]{1,1,0,1,0x87})).as("navigation still subscribed").isTrue();
  assertThat(PahoMqttWire.operationAcksGranted(new int[]{1,1,0,1,0x87})).isFalse();
  assertThat(PahoMqttWire.operationAcksGranted(new int[]{1,1,0,1,0})).as("operation ACKs need QoS 1").isFalse();
  assertThat(PahoMqttWire.operationAcksGranted(new int[]{1,1,0,1,1})).isTrue();
  assertThat(PahoMqttWire.commandSubscriptionsGranted(new int[]{1,1,0,0x87,1})).isFalse();
  assertThat(settings.operations()).isEqualTo("hsmibot/v2/robots/hsmibot/operations");
  assertThat(settings.operationAcks()).isEqualTo("hsmibot/v2/robots/hsmibot/operation-acks");
 }
 @Test void openApiExposesRobotEndpoints() throws Exception{
  var api=json.readTree(mvc.perform(get("/v3/api-docs")).andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).path("paths");
  assertThat(api.path("/api/houses/{houseId}/robots").path("post").path("operationId").asText()).isEqualTo("createHouseRobot");
  assertThat(api.path("/api/houses/{houseId}/robots").path("get").path("operationId").asText()).isEqualTo("listHouseRobots");
  assertThat(api.path("/api/robots/{robotId}/status").path("get").path("security").toString()).contains("bearerAuth");
  assertThat(api.path("/api/houses/{houseId}/robots/status").path("get").path("operationId").asText()).isEqualTo("listHouseRobotStatus");
 }
 /** Moves the Backend clock past this command's stored deadline instead of rewriting the row (PostgreSQL forbids that). */
 void pastDeadline(GatewayCommand c,long seconds){
  var stored=commands.findById(c.getCommandId()).orElseThrow().getExpiresAt();
  clock.advance(java.time.Duration.between(java.time.LocalDateTime.ofInstant(clock.instant(),java.time.ZoneOffset.UTC),stored).plusSeconds(seconds));
 }
}
