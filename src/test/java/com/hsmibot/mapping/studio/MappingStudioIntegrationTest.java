package com.hsmibot.mapping.studio;

import com.hsmibot.account.entity.*;
import com.hsmibot.account.repository.AccountRepository;
import com.hsmibot.common.api.ApiException;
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
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import javax.imageio.ImageIO;
import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** H2 + MockMvc + MQTT wire double: telemetry mode gating, Mapping Studio OPERATIONs, Gateway preview ingest and register. */
@SpringBootTest(properties={"app.robot.mqtt.enabled=false","app.schedule.enabled=false","app.auth.allow-account-header=false",
    "app.robot.gateway.shared-secret=mapping-test-key"})
@AutoConfigureMockMvc @ActiveProfiles("test")
class MappingStudioIntegrationTest {
 static final String KEY="mapping-test-key";
 @Autowired AccountRepository accounts; @Autowired HouseRepository houses; @Autowired HouseMemberRepository members;
 @Autowired RobotRepository robots; @Autowired MapRepository maps; @Autowired ZoneRepository zones; @Autowired EndpointRepository endpoints;
 @Autowired WorkflowRepository workflows; @Autowired WorkflowTaskRepository tasks; @Autowired TaskStepRepository definitions;
 @Autowired MissionService missions; @Autowired MissionExecutionService execution; @Autowired MqttInbound inbound;
 @Autowired MqttSettings settings; @Autowired JsonMapper json; @Autowired MockMvc mvc; @Autowired PlatformTransactionManager manager;
 @MockitoBean MqttWire wire;
 @MockitoBean com.hsmibot.media.service.MediaUploadRecovery uploadRecovery;
 @MockitoBean com.hsmibot.mapping.service.MapStorage storage;
 @MockitoSpyBean TeleopService teleop;
 @MockitoSpyBean HouseRealtimePublisher realtime;
 Long owner,member,house,robot,map,workflow;
 long telemetrySequence;

