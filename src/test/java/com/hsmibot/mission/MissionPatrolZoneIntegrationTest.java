package com.hsmibot.mission;

import com.hsmibot.account.entity.*;
import com.hsmibot.account.repository.AccountRepository;
import com.hsmibot.alert.repository.AlertRepository;
import com.hsmibot.common.api.ApiException;
import com.hsmibot.house.entity.*;
import com.hsmibot.house.repository.*;
import com.hsmibot.mapping.entity.*;
import com.hsmibot.mapping.repository.*;
import com.hsmibot.media.service.MediaStorage;
import com.hsmibot.mission.api.MissionDtos;
import com.hsmibot.mission.execution.MissionExecutionService;
import com.hsmibot.mission.service.MissionService;
import com.hsmibot.robot.entity.Robot;
import com.hsmibot.robot.repository.RobotRepository;
import com.hsmibot.workflow.entity.*;
import com.hsmibot.workflow.mqtt.*;
import com.hsmibot.workflow.repository.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Offline PATROL_ZONE: Endpoints assigned to the Zone (database) -> one COMMAND -> mock Robot uploads -> STEP_RESULT per stop. */
@SpringBootTest(properties={"app.robot.mqtt.enabled=false","app.schedule.enabled=false","app.auth.allow-account-header=false",
    "app.robot.gateway.shared-secret=patrol-test-key","app.face.analysis.enabled=false"})
@AutoConfigureMockMvc @ActiveProfiles("test")
class MissionPatrolZoneIntegrationTest {
 @Autowired AccountRepository accounts; @Autowired HouseRepository houses; @Autowired HouseMemberRepository members;
 @Autowired RobotRepository robots; @Autowired MapRepository maps; @Autowired EndpointRepository endpoints; @Autowired ZoneRepository zones;
 @Autowired WorkflowRepository workflows; @Autowired WorkflowTaskRepository tasks; @Autowired TaskStepRepository definitions;
 @Autowired GatewayCommandRepository commands; @Autowired com.hsmibot.media.repository.MediaRepository media; @Autowired AlertRepository alerts;
 @Autowired MissionService service; @Autowired MissionExecutionService execution; @Autowired MqttCommandService mqtt;
 @Autowired MqttContract contract; @Autowired MqttSettings settings; @Autowired JsonMapper json;
 @Autowired com.hsmibot.mission.emergency.FireEmergencyPauseService firePause;
 @Autowired com.hsmibot.mission.emergency.EmergencyOperationAckService emergencyAcks;
 @Autowired MockMvc mvc; @Autowired PlatformTransactionManager manager;
 @Autowired org.springframework.jdbc.core.JdbcTemplate ledgerJdbc;
 @Autowired com.hsmibot.media.service.MediaUploadReadiness ledgerReadiness;
 @MockitoBean MqttWire wire;
 @MockitoBean com.hsmibot.media.service.MediaUploadRecovery uploadRecovery;
 @MockitoBean MediaStorage storage;
 Long owner,house,robot,map;
 final Map<String,byte[]> stagedObjects=new java.util.concurrent.ConcurrentHashMap<>();
 final Map<String,byte[]> publishedObjects=new java.util.concurrent.ConcurrentHashMap<>();

