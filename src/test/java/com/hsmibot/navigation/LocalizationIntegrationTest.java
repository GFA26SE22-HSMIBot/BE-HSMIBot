package com.hsmibot.navigation;

import com.hsmibot.account.entity.*;
import com.hsmibot.account.repository.AccountRepository;
import com.hsmibot.house.entity.*;
import com.hsmibot.house.repository.*;
import com.hsmibot.mapping.entity.*;
import com.hsmibot.mapping.repository.*;
import com.hsmibot.mission.api.MissionDtos;
import com.hsmibot.mission.execution.MissionExecutionService;
import com.hsmibot.mission.service.MissionService;
import com.hsmibot.realtime.HouseRealtimePublisher;
import com.hsmibot.robot.entity.Robot;
import com.hsmibot.robot.repository.RobotRepository;
import com.hsmibot.robot.service.RobotTelemetryService;
import com.hsmibot.robot.service.TeleopService;
import com.hsmibot.workflow.entity.*;
import com.hsmibot.workflow.mqtt.*;
import com.hsmibot.workflow.repository.*;
import org.junit.jupiter.api.*;
import org.mockito.ArgumentCaptor;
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

/** H2 + MockMvc + MQTT wire double: localization OPERATION publication, ACK routing and telemetry status. */
@SpringBootTest(properties={"app.robot.mqtt.enabled=false","app.schedule.enabled=false","app.auth.allow-account-header=false"})
@AutoConfigureMockMvc @ActiveProfiles("test")
class LocalizationIntegrationTest {
 @Autowired AccountRepository accounts; @Autowired HouseRepository houses; @Autowired HouseMemberRepository members;
 @Autowired RobotRepository robots; @Autowired MapRepository maps; @Autowired ZoneRepository zones; @Autowired EndpointRepository endpoints;
 @Autowired WorkflowRepository workflows; @Autowired WorkflowTaskRepository tasks; @Autowired TaskStepRepository definitions;
 @Autowired MissionService missions; @Autowired MissionExecutionService execution; @Autowired MqttInbound inbound;
 @Autowired MqttSettings settings; @Autowired RobotTelemetryService status; @Autowired JsonMapper json;
 @Autowired MockMvc mvc; @Autowired PlatformTransactionManager manager;
 @MockitoBean MqttWire wire;
 @MockitoBean com.hsmibot.media.service.MediaUploadRecovery uploadRecovery;
 @MockitoBean com.hsmibot.mapping.service.MapStorage configurationStorage;
 @MockitoSpyBean TeleopService teleop;
 @MockitoSpyBean HouseRealtimePublisher realtime;
 Long owner,member,house,robot,map,workflow;