 Long account(String name){var a=new Account();a.setEmail(UUID.randomUUID()+"@example.com");a.setFullName(name);a.setStatus(AccountStatus.ACTIVE);a.setEmailVerifiedAt(Instant.now());return accounts.saveAndFlush(a).getAccountId();}
 void join(House h,Long accountId,MemberRole role){var m=new HouseMember();m.setHouse(h);m.setAccount(accounts.findById(accountId).orElseThrow());m.setRole(role);m.setStatus(MemberStatus.ACTIVE);m.setDisplayName(role.name());members.save(m);}
 @BeforeEach void fixture(){
  new TransactionTemplate(manager).executeWithoutResult(tx->{
   owner=account("Owner");member=account("Member");
   var h=new House();h.setOwnerAccount(accounts.findById(owner).orElseThrow());h.setHouseName("Mapping house");h.setStatus("ACTIVE");house=houses.saveAndFlush(h).getHouseId();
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
  telemetrySequence=0;
  when(wire.ready()).thenReturn(true);
  when(storage.read(anyString(),anyString())).thenReturn("offline fixture bytes".getBytes(StandardCharsets.UTF_8));
  when(storage.write(anyMap())).thenAnswer(i->UUID.randomUUID().toString());
 }
 @AfterEach void disable(){settings.setEnabled(false);settings.setNavigationEnabled(false);}

 String base(){return "/api/houses/"+house+"/robots/"+robot;}
 ResultActions as(Long account,org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request) throws Exception{
  return mvc.perform(request.with(jwt().jwt(j->j.subject(account.toString()))));
 }
 ResultActions post(Long account,String path,String body) throws Exception{
  var r=org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(base()+path);
  return as(account,body==null?r:r.contentType("application/json").content(body));
 }
 JsonNode data(ResultActions r) throws Exception{return json.readTree(r.andReturn().getResponse().getContentAsString()).path("data");}
 JsonNode lastOperation(){var sent=ArgumentCaptor.forClass(String.class);verify(wire,atLeastOnce()).publish(eq(settings.operations()),sent.capture(),eq(10L));return json.readTree(sent.getValue());}
 void mode(String mode){
  inbound.accept(settings.telemetry(),("{\"schemaVersion\":2,\"type\":\"TELEMETRY\",\"robotId\":\"hsmibot\",\"bootId\":\""+"d".repeat(32)+"\",\"sequence\":"+(++telemetrySequence)
   +",\"sentAt\":\"2026-11-10T12:00:00Z\",\"pose\":null,\"batteryMillivolts\":7500,\"navigation\":null"+(mode==null?"":",\"mode\":"+mode)+"}").getBytes(),false,0,wire);
 }
 static String mode(String mode,String state,String active,String previous,String maps){
  return "{\"mode\":\""+mode+"\",\"state\":\""+state+"\",\"activeMap\":"+(active==null?"null":"\""+active+"\"")+",\"previousMap\":"+(previous==null?"null":"\""+previous+"\"")
   +",\"maps\":"+maps+",\"lastRequestId\":null,\"lastResult\":\"MODE_ACTIVE\",\"ageMs\":100}";
 }
 static final String MAPPING=mode("MAPPING","ACTIVE","map_apartment_20261104",null,"[\"map_apartment_20261104\"]");
 static final String NAVIGATION=mode("NAVIGATION","ACTIVE","map_apartment_20261104","map_old","[\"map_apartment_20261104\",\"map_old\",\"home_20261110\"]");
 static String code(Throwable e){return ((ApiException)e).code();}
 static byte[] pgm(int width,int height,int max){
  var header=("P5\n# hsmibot\n"+width+" "+height+"\n"+max+"\n").getBytes(StandardCharsets.US_ASCII);
  int sample=max>255?2:1;var out=Arrays.copyOf(header,header.length+width*height*sample);
  int[] values={0,254,205};
  for(int i=0;i<width*height;i++)out[header.length+i*sample]=(byte)values[i%3];
  return out;
 }
 ResultActions upload(String path,String key,String query,String type,byte[] body) throws Exception{
  var r=org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/gateway/robots/"+robot+"/mapping"+path+"?"+query).content(body);
  if(type!=null)r.contentType(type);
  if(key!=null)r.header("X-Robot-Gateway-Key",key);
  return mvc.perform(r);
 }
 static String query(long sequence,int width,int height){return "sequence="+sequence+"&resolution=0.05&originX=-10.0&originY=-7.5&width="+width+"&height="+height;}
 static final String PGM="image/x-portable-graymap";

 @Test void telemetryModeIsExposedAndGatesMissionDirectGoalAndLocalization() throws Exception{
  mode(MAPPING);
  var view=data(as(owner,get("/api/robots/"+robot+"/status")).andExpect(status().isOk())).path("mode");
  assertThat(view.propertyNames()).containsExactlyInAnyOrder("mode","state","activeMap","activeMapSha256","previousMap","maps","lastRequestId","lastResult","driveMode","ageMs","live");
  assertThat(view.path("driveMode").isNull()).isTrue();
  assertThat(view.path("mode").asText()).isEqualTo("MAPPING");assertThat(view.path("live").asBoolean()).isTrue();
  assertThat(view.path("maps").get(0).asText()).isEqualTo("map_apartment_20261104");
  assertThat(data(as(owner,get("/api/houses/"+house+"/robots/status"))).get(0).path("mode").path("state").asText()).isEqualTo("ACTIVE");
  verify(realtime,timeout(2000).atLeastOnce()).robot(eq(house),argThat(s->s.mode()!=null&&"MAPPING".equals(s.mode().mode())),eq("robot.status.changed"));

  post(owner,"/navigation/goals","{\"mapId\":"+map+",\"x\":1.0,\"y\":0.0,\"yaw\":0.0}").andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("ROBOT_MODE_MAPPING"));
  post(owner,"/localization/initial-pose","{\"mapId\":"+map+",\"x\":1.2,\"y\":-0.4,\"yaw\":0.0}").andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("ROBOT_MODE_MAPPING"));
  post(owner,"/localization/confirm",null).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("ROBOT_MODE_MAPPING"));
  var queued=missions.create(owner,house,new MissionDtos.Create(robot,"Nav","MANUAL",null,null,workflow)).id();
  assertThatThrownBy(()->execution.start(owner,queued)).satisfies(e->assertThat(code(e)).isEqualTo("ROBOT_MODE_MAPPING"));
  execution.releaseQueue(robot);
  assertThat(missions.get(owner,queued).status()).as("mapping keeps the queue QUEUED, never fails it").isEqualTo("QUEUED");