 @BeforeEach void fixture() throws Exception {
  H2MediaLedgerFixture.prepare(ledgerJdbc,ledgerReadiness);
  new TransactionTemplate(manager).executeWithoutResult(tx->{
   var a=new Account();a.setEmail(UUID.randomUUID()+"@example.com");a.setFullName("Fixture owner");a.setStatus(AccountStatus.ACTIVE);a.setEmailVerifiedAt(Instant.now());owner=accounts.saveAndFlush(a).getAccountId();
   var h=new House();h.setOwnerAccount(a);h.setHouseName("Fixture house");h.setStatus("ACTIVE");house=houses.saveAndFlush(h).getHouseId();
   var member=new HouseMember();member.setHouse(h);member.setAccount(a);member.setRole(MemberRole.OWNER);member.setStatus(MemberStatus.ACTIVE);member.setDisplayName("Owner");members.save(member);
   var m=new RobotMap();m.setHouse(h);m.setMapName("Classroom");m.setStatus("READY");m.setRobotMapKey("map_"+UUID.randomUUID());m.setFrameId("map");
   m.setResolution(BigDecimal.ONE);m.setOriginX(BigDecimal.ZERO);m.setOriginY(BigDecimal.ZERO);m.setWidth(20);m.setHeight(20);m.setOriginYaw(BigDecimal.ZERO);m.setBundleKey(UUID.randomUUID().toString());
   map=maps.saveAndFlush(m).getMapId();
   var zoneA=zone(m,"ZONE_A","[{\"x\":0,\"y\":0},{\"x\":5,\"y\":0},{\"x\":5,\"y\":5},{\"x\":0,\"y\":5}]");
   zone(m,"ZONE_EMPTY","[{\"x\":6,\"y\":6},{\"x\":9,\"y\":6},{\"x\":9,\"y\":9},{\"x\":6,\"y\":9}]");
   // Patrol order is the order assigned to the Zone: neither endpointId nor the polygon counts.
   endpoint(m,"EP_B","2.0","2.0","0.5","ACTIVE",zoneA,2);
   endpoint(m,"EP_OUTSIDE","7.5","2.0","0","ACTIVE",null,null);
   endpoint(m,"EP_A","1.0","4.0","4.0","ACTIVE",zoneA,1);
   endpoint(m,"EP_OFF","3.0","3.0","0","INACTIVE",zoneA,3);
   endpoint(m,"EP_FAR","15.0","15.0","0","ACTIVE",zoneA,4);
   endpoint(m,"EP_IN_EMPTY","7.0","7.0","0","ACTIVE",null,null);
   var r=new Robot();r.setHouse(h);r.setStatus("OFFLINE");r.setSerialNumber(UUID.randomUUID().toString());houses.findById(house).ifPresent(x->{x.setActiveMapId(m.getMapId());houses.saveAndFlush(x);});robot=robots.saveAndFlush(r).getRobotId();
  });
  settings.setEnabled(true);settings.setRobotDatabaseId(robot);settings.setNavigationEnabled(true);
  when(wire.ready()).thenReturn(true);
  configureStorage();
 }
 void configureStorage() throws Exception {
  stagedObjects.clear();publishedObjects.clear();
  when(storage.stage(anyString(),any(),anyLong())).thenAnswer(call->{
   String token=call.getArgument(0);byte[] bytes=((java.io.InputStream)call.getArgument(1)).readAllBytes();
   if(bytes.length!=(long)call.getArgument(2))throw new java.io.IOException("size mismatch");
   if(stagedObjects.putIfAbsent(token,bytes)!=null)throw new java.nio.file.FileAlreadyExistsException(token);
   return new MediaStorage.StagedObject(token,bytes.length,hash(bytes));
  });
  when(storage.inspectStaging(anyString())).thenAnswer(call->{String token=call.getArgument(0);byte[] bytes=stagedObjects.get(token);
   if(bytes==null)throw new java.nio.file.NoSuchFileException(token);
   return new MediaStorage.StagedObject(token,bytes.length,hash(bytes));});
  when(storage.publish(anyString(),anyString(),any())).thenAnswer(call->{
   String key=call.getArgument(0),type=call.getArgument(1);MediaStorage.StagedObject staged=call.getArgument(2);
   byte[] bytes=stagedObjects.get(staged.token());if(bytes==null)throw new java.nio.file.NoSuchFileException(staged.token());
   if(bytes.length!=staged.size() || !hash(bytes).equals(staged.sha256()))throw new java.io.IOException("staging changed");
   byte[] existing=publishedObjects.putIfAbsent(key,bytes);
   if(existing!=null && !Arrays.equals(existing,bytes))throw new java.nio.file.FileAlreadyExistsException(key);
   return new MediaStorage.StoredObject(key,type,bytes.length,hash(bytes));});
  when(storage.inspect(anyString(),anyString())).thenAnswer(call->{String key=call.getArgument(0),type=call.getArgument(1);byte[] bytes=publishedObjects.get(key);
   if(bytes==null)throw new java.nio.file.NoSuchFileException(key);return new MediaStorage.StoredObject(key,type,bytes.length,hash(bytes));});
  when(storage.inspectForDelete(anyString(),anyString())).thenAnswer(call->{String key=call.getArgument(0),type=call.getArgument(1);byte[] bytes=publishedObjects.get(key);
   if(bytes==null)throw new java.nio.file.NoSuchFileException(key);
   return new MediaStorage.DeleteEvidence(new MediaStorage.StoredObject(key,type,bytes.length,hash(bytes)),0,0,"test");});
  when(storage.exists(anyString())).thenAnswer(call->publishedObjects.containsKey((String)call.getArgument(0)));
  when(storage.open(anyString())).thenAnswer(call->{String key=call.getArgument(0);byte[] bytes=publishedObjects.get(key);
   if(bytes==null)throw new java.nio.file.NoSuchFileException(key);return new java.io.ByteArrayInputStream(bytes);});
  doAnswer(call->{stagedObjects.remove((String)call.getArgument(0));return null;}).when(storage).cleanup(anyString());
  doAnswer(call->{publishedObjects.remove((String)call.getArgument(0));return null;}).when(storage).delete(anyString());
 }
 private static String hash(byte[] bytes) throws Exception {return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes));}
 @AfterEach void disable(){settings.setEnabled(false);settings.setNavigationEnabled(false);}

 Zone zone(RobotMap m,String key,String polygon){
  var z=new Zone();z.setMap(m);z.setZoneKey(key);z.setZoneName(key);z.setZoneType("SPEED");z.setFrameId("map");z.setStatus("ACTIVE");z.setWallFollowingEnabled(false);z.setBoundaryData(polygon);return zones.saveAndFlush(z);
 }
 void endpoint(RobotMap m,String key,String x,String y,String yaw,String status,Zone zone,Integer sequence){
  var e=new Endpoint();e.setMap(m);e.setEndpointKey(key);e.setEndpointName(key);e.setEndpointType("WAYPOINT");e.setFrameId("map");e.setStatus(status);
  e.setPositionX(new BigDecimal(x));e.setPositionY(new BigDecimal(y));e.setOrientation(new BigDecimal(yaw));
  if(zone!=null){e.setZoneId(zone.getZoneId());e.setZoneSequenceNo(sequence);}
  endpoints.saveAndFlush(e);
 }

 record Spec(String name,String type,String action,Map<String,Object> config,int timeout){}
 static Spec patrol(Map<String,Object> config){return new Spec("Tuần tra Zone A","NAVIGATE","PATROL_ZONE",config,30);}
 static Spec patrol(){return patrol(Map.of("schemaVersion",1,"zoneKey","ZONE_A","maxSpeed",0.5,"sensors",List.of("SMOKE","TEMPERATURE")));}
 static Spec personCheck(){return new Spec("Có người?","CONDITION","CHECK_IF",Map.of("schemaVersion",1,"leftOperand","person_detected","operator","EQ","rightOperand",true,"onTrue","CONTINUE","onFalse","END"),120);}
 static Spec alert(){return new Spec("Báo có người","NOTIFY","PUSH_ALERT",Map.of("schemaVersion",1,"alertType","PERSON_IN_ZONE","severity","HIGH","message","Có người trong Zone A.","recipientScope","HOUSE_MEMBERS"),120);}

 Long mission(Spec... specs){
  var workflowId=new TransactionTemplate(manager).execute(tx->{
   var w=new Workflow();w.setHouse(houses.findById(house).orElseThrow());w.setWorkflowKey(UUID.randomUUID());w.setVersionNo(1);w.setWorkflowName("Patrol");w.setWorkflowType("PATROL");w.setStatus(WorkflowStatus.ACTIVE);w.setTemplate(false);w.setVariableContract(Map.of());w=workflows.saveAndFlush(w);
   var t=new WorkflowTask();t.setWorkflow(w);t.setSequenceNo(1);t.setTaskName("Task 1");t.setStatus(DefinitionStatus.ENABLED);t.setRequired(true);t=tasks.saveAndFlush(t);
   int seq=1;for(var s:specs){
    var d=new TaskStep();d.setWorkflowTask(t);d.setSequenceNo(seq++);d.setStepName(s.name());d.setStepType(s.type());d.setAction(s.action());d.setStatus(DefinitionStatus.ENABLED);
    d.setStaticConfig(new LinkedHashMap<>(s.config()));d.setInputContract(Map.of());d.setOutputMapping(Map.of());d.setTimeoutSeconds(s.timeout());d.setRetryCount(0);definitions.saveAndFlush(d);
   }
   return w.getWorkflowId();
  });
  return service.create(owner,house,new MissionDtos.Create(robot,"Patrol","MANUAL",null,null,workflowId)).id();
 }
 Long started(Spec... specs){var id=mission(specs);execution.start(owner,id);return id;}
 GatewayCommand command(Long id){return commands.forMission(id).getFirst();}
 /** The COMMAND body exactly as the WORKFLOW message carries it. */
 JsonNode body(Long id){var p=mqtt.prepare(id);assertThat(p).isNotNull();return json.readTree(p.payload()).path("commands").get(0);}
 Long stepId(GatewayCommand c){return new TransactionTemplate(manager).execute(tx->commands.findById(c.getCommandId()).orElseThrow().getMissionStep().getMissionStepId());}
 long[] ids(JsonNode input){var w=input.path("waypoints");var r=new long[w.size()];for(int i=0;i<r.length;i++)r[i]=w.get(i).path("media_id").asLong();return r;}
 void upload(long mediaId) throws Exception {
  mvc.perform(multipart("/api/gateway/robots/{robotId}/media/{mediaId}/upload",robot,mediaId)
    .file(new MockMultipartFile("file","patrol.jpg","image/jpeg",new byte[]{1,2,3})).header("X-Robot-Gateway-Key","patrol-test-key")).andExpect(status().isOk());
 }
 ObjectNode stop(Integer smoke,Double temperature,Integer persons,Long mediaId){
  var s=json.createObjectNode();
  if(smoke==null)s.putNull("smoke");else s.put("smoke",smoke);
  if(temperature==null)s.putNull("temperature");else s.put("temperature",temperature);
  s.putNull("humidity").putNull("air_quality_raw");
  if(persons==null)s.putNull("person_count");else s.put("person_count",persons);
  if(mediaId==null)s.putNull("media_id");else s.put("media_id",mediaId);
  return s;
 }
 ObjectNode output(boolean detected,ObjectNode... stops){
  var out=json.createObjectNode().put("action","PATROL_ZONE").put("person_detected",detected);
  var list=out.putArray("stops");for(var s:stops)list.add(s);
  return out;
 }
 ObjectNode result(Long id,GatewayCommand c,JsonNode output,String error){
  var n=json.createObjectNode().put("schemaVersion",2).put("type","STEP_RESULT").put("robotId","hsmibot").put("commandId",c.getCommandId())
   .put("missionId",id).put("missionStepId",stepId(c)).put("status",output!=null?"SUCCEEDED":"FAILED");
  if(output!=null){n.set("output",output);n.putNull("error");}else{n.putNull("output");n.put("error",error);}
  return n;
 }
 String receive(ObjectNode n){return mqtt.receive(contract.parse(n.toString().getBytes(),"STEP_RESULT"));}
 String missionStatus(Long id){return service.get(owner,id).status();}
 String uploadStatus(long mediaId){return new TransactionTemplate(manager).execute(tx->media.findById(mediaId).orElseThrow().getUploadStatus());}
 MissionExecutionService.StepDetail step(Long id,String name){
  return execution.detail(owner,id).steps().stream().filter(s->name.equals(json.readTree(s.inputData()).path("name").asText())).findFirst().orElseThrow();
 }
 void refused(Long id,String code){
  assertThatThrownBy(()->execution.start(owner,id)).isInstanceOfSatisfying(ApiException.class,e->assertThat(e.code()).isEqualTo(code));
  execution.cancel(owner,id,null);
 }

 @Test void theCommandCarriesTheZoneEndpointsInOrderAndADwellPerStop(){
  long mediaBefore=media.count();
  var id=started(patrol());var c=command(id);var body=body(id);
  assertThat(body.path("stepType").asText()).isEqualTo("NAVIGATE");assertThat(body.path("action").asText()).isEqualTo("PATROL_ZONE");
  var in=body.path("input");var w=in.path("waypoints");
  assertThat(w).as("EP_A, EP_B, EP_FAR in assigned order; unassigned and INACTIVE Endpoints are left out").hasSize(3);
  assertThat(w.get(0).path("x").asDouble()).isEqualTo(1.0);assertThat(w.get(0).path("yaw").asDouble()).isCloseTo(4.0-2*Math.PI,within(1e-9));
  assertThat(List.of(w.get(1).path("x").asDouble(),w.get(1).path("y").asDouble())).containsExactly(2.0,2.0);assertThat(w.get(1).path("yaw").asDouble()).isCloseTo(0.5,within(1e-9));
  assertThat(List.of(w.get(2).path("x").asDouble(),w.get(2).path("y").asDouble())).as("the Zone's shape plays no part").containsExactly(15.0,15.0);
  for(var point:w)assertThat(point.has("media_id")).as("no image is reserved for a stop").isFalse();
  assertThat(in.path("leg_timeout_seconds").asInt()).isEqualTo(30);assertThat(in.path("max_speed").asDouble()).isEqualTo(0.2);
  assertThat(in.path("frame_id").asText()).isEqualTo("map");
  assertThat(in.has("sensors")).as("a legacy sensors list is ignored").isFalse();assertThat(in.has("person")).isFalse();
  assertThat(in.path("dwell_seconds").asInt()).as("default dwell").isEqualTo(5);
  assertThat(in.path("return_to_start").asBoolean(true)).as("the next zone follows directly").isFalse();
  assertThat(in.path("speed_zones")).as("the patrol groups are SPEED Zones (a KEEP_OUT Zone refuses its Endpoints)").hasSize(2);
  assertThat(media.count()).isEqualTo(mediaBefore);
  new TransactionTemplate(manager).executeWithoutResult(tx->{
   var gc=commands.findById(c.getCommandId()).orElseThrow();
   assertThat(Duration.between(gc.getCreatedAt(),gc.getExpiresAt()).toSeconds()).as("3 legs (no way back unless returnToStart) + 3 dwells + transit").isEqualTo(3*30+3*5+15+com.hsmibot.mission.execution.MissionExecutionService.DELIVERY_SLACK_SECONDS);
  });
 }

 @Test void firePauseSelectsSafePointAndResumeAcceptsTheFinalResult(){
  var id=started(patrol(),patrol());var c=command(id);body(id);
  firePause.onFireAlert(robot,house,42L);
  String session=new TransactionTemplate(manager).execute(tx->{
   var m=execution.lock(id);
   var e=json.readTree(m.getContextJson()).path("emergency");
   assertThat(e.path("boundCommandId").asLong()).isEqualTo(c.getCommandId());
   return e.path("sessionId").asText();
  });
  var paused=json.createObjectNode().put("action","EMERGENCY_PAUSED").put("sessionId",session).put("alertId",42);
  paused.putObject("checkpoint").put("legIndex",1).put("completedStops",1).put("waypointCount",3).put("phase","NAVIGATING");
  clearInvocations(wire);
  var pauseResult=result(id,c,paused,null);
  assertThat(receive(pauseResult)).contains("ACCEPTED");
  assertThat(missionStatus(id)).isEqualTo("PAUSED");
  assertThat(receive(pauseResult)).contains("ACCEPTED");
  verify(wire,times(1)).publish(eq(settings.operations()),contains("EMERGENCY_SELECT_SAFE"),anyLong());
  assertThat(commands.findById(c.getCommandId()).orElseThrow().getStatus()).isEqualTo("RECEIVED");
  // Waiting at the safe point must not expire the saved workflow in the sender loop.
  new TransactionTemplate(manager).executeWithoutResult(tx->{
   for(var gc:commands.forMission(id))gc.setExpiresAt(LocalDateTime.now(ZoneOffset.UTC).minusSeconds(1));
  });
  assertThat(mqtt.prepare(id)).isNull();
  assertThat(missionStatus(id)).isEqualTo("PAUSED");
  var selected=json.createObjectNode().put("operation","EMERGENCY_SELECT_SAFE").put("status","SAFE_SELECTED");
  selected.putObject("detail").put("sessionId",session).put("missionId",id).put("status","SAFE_SELECTED").put("selectedSafeEndpointId",99);
  emergencyAcks.acceptAck(selected);
  verify(wire).publish(eq(settings.operations()),contains("EMERGENCY_RETREAT"),anyLong());
  var atSafe=json.createObjectNode().put("operation","EMERGENCY_RETREAT").put("status","RETREAT_SUCCEEDED");
  atSafe.putObject("detail").put("sessionId",session).put("missionId",id).put("status","RETREAT_SUCCEEDED").put("selectedSafeEndpointId",99);
  emergencyAcks.acceptAck(atSafe);
  new TransactionTemplate(manager).executeWithoutResult(tx->assertThat(json.readTree(execution.lock(id).getContextJson()).path("emergency").path("phase").asText()).isEqualTo("AT_SAFE_WAITING"));
  var wrongSession=paused.deepCopy().put("sessionId","wrong-session");
  assertThatThrownBy(()->receive(result(id,c,wrongSession,null))).isInstanceOf(ApiException.class);
  var resumed=json.createObjectNode().put("action","MISSION_RESUMED").put("sessionId",session);
  var resumeResult=result(id,c,resumed,null);
  assertThat(receive(resumeResult)).contains("ACCEPTED");
  assertThat(receive(resumeResult)).contains("ACCEPTED");
  assertThat(missionStatus(id)).isEqualTo("RUNNING");
  var empty=stop(null,null,null,null);
  var finalResult=result(id,c,output(false,empty,empty.deepCopy(),empty.deepCopy()),null);
  assertThat(receive(finalResult)).contains("ACCEPTED");
  assertThat(receive(finalResult)).contains("ACCEPTED");
  assertThat(missionStatus(id)).isEqualTo("RUNNING");
  assertThat(commands.findById(c.getCommandId()).orElseThrow().getStatus()).isEqualTo("ACKED");
 }

 @Test void aDwellOnlyResultCompletesTheStep(){
  var id=started(patrol());var c=command(id);body(id);
  var empty=stop(null,null,null,null);
  assertThat(receive(result(id,c,output(false,empty,empty.deepCopy(),empty.deepCopy()),null))).contains("ACCEPTED");
  assertThat(step(id,"Tuần tra Zone A").status()).isEqualTo("COMPLETED");
  assertThat(missionStatus(id)).isEqualTo("COMPLETED");
 }

 @Test void aPatrolResultMustMatchItsCommand(){
  var id=started(patrol());var c=command(id);body(id);
  var bad=List.of(
   output(true,stop(1,null,1,null),stop(1,null,0,null)),                                       // one stop per waypoint
   output(false,stop(1,null,0,null),stop(1,null,1,null),stop(1,null,0,null)),                  // person_detected must match the stops
   output(true,stop(1,null,0,null),stop(1,null,1,999L),stop(1,null,0,null)),                   // no image was reserved
   output(false,stop(1,null,0,null),stop(1,null,0,null),stop(1,null,0,null)).put("extra",1),
   json.createObjectNode().put("action","MOVE_TO_POINT"));                                     // another action's output
  for(var out:bad)assertThatThrownBy(()->receive(result(id,c,out,null))).as(out.toString()).isInstanceOf(ApiException.class);
  assertThat(missionStatus(id)).isEqualTo("RUNNING");
  receive(result(id,c,output(false,stop(null,null,null,null),stop(null,null,null,null),stop(null,null,null,null)),null));
  assertThat(missionStatus(id)).isEqualTo("COMPLETED");
 }

 @Test void aFailedPatrolFailsTheMission(){
  var id=started(patrol());var c=command(id);body(id);
  receive(result(id,c,null,"NAV2_EXECUTION_FAILED"));
  assertThat(missionStatus(id)).isEqualTo("FAILED");
 }

 @Test void startRefusesUnusableZonesAndTheOldPatternConfig(){
  refused(mission(patrol(Map.of("schemaVersion",1,"zoneKey","ZONE_EMPTY"))),"PATROL_ZONE_NO_ENDPOINTS");
  refused(mission(patrol(Map.of("schemaVersion",1,"zoneKey","ZONE_MISSING"))),"WORKFLOW_ZONE_NOT_FOUND");
  refused(mission(patrol(Map.of("schemaVersion",1,"zoneKey","ZONE_A","pathPattern","ZIGZAG","coverageRequired",100))),"WORKFLOW_STATIC_CONFIG_INVALID");
  refused(mission(patrol(Map.of("schemaVersion",1,"zoneKey","ZONE_A","sensors",List.of("SMOKE","SMOKE")))),"WORKFLOW_STATIC_CONFIG_INVALID");
  refused(mission(new Spec("Chặng quá dài","NAVIGATE","PATROL_ZONE",Map.of("schemaVersion",1,"zoneKey","ZONE_A"),121)),"WORKFLOW_STATIC_CONFIG_INVALID");
  refused(mission(patrol(Map.of("schemaVersion",1,"zoneKey","ZONE_A","dwellSeconds",31))),"WORKFLOW_STATIC_CONFIG_INVALID");
  refused(mission(patrol(Map.of("schemaVersion",1,"zoneKey","ZONE_A","dwellSeconds",0))),"WORKFLOW_STATIC_CONFIG_INVALID");
 }

 @Test void dwellSecondsIsHowLongTheRobotStandsAtEachStop(){
  var id=started(patrol(Map.of("schemaVersion",1,"zoneKey","ZONE_A","dwellSeconds",12)));var c=command(id);
  assertThat(body(id).path("input").path("dwell_seconds").asInt()).isEqualTo(12);
  new TransactionTemplate(manager).executeWithoutResult(tx->{
   var gc=commands.findById(c.getCommandId()).orElseThrow();
   assertThat(Duration.between(gc.getCreatedAt(),gc.getExpiresAt()).toSeconds()).isEqualTo(3*30+3*12+15+com.hsmibot.mission.execution.MissionExecutionService.DELIVERY_SLACK_SECONDS);
  });
 }

 @Test void everyWorkflowMessageStaysUnderTheBrokerLimit(){
  new TransactionTemplate(manager).executeWithoutResult(tx->{
   var m=maps.findById(map).orElseThrow();
   var big=zone(m,"ZONE_BIG","[{\"x\":10,\"y\":10},{\"x\":19,\"y\":10},{\"x\":19,\"y\":19},{\"x\":10,\"y\":19}]");
   for(int i=0;i<16;i++)endpoint(m,"EP_BIG_"+i,"1"+(i%8)+".123456789","1"+(i/8)+".987654321","-3.1","ACTIVE",big,i+1);
  });
  // Whole-house patrol: several PATROL_ZONE steps are far above 4096 bytes together.
  var id=started(patrol(Map.of("schemaVersion",1,"zoneKey","ZONE_BIG")),patrol(),patrol(),patrol());
  var p=mqtt.prepare(id);assertThat(p).isNotNull();
  var message=json.readTree(p.payload());
  assertThat(p.payload().getBytes(java.nio.charset.StandardCharsets.UTF_8).length).isLessThanOrEqualTo(4096);
  int batch=message.path("commands").size();
  assertThat(batch).as("the steps that do not fit follow once these have reported").isBetween(1,4);
  assertThat(commands.forMission(id)).hasSize(batch);
 }

 @Test void theLargestZoneStillFitsTheMqttEnvelope(){
  new TransactionTemplate(manager).executeWithoutResult(tx->{
   var m=maps.findById(map).orElseThrow();
   var big=zone(m,"ZONE_BIG","[{\"x\":10,\"y\":10},{\"x\":19,\"y\":10},{\"x\":19,\"y\":19},{\"x\":10,\"y\":19}]");
   for(int i=0;i<16;i++)endpoint(m,"EP_BIG_"+i,"1"+(i%8)+".123456789","1"+(i/8)+".987654321","-3.1","ACTIVE",big,i+1);
  });
  var id=started(patrol(Map.of("schemaVersion",1,"zoneKey","ZONE_BIG")));var c=command(id);var body=body(id);
  assertThat(body.toString().getBytes().length).isLessThanOrEqualTo(4096);
  assertThat(body.path("input").path("waypoints")).hasSize(16);
  var stops=new ObjectNode[16];
  for(int i=0;i<16;i++){stops[i]=stop(65535,-12.34,1000,null).put("humidity",100.0).put("air_quality_raw",65535);}
  var full=result(id,c,output(true,stops),null);
  assertThat(full.toString().getBytes().length).as("worst-case 16-stop result").isLessThanOrEqualTo(4096);
  assertThat(receive(full)).contains("ACCEPTED");
  new TransactionTemplate(manager).executeWithoutResult(tx->endpoint(maps.findById(map).orElseThrow(),"EP_BIG_16","15.5","15.5","0","ACTIVE",
   zones.findByMapMapIdAndZoneKey(map,"ZONE_BIG").orElseThrow(),17));
  refused(mission(patrol(Map.of("schemaVersion",1,"zoneKey","ZONE_BIG"))),"PATROL_ZONE_TOO_MANY_ENDPOINTS");
 }
}