 Long account(String name){var a=new Account();a.setEmail(UUID.randomUUID()+"@example.com");a.setFullName(name);a.setStatus(AccountStatus.ACTIVE);a.setEmailVerifiedAt(Instant.now());return accounts.saveAndFlush(a).getAccountId();}
 void join(House h,Long accountId,MemberRole role){var m=new HouseMember();m.setHouse(h);m.setAccount(accounts.findById(accountId).orElseThrow());m.setRole(role);m.setStatus(MemberStatus.ACTIVE);m.setDisplayName(role.name());members.save(m);}
 @BeforeEach void fixture(){
  new TransactionTemplate(manager).executeWithoutResult(tx->{
   owner=account("Owner");member=account("Member");
   var h=new House();h.setOwnerAccount(accounts.findById(owner).orElseThrow());h.setHouseName("Pose house");h.setStatus("ACTIVE");house=houses.saveAndFlush(h).getHouseId();
   join(h,owner,MemberRole.OWNER);join(h,member,MemberRole.MEMBER);
   var m=new RobotMap();m.setHouse(h);m.setMapName("Apartment");m.setStatus("READY");m.setRobotMapKey("map_apartment_20261104");m.setFrameId("map");
   m.setResolution(new BigDecimal("0.05"));m.setOriginX(new BigDecimal("-0.634"));m.setOriginY(new BigDecimal("-3.88"));m.setWidth(120);m.setHeight(160);m.setOriginYaw(BigDecimal.ZERO);
   m.setBundleKey(UUID.randomUUID().toString());map=maps.saveAndFlush(m).getMapId();
   var z=new Zone();z.setMap(m);z.setZoneKey("ZONE_A");z.setZoneName("Kitchen");z.setZoneType("KEEP_OUT");z.setFrameId("map");z.setStatus("ACTIVE");
   z.setBoundaryData("[{\"x\":2,\"y\":2},{\"x\":3,\"y\":2},{\"x\":3,\"y\":3},{\"x\":2,\"y\":3}]");zones.saveAndFlush(z);
   var e=new Endpoint();e.setMap(m);e.setEndpointKey("EP_DOOR");e.setEndpointName("Cửa");e.setEndpointType("WAYPOINT");e.setFrameId("map");e.setStatus("ACTIVE");
   e.setPositionX(new BigDecimal("1.4"));e.setPositionY(new BigDecimal("2.0"));e.setOrientation(new BigDecimal("0.5"));endpoints.saveAndFlush(e);
   var r=new Robot();r.setHouse(h);r.setStatus("OFFLINE");r.setSerialNumber(UUID.randomUUID().toString());houses.findById(house).ifPresent(x->{x.setActiveMapId(m.getMapId());houses.saveAndFlush(x);});robot=robots.saveAndFlush(r).getRobotId();
   var w=new Workflow();w.setHouse(h);w.setWorkflowKey(UUID.randomUUID());w.setVersionNo(1);w.setWorkflowName("Go to door");w.setWorkflowType("PATROL");w.setStatus(WorkflowStatus.ACTIVE);w.setTemplate(false);w.setVariableContract(Map.of());workflow=workflows.saveAndFlush(w).getWorkflowId();
   var t=new WorkflowTask();t.setWorkflow(w);t.setSequenceNo(1);t.setTaskName("Move");t.setStatus(DefinitionStatus.ENABLED);t.setRequired(true);tasks.saveAndFlush(t);
   var s=new TaskStep();s.setWorkflowTask(t);s.setSequenceNo(1);s.setStepName("Move to door");s.setStepType("NAVIGATE");s.setAction("MOVE_TO_POINT");s.setStatus(DefinitionStatus.ENABLED);
   s.setStaticConfig(Map.of("schemaVersion",1,"endpointKey","EP_DOOR"));s.setInputContract(Map.of());s.setOutputMapping(Map.of());s.setTimeoutSeconds(30);s.setRetryCount(0);definitions.saveAndFlush(s);
  });
  settings.setEnabled(true);settings.setRobotDatabaseId(robot);settings.setNavigationEnabled(true);settings.setTelemetryOnlineSeconds(5);
  when(wire.ready()).thenReturn(true);
  when(configurationStorage.read(anyString(),anyString())).thenReturn("offline fixture bytes".getBytes(java.nio.charset.StandardCharsets.UTF_8));
 }
 @AfterEach void disable(){settings.setEnabled(false);settings.setNavigationEnabled(false);}
 String base(){return "/api/houses/"+house+"/robots/"+robot+"/localization";}
 org.springframework.test.web.servlet.ResultActions pose(Long account,String body) throws Exception{
  return mvc.perform(post(base()+"/initial-pose").with(jwt().jwt(j->j.subject(account.toString()))).contentType("application/json").content(body));
 }
 String body(double x,double y){return "{\"mapId\":"+map+",\"x\":"+x+",\"y\":"+y+",\"yaw\":4.0,\"saveAsStart\":true}";}
 String published(){var sent=ArgumentCaptor.forClass(String.class);verify(wire,atLeastOnce()).publish(eq(settings.operations()),sent.capture(),eq(10L));return sent.getValue();}