  mode(mode("NAVIGATION","SWITCHING","map_apartment_20261104",null,"[]"));
  post(owner,"/localization/confirm",null).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("ROBOT_MODE_MAPPING"));
  mode(NAVIGATION);
  post(owner,"/localization/confirm",null).andExpect(status().isAccepted());
  mode(null);
  post(owner,"/localization/initial-pose","{\"mapId\":"+map+",\"x\":1.2,\"y\":-0.4,\"yaw\":0.0}").andExpect(status().isAccepted());
  assertThat(data(as(owner,get("/api/robots/"+robot+"/status"))).path("mode").isNull()).as("absent key: older Robot").isTrue();
  execution.cancel(owner,queued,null);
 }

 @Test void staleModeTelemetryDoesNotBlock() throws Exception{
  mode(MAPPING.replace("\"ageMs\":100","\"ageMs\":6000"));
  assertThat(data(as(owner,get("/api/robots/"+robot+"/status"))).path("mode").path("live").asBoolean()).isFalse();
  post(owner,"/localization/confirm",null).andExpect(status().isAccepted());
 }

 @Test void startPublishesStartMappingAndChecksRoleBusyTeleopModeAndMqtt() throws Exception{
  var view=data(post(owner,"/mapping/start",null).andExpect(status().isAccepted()));
  assertThat(view.propertyNames()).containsExactlyInAnyOrder("requestId","operation","status","code","sentAt","observedAt");
  assertThat(view.path("operation").asText()).isEqualTo("START_MAPPING");assertThat(view.path("status").asText()).isEqualTo("SENT");
  var n=lastOperation();
  assertThat(n.propertyNames()).containsExactlyInAnyOrder("schemaVersion","type","robotId","requestId","operation","sentAt","expiresAt","params");
  assertThat(n.path("type").asText()).isEqualTo("OPERATION");assertThat(n.path("operation").asText()).isEqualTo("START_MAPPING");
  assertThat(n.path("requestId").asText()).isEqualTo(view.path("requestId").asText());
  assertThat(n.path("params").path("driveMode").asText()).isEqualTo("MANUAL");
  verify(wire,never()).publish(eq(settings.commands()),anyString(),anyLong());

  var auto=data(post(owner,"/mapping/start","{\"driveMode\":\"AUTO\"}").andExpect(status().isAccepted()));
  assertThat(lastOperation().path("params").path("driveMode").asText()).isEqualTo("AUTO");
  assertThat(auto.path("operation").asText()).isEqualTo("START_MAPPING");
  post(owner,"/mapping/start","{\"driveMode\":\"FAST\"}").andExpect(status().isBadRequest())
      .andExpect(jsonPath("$.code").value("DRIVE_MODE_INVALID"));

  post(member,"/mapping/start",null).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("HOUSE_OWNER_REQUIRED"));
  var queued=missions.create(owner,house,new MissionDtos.Create(robot,"Nav","MANUAL",null,null,workflow)).id();
  post(owner,"/mapping/start",null).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("ROBOT_BUSY"));
  execution.cancel(owner,queued,null);
  doReturn(true).when(teleop).controlActive(robot);
  post(owner,"/mapping/start",null).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("TELEOP_ACTIVE"));
  post(owner,"/mapping/stop",null).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("TELEOP_ACTIVE"));
  doReturn(false).when(teleop).controlActive(robot);
  mode(MAPPING);
  var stuck=missions.create(owner,house,new MissionDtos.Create(robot,"Stuck","MANUAL",null,null,workflow)).id();
  // leftover QUEUED Mission must not trap STOP while already Mapping
  post(owner,"/mapping/stop",null).andExpect(status().isAccepted());
  assertThat(lastOperation().path("operation").asText()).isEqualTo("STOP_MAPPING");
  execution.cancel(owner,stuck,null);
  mode(MAPPING);
  post(owner,"/mapping/start",null).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("ROBOT_MODE_MAPPING"));
  mode(NAVIGATION);
  when(wire.ready()).thenReturn(false);
  post(owner,"/mapping/start",null).andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.code").value("ROBOT_OPERATION_UNAVAILABLE"));
  when(wire.ready()).thenReturn(true);
  as(owner,org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/houses/"+house+"/robots/"+(robot+999)+"/mapping/start"))
   .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("ROBOT_NOT_FOUND"));
 }

 @Test void stopAndSaveRequireMappingWhenTelemetryIsLiveAndValidateTheName() throws Exception{
  mode(NAVIGATION);
  post(owner,"/mapping/stop",null).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("ROBOT_MODE_NAVIGATION"));
  post(owner,"/mapping/save","{\"name\":\"home_20261110\"}").andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("ROBOT_MODE_NAVIGATION"));
  mode(MAPPING);
  for(var bad:List.of("ab","Home_1","1abc","home-1","h"+"a".repeat(48),""))
   post(owner,"/mapping/save","{\"name\":\""+bad+"\"}").andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("MAP_NAME_INVALID"));
  post(owner,"/mapping/save","{}").andExpect(status().isBadRequest());
  post(member,"/mapping/save","{\"name\":\"home_20261110\"}").andExpect(status().isForbidden());
  verify(wire,never()).publish(eq(settings.operations()),anyString(),anyLong());
  doReturn(true).when(teleop).controlActive(robot);
  assertThat(data(post(owner,"/mapping/save","{\"name\":\"home_20261110\"}").andExpect(status().isAccepted())).path("operation").asText())
   .as("Teleop drives while mapping; saving stays allowed").isEqualTo("SAVE_MAP");
  doReturn(false).when(teleop).controlActive(robot);
  var n=lastOperation();
  assertThat(n.path("operation").asText()).isEqualTo("SAVE_MAP");
  assertThat(n.path("params").propertyNames()).containsExactly("name");assertThat(n.path("params").path("name").asText()).isEqualTo("home_20261110");
  data(post(owner,"/mapping/stop",null).andExpect(status().isAccepted()));
  assertThat(lastOperation().path("operation").asText()).isEqualTo("STOP_MAPPING");
  assertThat(lastOperation().path("params").isEmpty()).isTrue();
  mode(mode("MAPPING","SWITCHING",null,null,"[]"));
  post(owner,"/mapping/stop",null).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("ROBOT_MODE_MAPPING"));
 }

 Long secondMap(String key){
  return new TransactionTemplate(manager).execute(tx->{
   var m=new RobotMap();m.setHouse(houses.findById(house).orElseThrow());m.setMapName(key);m.setStatus("READY");m.setRobotMapKey(key);m.setFrameId("map");
   m.setResolution(new BigDecimal("0.05"));m.setOriginX(BigDecimal.ZERO);m.setOriginY(BigDecimal.ZERO);m.setWidth(10);m.setHeight(10);m.setOriginYaw(BigDecimal.ZERO);
   m.setBundleKey(UUID.randomUUID().toString());m.setImageSha256("a".repeat(64));return maps.saveAndFlush(m).getMapId();
  });
 }

 /** The T06 robot-scoped paths delegate to the House activation by robotMapKey and keep the request registry shape. */
 @Test void applyAndRollbackDelegateToHouseActivationAndShareTheRequestRegistry() throws Exception{
  secondMap("home_20261110");
  mode(NAVIGATION);
  post(owner,"/maps/apply","{\"name\":\"Bad\"}").andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("MAP_NAME_INVALID"));
  post(owner,"/maps/apply","{\"name\":\"not_in_house\"}").andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MAP_NOT_FOUND"));
  post(owner,"/maps/apply","{\"name\":\"map_apartment_20261104\"}").andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MAP_ALREADY_ACTIVE"));
  // Active Map is apartment but Robot reports another stem: Apply again to resync.
  mode(mode("NAVIGATION","ACTIVE","home_20261110",null,"[\"home_20261110\",\"map_apartment_20261104\"]"));
  var resync=data(post(owner,"/maps/apply","{\"name\":\"map_apartment_20261104\"}").andExpect(status().isAccepted()));
  assertThat(resync.path("operation").asText()).isEqualTo("APPLY_MAP");
  assertThat(lastOperation().path("params").path("name").asText()).isEqualTo("map_apartment_20261104");
  String resyncId=resync.path("requestId").asText();
  // Settle the pending request (Robot refused) so a later Apply is not blocked by ACTIVATION_PENDING.
  mode("{\"mode\":\"NAVIGATION\",\"state\":\"ACTIVE\",\"activeMap\":\"home_20261110\",\"previousMap\":null,"
   +"\"maps\":[\"home_20261110\",\"map_apartment_20261104\"],\"lastRequestId\":\""+resyncId+"\",\"lastResult\":\"MAP_NOT_FOUND\",\"ageMs\":100}");
  mode(NAVIGATION);
  post(owner,"/maps/apply","{\"name\":\"map_apartment_20261104\"}").andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MAP_ALREADY_ACTIVE"));
  post(owner,"/maps/rollback",null).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("NO_PREVIOUS_MAP"));
  post(member,"/maps/rollback",null).andExpect(status().isForbidden());
  mode(MAPPING);
  post(owner,"/maps/apply","{\"name\":\"home_20261110\"}").andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("ROBOT_MODE_MAPPING"));
  mode(NAVIGATION);
  var view=data(post(owner,"/maps/apply","{\"name\":\"home_20261110\"}").andExpect(status().isAccepted()));
  assertThat(view.propertyNames()).containsExactlyInAnyOrder("requestId","operation","status","code","sentAt","observedAt");
  assertThat(view.path("operation").asText()).isEqualTo("APPLY_MAP");
  var n=lastOperation();
  assertThat(n.path("operation").asText()).isEqualTo("APPLY_MAP");
  assertThat(n.path("params").propertyNames()).containsExactlyInAnyOrder("name","imageSha256");
  assertThat(n.path("params").path("name").asText()).isEqualTo("home_20261110");assertThat(n.path("params").path("imageSha256").asText()).isEqualTo("a".repeat(64));
  var id=view.path("requestId").asText();
  inbound.accept(settings.operationAcks(),("{\"schemaVersion\":2,\"type\":\"OPERATION_ACK\",\"robotId\":\"hsmibot\",\"requestId\":\""+id+"\",\"operation\":\"APPLY_MAP\","
   +"\"accepted\":true,\"status\":\"MAP_APPLY_REQUESTED\",\"observedAt\":\"2026-11-10T12:00:00.300Z\"}").getBytes(),false,1,wire);
  as(member,get(base()+"/localization/requests/"+id)).andExpect(status().isOk())
   .andExpect(jsonPath("$.data.status").value("ACCEPTED")).andExpect(jsonPath("$.data.code").value("MAP_APPLY_REQUESTED"))
   .andExpect(jsonPath("$.data.operation").value("APPLY_MAP"));
  verify(realtime).operationAck(eq(house),eq(robot),eq(id),eq("APPLY_MAP"),eq(true),eq("MAP_APPLY_REQUESTED"),any());
  post(owner,"/maps/apply","{\"name\":\"home_20261110\"}").andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("ACTIVATION_PENDING"));
  assertThat(houses.findById(house).orElseThrow().getActiveMapId()).as("unchanged until the Robot confirms").isEqualTo(map);
 }

 @Test void gatewayPreviewIngestAuthValidationStaleAndPngOutput() throws Exception{
  as(member,get(base()+"/mapping/preview")).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("MAPPING_PREVIEW_NOT_FOUND"));
  var body=pgm(6,4,255);
  upload("/preview",null,query(1,6,4),PGM,body).andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("GATEWAY_UNAUTHORIZED"));
  upload("/preview","wrong",query(1,6,4),PGM,body).andExpect(status().isUnauthorized());
  mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/gateway/robots/"+(robot+999)+"/mapping/preview?"+query(1,6,4))
   .contentType(PGM).content(body).header("X-Robot-Gateway-Key",KEY)).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("GATEWAY_ROBOT_MISMATCH"));
  for(var bad:List.of(
    new Object[]{query(1,6,4),"application/octet-stream",body},
    new Object[]{query(1,6,4),null,body},
    new Object[]{query(1,7,4),PGM,body},
    new Object[]{query(1,6,5),PGM,body},
    new Object[]{query(0,6,4),PGM,body},
    new Object[]{query(1,6,4).replace("resolution=0.05","resolution=0"),PGM,body},
    new Object[]{query(1,6,4).replace("originX=-10.0","originX=NaN"),PGM,body},
    new Object[]{query(1,6,4).replace("sequence=1","sequence=abc"),PGM,body},
    new Object[]{query(1,6,4).replace("&height=4",""),PGM,body},
    new Object[]{query(1,0,4),PGM,pgm(0,4,255)},
    new Object[]{query(1,2049,1),PGM,pgm(2049,1,255)},
    new Object[]{query(1,6,4),PGM,pgm(6,4,65535)},
    new Object[]{query(1,6,4),PGM,("P2\n6 4\n255\n"+"0 ".repeat(24)).getBytes(StandardCharsets.US_ASCII)},
    new Object[]{query(1,6,4),PGM,Arrays.copyOf(body,body.length-1)},
    new Object[]{query(1,6,4),PGM,new byte[0]}))
   upload("/preview",KEY,(String)bad[0],(String)bad[1],(byte[])bad[2]).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("MAPPING_PREVIEW_INVALID"));

  upload("/preview",KEY,query(4,2048,2048),PGM,pgm(2048,2048,255)).andExpect(status().isNoContent()); // full 2048 x 2048 raster plus header
  upload("/preview",KEY,query(5,6,4),PGM,body).andExpect(status().isNoContent());
  upload("/preview",KEY,query(5,6,4),PGM,body).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MAPPING_PREVIEW_STALE"));
  upload("/preview",KEY,query(4,6,4),PGM,body).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MAPPING_PREVIEW_STALE"));
  var response=as(member,get(base()+"/mapping/preview")).andExpect(status().isOk()).andExpect(content().contentType("image/png"))
   .andExpect(header().string("Cache-Control","no-store")).andReturn().getResponse();
  var image=ImageIO.read(new ByteArrayInputStream(response.getContentAsByteArray()));
  assertThat(image.getWidth()).isEqualTo(6);assertThat(image.getHeight()).isEqualTo(4);
  assertThat(image.getRaster().getSample(0,0,0)).isEqualTo(0);assertThat(image.getRaster().getSample(1,0,0)).isEqualTo(254);
  assertThat(image.getRaster().getSample(2,0,0)).isEqualTo(205);

  upload("/preview",KEY,query(6,3,2),PGM,pgm(3,2,255)).andExpect(status().isNoContent());
  var status=data(as(member,get(base()+"/mapping/status")).andExpect(status().isOk()));
  assertThat(status.propertyNames()).containsExactlyInAnyOrder("robotId","mode","preview","houseMap","mapMismatch");
  var preview=status.path("preview");
  assertThat(preview.propertyNames()).containsExactlyInAnyOrder("sequence","resolution","originX","originY","width","height","receivedAt","ageMs");
  assertThat(preview.path("sequence").asLong()).isEqualTo(6);assertThat(preview.path("width").asInt()).isEqualTo(3);assertThat(preview.path("height").asInt()).isEqualTo(2);
  assertThat(preview.path("resolution").asDouble()).isEqualTo(0.05);assertThat(preview.path("originX").asDouble()).isEqualTo(-10.0);assertThat(preview.path("originY").asDouble()).isEqualTo(-7.5);
  assertThat(status.path("houseMap").path("mapId").asLong()).isEqualTo(map);
  assertThat(status.path("houseMap").path("robotMapKey").asText()).isEqualTo("map_apartment_20261104");
  assertThat(status.path("mode").isNull()).isTrue();assertThat(status.path("mapMismatch").asBoolean()).isFalse();
  mode(mode("MAPPING","ACTIVE","other_map",null,"[]"));
  assertThat(data(as(member,get(base()+"/mapping/status"))).path("mapMismatch").asBoolean()).isTrue();
  as(account("Stranger"),get(base()+"/mapping/status")).andExpect(status().isForbidden());
 }

 @Test void savedBundlesKeepTheThreeNewestAndRetriesAreIdempotent() throws Exception{
  upload("/saved-maps/Bad",KEY,query(1,6,4),PGM,pgm(6,4,255)).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("MAP_NAME_INVALID"));
  upload("/saved-maps/home_a",null,query(1,6,4),PGM,pgm(6,4,255)).andExpect(status().isUnauthorized());
  upload("/saved-maps/home_a",KEY,query(1,6,5),PGM,pgm(6,4,255)).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("MAPPING_PREVIEW_INVALID"));
  for(var name:List.of("home_a","home_b","home_c","home_d"))upload("/saved-maps/"+name,KEY,query(10,6,4),PGM,pgm(6,4,255)).andExpect(status().isNoContent());
  upload("/saved-maps/home_d",KEY,query(10,6,4),PGM,pgm(6,4,255)).andExpect(status().isNoContent());
  upload("/saved-maps/home_d",KEY,query(10,3,2),PGM,pgm(3,2,255)).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MAPPING_PREVIEW_STALE"));
  var list=data(as(member,get(base()+"/mapping/saved-maps")).andExpect(status().isOk()));
  assertThat(list.size()).isEqualTo(3);
  assertThat(list.get(0).propertyNames()).containsExactlyInAnyOrder("name","width","height","resolution","originX","originY","receivedAt");
  assertThat(List.of(list.get(0).path("name").asText(),list.get(1).path("name").asText(),list.get(2).path("name").asText()))
   .containsExactly("home_d","home_c","home_b");
  assertThat(list.get(0).path("width").asInt()).isEqualTo(6);assertThat(list.get(0).path("originY").asDouble()).isEqualTo(-7.5);
 }

 @Test void registerAddsANewMapAndPromoteIsOnlyAnAlias() throws Exception{
  upload("/saved-maps/home_20261110",KEY,query(3,6,4),PGM,pgm(6,4,255)).andExpect(status().isNoContent());
  post(member,"/mapping/saved-maps/home_20261110/register",null).andExpect(status().isForbidden());
  post(owner,"/mapping/saved-maps/unknown_map/register",null).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("SAVED_MAP_NOT_FOUND"));
  var queued=missions.create(owner,house,new MissionDtos.Create(robot,"Nav","MANUAL",null,null,workflow)).id();
  var view=data(post(owner,"/mapping/saved-maps/home_20261110/register",null).andExpect(status().isOk()));
  execution.cancel(owner,queued,null);
  assertThat(view.path("robotMapKey").asText()).isEqualTo("home_20261110");assertThat(view.path("mapName").asText()).isEqualTo("home_20261110");
  assertThat(view.path("status").asText()).isEqualTo("READY");assertThat(view.path("width").asInt()).isEqualTo(6);assertThat(view.path("height").asInt()).isEqualTo(4);
  assertThat(view.path("resolution").asDouble()).isEqualTo(0.05);assertThat(view.path("originX").asDouble()).isEqualTo(-10.0);assertThat(view.path("originY").asDouble()).isEqualTo(-7.5);
  assertThat(view.path("imageSha256").asText()).isEqualTo(com.hsmibot.mapping.service.ActiveMaps.sha256(pgm(6,4,255)));
  Long newMap=view.path("mapId").asLong();
  assertThat(maps.findById(map)).as("never deletes the old Map").isPresent();
  assertThat(zones.findByMapMapIdOrderByZoneId(map)).hasSize(1);assertThat(endpoints.findByMapMapIdOrderByEndpointId(map)).hasSize(1);
  assertThat(zones.findByMapMapIdOrderByZoneId(newMap)).isEmpty();assertThat(endpoints.findByMapMapIdOrderByEndpointId(newMap)).isEmpty();
  assertThat(houses.findById(house).orElseThrow().getActiveMapId()).as("registering never activates").isEqualTo(map);
  @SuppressWarnings("unchecked") ArgumentCaptor<Map<String,byte[]>> files=ArgumentCaptor.forClass(Map.class);
  verify(storage).write(files.capture());
  assertThat(files.getValue()).containsKeys("map.pgm","map.yaml","endpoints.yaml","zones.yaml","map.png");
  assertThat(files.getValue().get("map.pgm")).isEqualTo(pgm(6,4,255));
  assertThat(new String(files.getValue().get("map.yaml"),StandardCharsets.UTF_8)).isEqualTo(
   "image: home_20261110.pgm\nmode: trinary\nresolution: 0.05\norigin: [-10.0, -7.5, 0]\nnegate: 0\noccupied_thresh: 0.65\nfree_thresh: 0.196\n");
  assertThat(new String(files.getValue().get("endpoints.yaml"),StandardCharsets.UTF_8)).isEqualTo("map_id: home_20261110\nendpoints: {}\n");
  verify(storage,never()).delete(anyString());
  post(owner,"/mapping/saved-maps/home_20261110/register",null).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MAP_KEY_EXISTS"));
  upload("/saved-maps/home_20261111",KEY,query(4,6,4),PGM,pgm(6,4,255)).andExpect(status().isNoContent());
  var alias=data(post(owner,"/mapping/saved-maps/home_20261111/promote",null).andExpect(status().isOk()));
  assertThat(maps.findByHouseHouseIdOrderByMapId(house)).extracting(RobotMap::getMapId).containsExactly(map,newMap,alias.path("mapId").asLong());
  mode(NAVIGATION);
  var status=data(as(owner,get(base()+"/mapping/status")));
  assertThat(status.path("houseMap").path("robotMapKey").asText()).isEqualTo("map_apartment_20261104");
  assertThat(status.path("mapMismatch").asBoolean()).isFalse();
 }

 @Test void openApiDocumentsTheMappingStudioOperations() throws Exception{
  var api=json.readTree(mvc.perform(get("/v3/api-docs")).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
  var paths=api.path("paths");var b="/api/houses/{houseId}/robots/{robotId}";
  assertThat(paths.path(b+"/mapping/status").path("get").path("operationId").asText()).isEqualTo("getRobotMappingStatus");
  assertThat(paths.path(b+"/mapping/start").path("post").path("operationId").asText()).isEqualTo("startRobotMapping");
  assertThat(paths.path(b+"/mapping/stop").path("post").path("operationId").asText()).isEqualTo("stopRobotMapping");
  assertThat(paths.path(b+"/mapping/save").path("post").path("operationId").asText()).isEqualTo("saveRobotMap");
  assertThat(paths.path(b+"/mapping/preview").path("get").path("operationId").asText()).isEqualTo("getRobotMappingPreview");
  assertThat(paths.path(b+"/mapping/saved-maps").path("get").path("operationId").asText()).isEqualTo("listRobotSavedMaps");
  assertThat(paths.path(b+"/mapping/saved-maps/{name}/promote").path("post").path("operationId").asText()).isEqualTo("promoteRobotSavedMap");
  assertThat(paths.path(b+"/mapping/saved-maps/{name}/promote").path("post").path("deprecated").asBoolean()).isTrue();
  assertThat(paths.path(b+"/mapping/saved-maps/{name}/register").path("post").path("operationId").asText()).isEqualTo("registerRobotSavedMap");
  assertThat(paths.path(b+"/maps/apply").path("post").path("operationId").asText()).isEqualTo("applyRobotMap");
  assertThat(paths.path(b+"/maps/rollback").path("post").path("operationId").asText()).isEqualTo("rollbackRobotMap");
  var g="/api/gateway/robots/{robotId}/mapping";
  assertThat(paths.path(g+"/preview").path("post").path("operationId").asText()).isEqualTo("uploadRobotMappingPreview");
  assertThat(paths.path(g+"/saved-maps/{name}").path("post").path("operationId").asText()).isEqualTo("uploadRobotSavedMap");
  assertThat(paths.path(g+"/preview").path("post").path("security").get(0).has("robotGatewayKey")).isTrue();
  assertThat(paths.path(g+"/preview").path("post").path("requestBody").path("content").has(PGM)).isTrue();
  assertThat(api.path("components").path("schemas").path("RobotStatus").path("properties").has("mode")).isTrue();
  assertThat(api.path("components").path("schemas").path("RobotMode").path("properties").has("live")).isTrue();
 }
}