 @Test void ownerInitialPosePublishesTheOperationContract() throws Exception{
  var view=json.readTree(pose(owner,body(1.2,-0.4)).andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString()).path("data");
  assertThat(view.propertyNames()).containsExactlyInAnyOrder("requestId","operation","status","code","sentAt","observedAt");
  assertThat(view.path("status").asText()).isEqualTo("SENT");assertThat(view.path("operation").asText()).isEqualTo("SET_INITIAL_POSE");
  var n=json.readTree(published());
  assertThat(n.path("schemaVersion").asInt()).isEqualTo(2);assertThat(n.path("type").asText()).isEqualTo("OPERATION");
  assertThat(n.path("robotId").asText()).isEqualTo("hsmibot");assertThat(n.path("requestId").asText()).isEqualTo(view.path("requestId").asText());
  var params=n.path("params");
  assertThat(params.propertyNames()).containsExactlyInAnyOrder("map","x","y","yaw","saveAsStart");
  assertThat(params.path("map").propertyNames()).containsExactlyInAnyOrder("name","resolution","originX","originY","width","height");
  assertThat(params.path("map").path("name").asText()).isEqualTo("map_apartment_20261104");
  assertThat(params.path("map").path("resolution").asDouble()).isEqualTo(0.05);assertThat(params.path("map").path("originX").asDouble()).isEqualTo(-0.634);
  assertThat(params.path("map").path("originY").asDouble()).isEqualTo(-3.88);assertThat(params.path("map").path("width").asInt()).isEqualTo(120);
  assertThat(params.path("map").path("height").asInt()).isEqualTo(160);
  assertThat(params.path("x").asDouble()).isEqualTo(1.2);assertThat(params.path("y").asDouble()).isEqualTo(-0.4);
  assertThat(params.path("yaw").asDouble()).isCloseTo(4.0-2*Math.PI,within(1e-9));assertThat(params.path("saveAsStart").asBoolean()).isTrue();
  verify(wire,never()).publish(eq(settings.commands()),anyString(),anyLong());
 }
 @Test void ackThroughTheInboundTopicUpdatesTheRequestAndRealtime() throws Exception{
  var id=json.readTree(pose(owner,body(1.2,-0.4)).andReturn().getResponse().getContentAsString()).path("data").path("requestId").asText();
  var ack="{\"schemaVersion\":2,\"type\":\"OPERATION_ACK\",\"robotId\":\"hsmibot\",\"requestId\":\""+id+"\",\"operation\":\"SET_INITIAL_POSE\","
   +"\"accepted\":true,\"status\":\"INITIAL_POSE_PUBLISHED_START_SAVED\",\"observedAt\":\"2026-11-10T12:00:00.300Z\"}";
  inbound.accept(settings.operationAcks(),ack.getBytes(),false,1,wire);
  mvc.perform(get(base()+"/requests/"+id).with(jwt().jwt(j->j.subject(member.toString())))).andExpect(status().isOk())
   .andExpect(jsonPath("$.data.status").value("ACCEPTED")).andExpect(jsonPath("$.data.code").value("INITIAL_POSE_PUBLISHED_START_SAVED"))
   .andExpect(jsonPath("$.data.observedAt").value("2026-11-10T12:00:00.300Z"));
  verify(realtime).operationAck(eq(house),eq(robot),eq(id),eq("SET_INITIAL_POSE"),eq(true),eq("INITIAL_POSE_PUBLISHED_START_SAVED"),any());
  assertThatCode(()->inbound.accept(settings.operationAcks(),"garbage".getBytes(),false,1,wire)).as("a bad ACK never throws into the MQTT callback").doesNotThrowAnyException();
 }
 @Test void confirmIsOwnerOnlyAndMembersAreRejected() throws Exception{
  mvc.perform(post(base()+"/confirm").with(jwt().jwt(j->j.subject(owner.toString())))).andExpect(status().isAccepted())
   .andExpect(jsonPath("$.data.operation").value("CONFIRM_LOCALIZATION"));
  assertThat(json.readTree(published()).path("params").isEmpty()).isTrue();
  mvc.perform(post(base()+"/confirm").with(jwt().jwt(j->j.subject(member.toString())))).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("HOUSE_OWNER_REQUIRED"));
  pose(member,body(1.2,-0.4)).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("HOUSE_OWNER_REQUIRED"));
 }
 @Test void autoLocalizeIsOwnerOnly() throws Exception{
  mvc.perform(post(base()+"/auto").with(jwt().jwt(j->j.subject(owner.toString())))).andExpect(status().isAccepted())
   .andExpect(jsonPath("$.data.operation").value("AUTO_LOCALIZE")).andExpect(jsonPath("$.data.status").value("SENT"));
  assertThat(json.readTree(published()).path("params").isEmpty()).isTrue();
  mvc.perform(post(base()+"/auto").with(jwt().jwt(j->j.subject(member.toString())))).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("HOUSE_OWNER_REQUIRED"));
 }
 @Test void mapBoundsAndKeepOutAreCheckedLikeADirectGoal() throws Exception{
  pose(owner,body(2.5,2.5)).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("GOAL_IN_KEEP_OUT_ZONE"));
  pose(owner,body(-1,0)).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("COORDINATE_OUT_OF_BOUNDS"));
  pose(owner,"{\"mapId\":"+(map+999)+",\"x\":1,\"y\":0,\"yaw\":0}").andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MAP_MISMATCH"));
  pose(owner,"{\"mapId\":"+map+",\"x\":1,\"y\":0}").andExpect(status().isBadRequest());
  verify(wire,never()).publish(eq(settings.operations()),anyString(),anyLong());
 }
 @Test void executingMissionTeleopAndUnavailableMqttReject() throws Exception{
  var queued=missions.create(owner,house,new MissionDtos.Create(robot,"Nav","MANUAL",null,null,workflow)).id();
  pose(owner,body(1.2,-0.4)).andExpect(status().isAccepted()); // a QUEUED Mission has not given the Robot anything yet
  execution.start(owner,queued);
  pose(owner,body(1.2,-0.4)).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("ROBOT_BUSY"));
  execution.cancel(owner,queued,null);
  doReturn(true).when(teleop).controlActive(robot);
  mvc.perform(post(base()+"/confirm").with(jwt().jwt(j->j.subject(owner.toString())))).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("TELEOP_ACTIVE"));
  doReturn(false).when(teleop).controlActive(robot);
  when(wire.ready()).thenReturn(false);
  pose(owner,body(1.2,-0.4)).andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.code").value("ROBOT_OPERATION_UNAVAILABLE"));
  when(wire.ready()).thenReturn(true);settings.setEnabled(false);
  pose(owner,body(1.2,-0.4)).andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.code").value("ROBOT_OPERATION_UNAVAILABLE"));
 }
 String telemetry(long sequence,String localization){
  return "{\"schemaVersion\":2,\"type\":\"TELEMETRY\",\"robotId\":\"hsmibot\",\"bootId\":\""+"c".repeat(32)+"\",\"sequence\":"+sequence
   +",\"sentAt\":\"2026-11-10T12:00:00Z\",\"pose\":null,\"batteryMillivolts\":7500,\"navigation\":null"+(localization==null?"":",\"localization\":"+localization)+"}";
 }
 @Test void robotStatusExposesLocalizationWithFreshnessAndKeepsAbsentAsNull() throws Exception{
  inbound.accept(settings.telemetry(),telemetry(1,"{\"status\":\"UNVERIFIED\",\"startPose\":\"CONFIGURED\",\"amcl\":\"ACTIVE\",\"ageMs\":400,\"covariance\":{\"x\":0.21,\"y\":0.18,\"yaw\":0.12}}").getBytes(),false,0,wire);
  var view=json.readTree(mvc.perform(get("/api/robots/"+robot+"/status").with(jwt().jwt(j->j.subject(owner.toString()))))
   .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).path("data");
  var loc=view.path("localization");
  assertThat(loc.path("status").asText()).isEqualTo("UNVERIFIED");assertThat(loc.path("startPose").asText()).isEqualTo("CONFIGURED");
  assertThat(loc.path("amcl").asText()).isEqualTo("ACTIVE");assertThat(loc.path("ageMs").asInt()).isEqualTo(400);
  assertThat(loc.path("covariance").path("x").asDouble()).isEqualTo(0.21);assertThat(loc.path("live").asBoolean()).isTrue();
  assertThat(view.path("batteryMillivolts").asInt()).as("existing fields unchanged").isEqualTo(7500);
  inbound.accept(settings.telemetry(),telemetry(2,"{\"status\":\"READY\",\"startPose\":\"CONFIGURED\",\"amcl\":\"ACTIVE\",\"ageMs\":6000,\"covariance\":null}").getBytes(),false,0,wire);
  var stale=status.status(owner,robot).localization();
  assertThat(stale.status()).isEqualTo("READY");assertThat(stale.live()).as("older than the online window").isFalse();assertThat(stale.covariance()).isNull();
  inbound.accept(settings.telemetry(),telemetry(3,"null").getBytes(),false,0,wire);
  var none=status.status(owner,robot).localization();
  assertThat(none).isNotNull();assertThat(none.status()).isNull();assertThat(none.live()).isFalse();
  inbound.accept(settings.telemetry(),telemetry(4,null).getBytes(),false,0,wire);
  assertThat(status.status(owner,robot).localization()).as("absent key: no localization source").isNull();
  inbound.accept(settings.telemetry(),telemetry(5,"{\"status\":\"LOST\",\"startPose\":\"CONFIGURED\",\"amcl\":\"ACTIVE\",\"ageMs\":1,\"covariance\":null}").getBytes(),false,0,wire);
  assertThat(status.status(owner,robot).batteryMillivolts()).as("invalid localization rejects the whole sample").isEqualTo(7500);
 }
 @Test void openApiDocumentsTheLocalizationOperations() throws Exception{
  var api=json.readTree(mvc.perform(get("/v3/api-docs")).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
  var base="/api/houses/{houseId}/robots/{robotId}/localization";var paths=api.path("paths");
  assertThat(paths.path(base+"/initial-pose").path("post").path("operationId").asText()).isEqualTo("setRobotInitialPose");
  assertThat(paths.path(base+"/confirm").path("post").path("operationId").asText()).isEqualTo("confirmRobotLocalization");
  assertThat(paths.path(base+"/auto").path("post").path("operationId").asText()).isEqualTo("autoLocalizeRobot");
  assertThat(paths.path(base+"/requests/{requestId}").path("get").path("operationId").asText()).isEqualTo("getRobotLocalizationRequest");
  assertThat(paths.path(base+"/initial-pose").path("post").path("responses").has("202")).isTrue();
  assertThat(api.path("components").path("schemas").path("RobotStatus").path("properties").has("localization")).isTrue();
  assertThat(api.path("components").path("schemas").path("RobotLocalization").path("properties").has("live")).isTrue();
 }
}
