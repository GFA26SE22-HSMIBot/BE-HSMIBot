package com.hsmibot.mapping;

import com.hsmibot.account.entity.*;
import com.hsmibot.account.repository.AccountRepository;
import com.hsmibot.common.api.ApiException;
import com.hsmibot.house.entity.*;
import com.hsmibot.house.repository.*;
import com.hsmibot.mapping.dto.MappingDtos.*;
import com.hsmibot.mapping.entity.*;
import com.hsmibot.mapping.repository.*;
import com.hsmibot.mapping.service.ActiveMaps;
import com.hsmibot.mapping.service.MappingService;
import com.hsmibot.mission.api.MissionDtos;
import com.hsmibot.mission.execution.MissionExecutionService;
import com.hsmibot.mission.repository.MissionRepository;
import com.hsmibot.mission.service.MissionService;
import com.hsmibot.navigation.DirectGoalService;
import com.hsmibot.navigation.LocalizationService;
import com.hsmibot.navigation.NavigationDtos.DirectGoalRequest;
import com.hsmibot.navigation.NavigationDtos.InitialPoseRequest;
import com.hsmibot.robot.entity.Robot;
import com.hsmibot.robot.repository.RobotRepository;
import com.hsmibot.robot.service.TeleopService;
import com.hsmibot.workflow.dto.WorkflowDtos.*;
import com.hsmibot.workflow.entity.*;
import com.hsmibot.workflow.mqtt.*;
import com.hsmibot.workflow.repository.*;
import com.hsmibot.workflow.service.WorkflowService;
import org.junit.jupiter.api.*;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.function.BooleanSupplier;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Multi-Map per House acceptance (docs/integration/multi-map-v1.md) on H2 with an MQTT wire double: no broker, no Robot.
 * Map1 and Map2 of one House carry the same Zone/Endpoint keys; the House Active Map changes only on confirming telemetry.
 */
@SpringBootTest(properties={"app.robot.mqtt.enabled=false","app.schedule.enabled=false","app.auth.allow-account-header=false"})
@AutoConfigureMockMvc @ActiveProfiles("test")
@org.springframework.context.annotation.Import(MultiMapIntegrationTest.Clocks.class)
class MultiMapIntegrationTest {
 @org.springframework.boot.test.context.TestConfiguration static class Clocks{
  @org.springframework.context.annotation.Bean @org.springframework.context.annotation.Primary com.hsmibot.support.OffsetClock offsetClock(){return new com.hsmibot.support.OffsetClock();}
 }
 static final String SHA1="1".repeat(64),SHA2="2".repeat(64);
 @Autowired com.hsmibot.support.OffsetClock clock;
 @Autowired AccountRepository accounts; @Autowired HouseRepository houses; @Autowired HouseMemberRepository members;
 @Autowired RobotRepository robots; @Autowired MapRepository maps; @Autowired EndpointRepository endpoints; @Autowired ZoneRepository zones;
 @Autowired GroupRepository groups; @Autowired WorkflowRepository workflows; @Autowired WorkflowTaskRepository tasks; @Autowired TaskStepRepository definitions;
 @Autowired GatewayCommandRepository commands; @Autowired MissionRepository missionRows;
 @Autowired MappingService mapping; @Autowired WorkflowService workflowService; @Autowired MissionService missions; @Autowired MissionExecutionService execution;
 @Autowired MqttContract contract; @Autowired DirectGoalService goals; @Autowired LocalizationService localization; @Autowired MqttInbound inbound; @Autowired MqttSettings settings;
 @Autowired JsonMapper json; @Autowired MockMvc mvc; @Autowired PlatformTransactionManager manager; @Autowired JdbcTemplate jdbc;
 @MockitoBean MqttWire wire;
 @MockitoBean com.hsmibot.media.service.MediaUploadRecovery uploadRecovery;
 @MockitoBean com.hsmibot.mapping.service.MapStorage storage;
 @MockitoSpyBean TeleopService teleop;
 Long owner,member,house,robot,map1,map2,workflow1,workflow2;
 long sequence;

 Long account(String name){var a=new Account();a.setEmail(UUID.randomUUID()+"@example.com");a.setFullName(name);a.setStatus(AccountStatus.ACTIVE);a.setEmailVerifiedAt(Instant.now());return accounts.saveAndFlush(a).getAccountId();}
 void join(House h,Long accountId,MemberRole role){var m=new HouseMember();m.setHouse(h);m.setAccount(accounts.findById(accountId).orElseThrow());m.setRole(role);m.setStatus(MemberStatus.ACTIVE);m.setDisplayName(role.name());members.save(m);}
 RobotMap map(House h,String key,String sha,double endpointX){
  var m=new RobotMap();m.setHouse(h);m.setMapName(key);m.setStatus("READY");m.setRobotMapKey(key);m.setFrameId("map");m.setImageSha256(sha);
  m.setResolution(BigDecimal.ONE);m.setOriginX(BigDecimal.ZERO);m.setOriginY(BigDecimal.ZERO);m.setWidth(10);m.setHeight(10);m.setOriginYaw(BigDecimal.ZERO);
  m.setBundleKey(UUID.randomUUID().toString());maps.saveAndFlush(m);
  // Identical keys on both Maps: keys are issued per Map (EP_0001, ZONE_0001).
  var z=new Zone();z.setMap(m);z.setZoneKey("ZONE_0001");z.setZoneName("Zone "+key);z.setZoneType("SPEED");z.setFrameId("map");z.setStatus("ACTIVE");
  z.setBoundaryData("[{\"x\":7,\"y\":7},{\"x\":9,\"y\":7},{\"x\":9,\"y\":9},{\"x\":7,\"y\":9}]");zones.saveAndFlush(z);
  var e=new Endpoint();e.setMap(m);e.setEndpointKey("EP_0001");e.setEndpointName("Cửa "+key);e.setEndpointType("WAYPOINT");e.setFrameId("map");e.setStatus("ACTIVE");
  e.setPositionX(BigDecimal.valueOf(endpointX));e.setPositionY(new BigDecimal("2"));e.setOrientation(BigDecimal.ZERO);endpoints.saveAndFlush(e);
  var g=new EndpointGroup();g.setMap(m);g.setGroupName("Group "+key);g.setStatus("ACTIVE");groups.saveAndFlush(g);
  return m;
 }
 Long workflow(House h,RobotMap m){
  var w=new Workflow();w.setHouse(h);w.setWorkflowKey(UUID.randomUUID());w.setVersionNo(1);w.setWorkflowName("Go "+m.getRobotMapKey());w.setWorkflowType("PATROL");
  w.setStatus(WorkflowStatus.ACTIVE);w.setTemplate(false);w.setVariableContract(Map.of());w.setMap(m);workflows.saveAndFlush(w);
  var t=new WorkflowTask();t.setWorkflow(w);t.setSequenceNo(1);t.setTaskName("Move");t.setStatus(DefinitionStatus.ENABLED);t.setRequired(true);tasks.saveAndFlush(t);
  var s=new TaskStep();s.setWorkflowTask(t);s.setSequenceNo(1);s.setStepName("Move to door");s.setStepType("NAVIGATE");s.setAction("MOVE_TO_POINT");s.setStatus(DefinitionStatus.ENABLED);
  s.setStaticConfig(Map.of("schemaVersion",1,"endpointKey","EP_0001"));s.setInputContract(Map.of());s.setOutputMapping(Map.of());s.setTimeoutSeconds(30);s.setRetryCount(0);definitions.saveAndFlush(s);
  return w.getWorkflowId();
 }
 @BeforeEach void fixture(){
  new TransactionTemplate(manager).executeWithoutResult(tx->{
   owner=account("Owner");member=account("Member");
   var h=new House();h.setOwnerAccount(accounts.findById(owner).orElseThrow());h.setHouseName("Multi-map house");h.setStatus("ACTIVE");house=houses.saveAndFlush(h).getHouseId();
   join(h,owner,MemberRole.OWNER);join(h,member,MemberRole.MEMBER);
   var m1=map(h,"map_one",SHA1,1.0);var m2=map(h,"map_two",SHA2,3.0);map1=m1.getMapId();map2=m2.getMapId();
   h.setActiveMapId(map1);houses.saveAndFlush(h);
   var r=new Robot();r.setHouse(h);r.setStatus("OFFLINE");r.setSerialNumber(UUID.randomUUID().toString());robot=robots.saveAndFlush(r).getRobotId();
   workflow1=workflow(h,m1);workflow2=workflow(h,m2);
  });
  settings.setEnabled(true);settings.setRobotDatabaseId(robot);settings.setNavigationEnabled(true);settings.setTelemetryOnlineSeconds(5);
  sequence=0;clock.reset();
  when(wire.ready()).thenReturn(true);
  when(storage.read(anyString(),anyString())).thenReturn("offline fixture bytes".getBytes(StandardCharsets.UTF_8));
  when(storage.write(anyMap())).thenAnswer(i->UUID.randomUUID().toString());
 }
 @AfterEach void disable(){settings.setEnabled(false);settings.setNavigationEnabled(false);clock.reset();}

 ResultActions as(Long account,org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request) throws Exception{
  return mvc.perform(request.with(jwt().jwt(j->j.subject(account.toString()))));
 }
 JsonNode data(ResultActions r) throws Exception{return json.readTree(r.andReturn().getResponse().getContentAsString()).path("data");}
 String maps(){return "/api/houses/"+house+"/maps";}
 static String code(Throwable e){return ((ApiException)e).code();}
 String telemetryJson(String mode){
  return "{\"schemaVersion\":2,\"type\":\"TELEMETRY\",\"robotId\":\"hsmibot\",\"bootId\":\""+"d".repeat(32)+"\",\"sequence\":"+(++sequence)
   +",\"sentAt\":\"2026-11-10T12:00:00Z\",\"pose\":null,\"batteryMillivolts\":7500,\"navigation\":null"+(mode==null?"":",\"mode\":"+mode)+"}";
 }
 void telemetry(String mode){inbound.accept(settings.telemetry(),telemetryJson(mode).getBytes(),false,0,wire);}
 static String mode(String mode,String state,String active,String sha,String requestId,String result){
  return "{\"mode\":\""+mode+"\",\"state\":\""+state+"\",\"activeMap\":\""+active+"\",\"activeMapSha256\":"+(sha==null?"null":"\""+sha+"\"")
   +",\"previousMap\":null,\"maps\":[\"map_one\",\"map_two\"],\"lastRequestId\":"+(requestId==null?"null":"\""+requestId+"\"")
   +",\"lastResult\":"+(result==null?"null":"\""+result+"\"")+",\"ageMs\":100}";
 }
 void runningOn(String key,String sha){telemetry(mode("NAVIGATION","ACTIVE",key,sha,null,"MODE_ACTIVE"));}
 JsonNode lastOperation(){var sent=ArgumentCaptor.forClass(String.class);verify(wire,atLeastOnce()).publish(eq(settings.operations()),sent.capture(),eq(10L));return json.readTree(sent.getValue());}
 Long active(){return houses.findById(house).orElseThrow().getActiveMapId();}
 Long previous(){return houses.findById(house).orElseThrow().getPreviousActiveMapId();}
 static void await(BooleanSupplier condition){
  long end=System.nanoTime()+Duration.ofSeconds(5).toNanos();
  while(!condition.getAsBoolean()){if(System.nanoTime()>end)fail("condition not reached");try{Thread.sleep(20);}catch(InterruptedException e){Thread.currentThread().interrupt();}}
 }
 /** POST activate, then the Robot confirms through telemetry; returns the requestId. */
 String activateAndConfirm(Long target,String key,String sha) throws Exception{
  String id=data(as(owner,post(maps()+"/"+target+"/activate")).andExpect(status().isAccepted())).path("pending").path("requestId").asText();
  telemetry(mode("NAVIGATION","ACTIVE",key,sha,id,"MAP_APPLIED"));
  await(()->target.equals(active()));
  return id;
 }
 long count(String table,Long mapId){return jdbc.queryForObject("select count(*) from "+table+" where map_id=?",Long.class,mapId);}
 Long queued(Long workflowId){return missions.create(owner,house,new MissionDtos.Create(robot,"Nav","MANUAL",null,null,workflowId)).id();}

 /** A: one House, two independent Maps; listing, active and the legacy discovery. */
 @Test void houseHoldsIndependentMapsAndImportAddsWithoutActivating() throws Exception{
  var list=data(as(member,get(maps())).andExpect(status().isOk()));
  assertThat(list.size()).isEqualTo(2);
  assertThat(list.get(0).propertyNames()).containsExactlyInAnyOrder("mapId","houseId","mapName","robotMapKey","frameId","status","resolution","originX","originY",
   "originYaw","width","height","imageUrl","imageSha256","active","previousActive","zoneCount","endpointCount","groupCount");
  assertThat(list.get(0).path("mapId").asLong()).isEqualTo(map1);assertThat(list.get(0).path("active").asBoolean()).isTrue();
  assertThat(list.get(1).path("mapId").asLong()).isEqualTo(map2);assertThat(list.get(1).path("active").asBoolean()).isFalse();
  for(var m:list){assertThat(m.path("zoneCount").asLong()).isEqualTo(1);assertThat(m.path("endpointCount").asLong()).isEqualTo(1);assertThat(m.path("groupCount").asLong()).isEqualTo(1);}
  assertThat(list.get(1).path("imageSha256").asText()).isEqualTo(SHA2);
  as(member,get(maps()+"/active")).andExpect(status().isOk()).andExpect(jsonPath("$.data.mapId").value(map1)).andExpect(jsonPath("$.data.active").value(true));
  as(member,get("/api/houses/"+house+"/map")).andExpect(status().isOk()).andExpect(jsonPath("$.data.mapId").value(map1));
  as(account("Stranger"),get(maps())).andExpect(status().isForbidden());

  var pgm=("P2\n10 10\n255\n"+"254 ".repeat(100)).getBytes(StandardCharsets.US_ASCII);
  var third=mapping.importMap(owner,house,"Tầng 3",pgm,"image: map.pgm\nresolution: 1.0\norigin: [0,0,0]\nnegate: 0\noccupied_thresh: 0.65\nfree_thresh: 0.196\n".getBytes(),
   "map_id: map_three\nendpoints: {}\n".getBytes(),"map_id: map_three\nzones: {}\n".getBytes());
  assertThat(third.imageSha256()).isEqualTo(ActiveMaps.sha256(pgm));
  assertThat(active()).as("import never activates").isEqualTo(map1);
  assertThat(maps.findByHouseHouseIdOrderByMapId(house)).hasSize(3);
  assertThatThrownBy(()->mapping.importMap(owner,house,"Trùng",pgm,"image: map.pgm\nresolution: 1.0\norigin: [0,0,0]\nnegate: 0\noccupied_thresh: 0.65\nfree_thresh: 0.196\n".getBytes(),
   "map_id: map_one\nendpoints: {}\n".getBytes(),"map_id: map_one\nzones: {}\n".getBytes())).satisfies(e->assertThat(code(e)).isEqualTo("MAP_KEY_EXISTS"));

  new TransactionTemplate(manager).executeWithoutResult(tx->houses.findById(house).orElseThrow().setActiveMapId(null));
  as(member,get(maps()+"/active")).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("ACTIVE_MAP_NOT_SET"));
  as(member,get("/api/houses/"+house+"/map")).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("ACTIVE_MAP_NOT_SET"));
  assertThatThrownBy(()->goals.create(owner,house,robot,new DirectGoalRequest(map1,1.0,1.0,0.0,null,null),null)).satisfies(e->assertThat(code(e)).isEqualTo("ACTIVE_MAP_NOT_SET"));
 }

 /** A House without a Robot can still choose its Active Map; no OPERATION is sent. */
 @Test void houseWithoutRobotActivatesDirectly() throws Exception{
  new TransactionTemplate(manager).executeWithoutResult(tx->robots.deleteById(robot));
  var view=data(as(owner,post(maps()+"/"+map2+"/activate")).andExpect(status().isOk()));
  assertThat(view.path("activeMapId").asLong()).isEqualTo(map2);assertThat(view.path("previousActiveMapId").asLong()).isEqualTo(map1);
  assertThat(view.path("pending").isNull()).isTrue();
  assertThat(active()).isEqualTo(map2);
  verify(wire,never()).publish(eq(settings.operations()),anyString(),anyLong());
  as(member,post(maps()+"/"+map1+"/activate")).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("HOUSE_OWNER_REQUIRED"));
  as(owner,post(maps()+"/rollback")).andExpect(status().isOk());
  assertThat(active()).isEqualTo(map1);assertThat(previous()).isEqualTo(map2);
 }

 /** B: the same keys on two Maps never mix; a Group only takes its own Map's Endpoints; workflows resolve keys on their own Map. */
 @Test void sameKeysOnTwoMapsStayScopedToTheirMap() throws Exception{
  var e1=mapping.endpoints(owner,map1);var e2=mapping.endpoints(owner,map2);
  assertThat(e1).singleElement().satisfies(e->{assertThat(e.endpointKey()).isEqualTo("EP_0001");assertThat(e.x()).isEqualByComparingTo("1");});
  assertThat(e2).singleElement().satisfies(e->{assertThat(e.endpointKey()).isEqualTo("EP_0001");assertThat(e.x()).isEqualByComparingTo("3");});
  assertThat(mapping.zones(owner,map1)).extracting(ZoneView::zoneKey).containsExactly("ZONE_0001");
  assertThat(mapping.zones(owner,map2)).extracting(ZoneView::name).containsExactly("Zone map_two");
  var g1=mapping.groups(owner,map1).getFirst();
  assertThatThrownBy(()->mapping.groupMembers(owner,map1,g1.groupId(),new GroupMembers(List.of(e2.getFirst().endpointId())))).satisfies(e->assertThat(code(e)).isEqualTo("ENDPOINT_NOT_FOUND"));
  assertThatThrownBy(()->mapping.endpoint(owner,map1,e2.getFirst().endpointId())).satisfies(e->assertThat(code(e)).isEqualTo("ENDPOINT_NOT_FOUND"));
  assertThat(mapping.groupMembers(owner,map1,g1.groupId(),new GroupMembers(List.of(e1.getFirst().endpointId()))).endpointIds()).containsExactly(e1.getFirst().endpointId());

  var step=new StepWrite("Đi","NAVIGATE","MOVE_TO_POINT",null,30,0,0,DefinitionStatus.ENABLED,Map.of("schemaVersion",1,"endpointKey","EP_0001"),Map.of(),Map.of());
  var task=new CompositeTaskWrite("Đi",null,null,true,DefinitionStatus.ENABLED,List.of(step));
  var onMap2=workflowService.createComposite(owner,house,new WorkflowCompositeWrite("Tầng 2",null,false,true,Map.of(),List.of(task),null,map2));
  assertThat(onMap2.mapId()).isEqualTo(map2);assertThat(onMap2.status()).isEqualTo(WorkflowStatus.ACTIVE);
  var defaulted=workflowService.createComposite(owner,house,new WorkflowCompositeWrite("Mặc định",null,false,false,Map.of(),List.of(task),null));
  assertThat(defaulted.mapId()).as("NAVIGATE workflow defaults to the Active Map").isEqualTo(map1);
  var plain=workflowService.create(owner,house,new WorkflowWrite("Không bước",null,false,Map.of()));
  assertThat(plain.mapId()).isNull();
  // Unique to Map1: invalid on a workflow bound to Map2 even though Map1 is the Active Map.
  new TransactionTemplate(manager).executeWithoutResult(tx->{var e=new Endpoint();e.setMap(maps.findById(map1).orElseThrow());e.setEndpointKey("EP_ONLY_ONE");e.setEndpointName("x");
   e.setEndpointType("WAYPOINT");e.setFrameId("map");e.setStatus("ACTIVE");e.setPositionX(BigDecimal.ONE);e.setPositionY(BigDecimal.ONE);e.setOrientation(BigDecimal.ZERO);endpoints.saveAndFlush(e);});
  var only=new StepWrite("Đi","NAVIGATE","MOVE_TO_POINT",null,30,0,0,DefinitionStatus.ENABLED,Map.of("schemaVersion",1,"endpointKey","EP_ONLY_ONE"),Map.of(),Map.of());
  var wrong=workflowService.createComposite(owner,house,new WorkflowCompositeWrite("Sai Map",null,false,false,Map.of(),
   List.of(new CompositeTaskWrite("Đi",null,null,true,DefinitionStatus.ENABLED,List.of(only))),null,map2));
  assertThat(workflowService.validate(owner,house,wrong.workflowId()).issues()).extracting(ValidationIssue::code).contains("WORKFLOW_ENDPOINT_NOT_FOUND");
  var version=workflowService.newVersion(owner,house,onMap2.workflowId());
  assertThat(version.mapId()).as("a new version keeps its Map").isEqualTo(map2);
  Long foreign=new TransactionTemplate(manager).execute(tx->{var h=new House();h.setOwnerAccount(accounts.findById(owner).orElseThrow());h.setHouseName("Khác");h.setStatus("ACTIVE");houses.saveAndFlush(h);
   join(h,owner,MemberRole.OWNER);return map(h,"map_other",SHA1,1.0).getMapId();});
  assertThatThrownBy(()->workflowService.create(owner,house,new WorkflowWrite("Map nhà khác",null,false,Map.of(),foreign))).satisfies(e->assertThat(code(e)).isEqualTo("MAP_NOT_FOUND"));

  // Map1 is active: a Mission bound to Map1 drives to Map1's EP_0001 (x=1), never Map2's.
  runningOn("map_one",SHA1);
  var id=queued(workflow1);execution.start(owner,id);
  var payload=json.readTree(commands.forMission(id).getFirst().getPayload());
  assertThat(payload.path("x").asDouble()).isEqualTo(1.0);
  execution.cancel(owner,id,null);
 }

 /** C + D + E: Apply Map2 waits for the Robot; Map1 Missions/goals are then refused; rollback restores Map1; nothing is lost. */
 @Test void activationSwitchesOnlyOnConfirmationAndRollbackRestores() throws Exception{
  runningOn("map_one",SHA1);
  var view=data(as(owner,post(maps()+"/"+map2+"/activate")).andExpect(status().isAccepted()));
  assertThat(view.propertyNames()).containsExactlyInAnyOrder("activeMapId","previousActiveMapId","pending","robotActiveMap","robotActiveMapSha256","consistent");
  assertThat(view.path("pending").propertyNames()).containsExactlyInAnyOrder("mapId","requestId","status","code","sentAt");
  assertThat(view.path("activeMapId").asLong()).isEqualTo(map1);assertThat(view.path("pending").path("status").asText()).isEqualTo("PENDING");
  assertThat(view.path("pending").path("mapId").asLong()).isEqualTo(map2);assertThat(view.path("consistent").asBoolean()).isTrue();
  String id=view.path("pending").path("requestId").asText();
  var n=lastOperation();
  assertThat(n.propertyNames()).containsExactlyInAnyOrder("schemaVersion","type","robotId","requestId","operation","sentAt","expiresAt","params");
  assertThat(n.path("operation").asText()).isEqualTo("APPLY_MAP");assertThat(n.path("requestId").asText()).isEqualTo(id);
  assertThat(n.path("params").propertyNames()).containsExactlyInAnyOrder("name","imageSha256");
  assertThat(n.path("params").path("name").asText()).isEqualTo("map_two");assertThat(n.path("params").path("imageSha256").asText()).isEqualTo(SHA2);
  verify(wire,never()).publish(eq(settings.commands()),anyString(),anyLong());

  // Not yet: an unrelated sample, then a sample for the request without a final result.
  runningOn("map_one",SHA1);
  telemetry(mode("NAVIGATION","SWITCHING","map_one",SHA1,id,null));
  Thread.sleep(200);
  assertThat(active()).isEqualTo(map1);
  as(member,get(maps()+"/active")).andExpect(jsonPath("$.data.mapId").value(map1));
  as(member,get(maps()+"/activation")).andExpect(status().isOk()).andExpect(jsonPath("$.data.pending.status").value("PENDING"));

  telemetry(mode("NAVIGATION","ACTIVE","map_two",SHA2,id,"MAP_APPLIED"));
  await(()->map2.equals(active()));
  assertThat(previous()).isEqualTo(map1);
  telemetry(mode("NAVIGATION","ACTIVE","map_two",SHA2,id,"MAP_APPLIED")); // duplicate confirmation
  Thread.sleep(200);
  assertThat(active()).isEqualTo(map2);assertThat(previous()).isEqualTo(map1);
  var after=data(as(member,get(maps()+"/activation")));
  assertThat(after.path("activeMapId").asLong()).isEqualTo(map2);assertThat(after.path("pending").path("status").asText()).isEqualTo("CONFIRMED");
  assertThat(after.path("pending").path("code").asText()).isEqualTo("MAP_APPLIED");
  assertThat(after.path("robotActiveMap").asText()).isEqualTo("map_two");assertThat(after.path("robotActiveMapSha256").asText()).isEqualTo(SHA2);
  assertThat(after.path("consistent").asBoolean()).isTrue();
  for(var t:List.of("zone","endpoint","endpoint_group"))assertThat(count(t,map1)).as("Map1 "+t+" intact").isEqualTo(1);

  // Map1-bound Mission: refused before any WORKFLOW is prepared or sent.
  var bound=queued(workflow1);
  assertThatThrownBy(()->execution.start(owner,bound)).satisfies(e->assertThat(code(e)).isEqualTo("WORKFLOW_MAP_NOT_ACTIVE"));
  assertThat(commands.forMission(bound)).isEmpty();assertThat(missionRows.findById(bound).orElseThrow().getStatus()).isEqualTo("QUEUED");
  verify(wire,never()).publish(eq(settings.commands()),anyString(),anyLong());
  execution.cancel(owner,bound,null);
  assertThatThrownBy(()->goals.create(owner,house,robot,new DirectGoalRequest(map1,1.0,1.0,0.0,null,null),null)).satisfies(e->assertThat(code(e)).isEqualTo("MAP_MISMATCH"));
  assertThatThrownBy(()->localization.initialPose(owner,house,robot,new InitialPoseRequest(map1,1.0,1.0,0.0,false))).satisfies(e->assertThat(code(e)).isEqualTo("MAP_MISMATCH"));
  // Robot reports another map than the Active Map: refused everywhere it would move or localize.
  runningOn("map_one",SHA1);
  assertThatThrownBy(()->goals.create(owner,house,robot,new DirectGoalRequest(map2,1.0,1.0,0.0,null,null),null)).satisfies(e->assertThat(code(e)).isEqualTo("ROBOT_MAP_MISMATCH"));
  assertThatThrownBy(()->localization.initialPose(owner,house,robot,new InitialPoseRequest(map2,1.0,1.0,0.0,false))).satisfies(e->assertThat(code(e)).isEqualTo("ROBOT_MAP_MISMATCH"));
  var onMap2=queued(workflow2);
  assertThatThrownBy(()->execution.start(owner,onMap2)).satisfies(e->assertThat(code(e)).isEqualTo("ROBOT_MAP_MISMATCH"));
  telemetry(mode("NAVIGATION","ACTIVE","map_two","f".repeat(64),null,"MAP_APPLIED"));
  assertThatThrownBy(()->execution.start(owner,onMap2)).as("same name, other PGM hash").satisfies(e->assertThat(code(e)).isEqualTo("ROBOT_MAP_MISMATCH"));
  runningOn("map_two",SHA2);
  execution.start(owner,onMap2);
  assertThat(json.readTree(commands.forMission(onMap2).getFirst().getPayload()).path("x").asDouble()).as("Map2's EP_0001").isEqualTo(3.0);
  execution.cancel(owner,onMap2,null);
  assertThat(missionRows.findById(onMap2).orElseThrow().getStatus()).isEqualTo("CANCELLED");

  // D: rollback through the same APPLY_MAP path.
  var back=data(as(owner,post(maps()+"/rollback")).andExpect(status().isAccepted()));
  assertThat(back.path("pending").path("mapId").asLong()).isEqualTo(map1);
  assertThat(lastOperation().path("params").path("name").asText()).isEqualTo("map_one");assertThat(lastOperation().path("params").path("imageSha256").asText()).isEqualTo(SHA1);
  telemetry(mode("NAVIGATION","ACTIVE","map_one",SHA1,back.path("pending").path("requestId").asText(),"MAP_APPLIED"));
  await(()->map1.equals(active()));
  assertThat(previous()).isEqualTo(map2);
  for(var m:List.of(map1,map2))for(var t:List.of("zone","endpoint","endpoint_group"))assertThat(count(t,m)).isEqualTo(1);
  var resumed=queued(workflow1);execution.start(owner,resumed);
  assertThat(json.readTree(commands.forMission(resumed).getFirst().getPayload()).path("x").asDouble()).isEqualTo(1.0);
  execution.cancel(owner,resumed,null);

  // E: the Robot still belongs to the House and has no Map of its own.
  assertThat(jdbc.queryForObject("select house_id from robot where robot_id=?",Long.class,robot)).isEqualTo(house);
  boolean legacyColumn=jdbc.queryForObject("select count(*) from information_schema.columns where lower(table_name)='robot' and lower(column_name)='current_map_id'",Long.class)>0;
  if(legacyColumn)assertThat(jdbc.queryForObject("select current_map_id from robot where robot_id=?",Long.class,robot)).isNull();
  assertThat(maps.findByHouseHouseIdOrderByMapId(house)).extracting(RobotMap::getMapId).containsExactly(map1,map2);
 }

 /** F0: already-Active Map may re-APPLY when live telemetry shows Robot drift. */
 @Test void reApplyActiveMapWhenRobotReportsAnotherMap() throws Exception{
  runningOn("map_one",SHA1);
  as(owner,post(maps()+"/"+map1+"/activate")).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MAP_ALREADY_ACTIVE"));
  runningOn("map_two",SHA2);
  var resync=data(as(owner,post(maps()+"/"+map1+"/activate")).andExpect(status().isAccepted()));
  assertThat(resync.path("pending").path("mapId").asLong()).isEqualTo(map1);
  assertThat(lastOperation().path("params").path("name").asText()).isEqualTo("map_one");
  assertThat(lastOperation().path("params").path("imageSha256").asText()).isEqualTo(SHA1);
  telemetry(mode("NAVIGATION","ACTIVE","map_one",SHA1,resync.path("pending").path("requestId").asText(),"MAP_APPLIED"));
  await(()->"CONFIRMED".equals(activation().path("pending").path("status").asText()));
  assertThat(activation().path("consistent").asBoolean()).isTrue();
  assertThat(active()).isEqualTo(map1);
  runningOn("map_one",SHA1);
  as(owner,post(maps()+"/"+map1+"/activate")).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MAP_ALREADY_ACTIVE"));
 }

 /** F: every activation gate; failures and expiry keep the old Active Map. */
 @Test void activationGatesAndFailuresKeepTheActiveMap() throws Exception{
  runningOn("map_one",SHA1);
  String path=maps()+"/"+map2+"/activate";
  as(owner,post(maps()+"/"+map1+"/activate")).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MAP_ALREADY_ACTIVE"));
  as(owner,post(maps()+"/999999/activate")).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("MAP_NOT_FOUND"));
  as(owner,post(maps()+"/rollback")).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("NO_PREVIOUS_MAP"));
  Long inactive=new TransactionTemplate(manager).execute(tx->{var m=map(houses.findById(house).orElseThrow(),"map_off",SHA1,1.0);m.setStatus("INACTIVE");return m.getMapId();});
  as(owner,post(maps()+"/"+inactive+"/activate")).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MAP_NOT_READY"));
  var unknown=new TransactionTemplate(manager).execute(tx->map(houses.findById(house).orElseThrow(),"map_unknown",null,1.0));
  when(storage.read(eq(unknown.getBundleKey()),eq("map.pgm"))).thenThrow(com.hsmibot.house.service.HouseAccess.error(503,"MAP_STORAGE_UNAVAILABLE","x"));
  as(owner,post(maps()+"/"+unknown.getMapId()+"/activate")).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MAP_HASH_UNKNOWN"));
  assertThat(maps.findById(unknown.getMapId()).orElseThrow().getImageSha256()).as("never guessed").isNull();

  var queuedMission=queued(workflow1);
  as(owner,post(path)).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("ROBOT_BUSY"));
  execution.start(owner,queuedMission);
  assertThat(missionRows.findById(queuedMission).orElseThrow().getStatus()).isEqualTo("RUNNING");
  as(owner,post(path)).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("ROBOT_BUSY"));
  jdbc.update("update mission set status='RECONCILING' where mission_id=?",queuedMission);
  as(owner,post(path)).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("ROBOT_BUSY"));
  jdbc.update("update mission set status='CANCELLED' where mission_id=?",queuedMission);
  var goal=goals.create(owner,house,robot,new DirectGoalRequest(map1,1.0,1.0,0.0,null,null),null).missionId();
  as(owner,post(path)).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("ROBOT_BUSY"));
  jdbc.update("update mission set status='CANCELLED' where mission_id=?",goal);
  doReturn(true).when(teleop).controlActive(robot);
  as(owner,post(path)).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("TELEOP_ACTIVE"));
  doReturn(false).when(teleop).controlActive(robot);
  telemetry(mode("MAPPING","ACTIVE","map_one",SHA1,null,"MODE_ACTIVE"));
  as(owner,post(path)).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("ROBOT_MODE_MAPPING"));
  telemetry(mode("NAVIGATION","SWITCHING","map_one",SHA1,null,null));
  as(owner,post(path)).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("ROBOT_MODE_MAPPING"));
  runningOn("map_one",SHA1);
  as(member,post(path)).andExpect(status().isForbidden());
  settings.setEnabled(false);
  as(owner,post(path)).andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.code").value("ROBOT_OPERATION_UNAVAILABLE"));
  settings.setEnabled(true);
  verify(wire,never()).publish(eq(settings.operations()),anyString(),anyLong());

  // Robot failure code: FAILED, Active Map unchanged; a new activation is allowed again.
  String first=data(as(owner,post(path)).andExpect(status().isAccepted())).path("pending").path("requestId").asText();
  as(owner,post(path)).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("ACTIVATION_PENDING"));
  as(owner,post(maps()+"/"+map1+"/activate")).andExpect(status().isConflict());
  telemetry(mode("NAVIGATION","ACTIVE","map_one",SHA1,first,"MAP_HASH_MISMATCH"));
  await(()->"FAILED".equals(activation().path("pending").path("status").asText()));
  assertThat(activation().path("pending").path("code").asText()).isEqualTo("MAP_HASH_MISMATCH");
  assertThat(active()).isEqualTo(map1);
  // MAP_APPLIED with a different hash is not a confirmation.
  String second=data(as(owner,post(path)).andExpect(status().isAccepted())).path("pending").path("requestId").asText();
  telemetry(mode("NAVIGATION","ACTIVE","map_two","f".repeat(64),second,"MAP_APPLIED"));
  await(()->"FAILED".equals(activation().path("pending").path("status").asText()));
  assertThat(activation().path("pending").path("code").asText()).isEqualTo("ROBOT_MAP_MISMATCH");
  assertThat(active()).isEqualTo(map1);
  // Rejected OPERATION_ACK.
  String third=data(as(owner,post(path)).andExpect(status().isAccepted())).path("pending").path("requestId").asText();
  inbound.accept(settings.operationAcks(),("{\"schemaVersion\":2,\"type\":\"OPERATION_ACK\",\"robotId\":\"hsmibot\",\"requestId\":\""+third+"\",\"operation\":\"APPLY_MAP\","
   +"\"accepted\":false,\"status\":\"GOAL_UNRESOLVED\",\"observedAt\":\"2026-11-10T12:00:00.300Z\"}").getBytes(),false,1,wire);
  assertThat(activation().path("pending").path("status").asText()).isEqualTo("FAILED");
  assertThat(activation().path("pending").path("code").asText()).isEqualTo("GOAL_UNRESOLVED");
  // No confirmation within 300 s: EXPIRED; a late confirmation changes nothing.
  String fourth=data(as(owner,post(path)).andExpect(status().isAccepted())).path("pending").path("requestId").asText();
  clock.advance(Duration.ofSeconds(301));
  assertThat(activation().path("pending").path("status").asText()).isEqualTo("EXPIRED");
  telemetry(mode("NAVIGATION","ACTIVE","map_two",SHA2,fourth,"MAP_APPLIED"));
  Thread.sleep(300);
  assertThat(active()).isEqualTo(map1);
  var view=activation();
  assertThat(view.path("consistent").asBoolean()).as("Robot runs Map2, House says Map1").isFalse();
  assertThat(view.path("robotActiveMap").asText()).isEqualTo("map_two");
  // Fail closed until the owner re-activates.
  assertThatThrownBy(()->execution.start(owner,queued(workflow1))).satisfies(e->assertThat(code(e)).isEqualTo("ROBOT_MAP_MISMATCH"));
 }
 JsonNode activation() {
  try{return data(as(member,get(maps()+"/activation")).andExpect(status().isOk()));}catch(Exception e){throw new IllegalStateException(e);}
 }

 /** mode.activeMapSha256 is optional (older Robot) but strict when present: 64 lowercase hex or null. */
 @Test void telemetryModeHashIsOptionalAndStrict() throws Exception{
  String legacy=mode("NAVIGATION","ACTIVE","map_one",null,null,null).replace("\"activeMapSha256\":null,","");
  assertThat(contract.telemetry(telemetryJson(legacy).getBytes()).path("mode").has("activeMapSha256")).isFalse();
  assertThat(contract.telemetry(telemetryJson(mode("NAVIGATION","ACTIVE","map_one",null,null,null)).getBytes()).path("mode").path("activeMapSha256").isNull()).isTrue();
  assertThat(contract.telemetry(telemetryJson(mode("NAVIGATION","ACTIVE","map_one",SHA1,null,null)).getBytes()).path("mode").path("activeMapSha256").asText()).isEqualTo(SHA1);
  for(var bad:List.of("A".repeat(64),"1".repeat(63),"g".repeat(64)))
   assertThatThrownBy(()->contract.telemetry(telemetryJson(mode("NAVIGATION","ACTIVE","map_one",bad,null,null)).getBytes())).satisfies(e->assertThat(code(e)).isEqualTo("MQTT_PAYLOAD_INVALID"));
  assertThatThrownBy(()->contract.telemetry(telemetryJson(mode("NAVIGATION","ACTIVE","map_one",SHA1,null,null).replace("\"ageMs\":100","\"ageMs\":100,\"extra\":1")).getBytes()))
   .satisfies(e->assertThat(code(e)).isEqualTo("MQTT_PAYLOAD_INVALID"));
  telemetry(legacy);
  assertThat(data(as(member,get("/api/robots/"+robot+"/status"))).path("mode").path("activeMapSha256").isNull()).isTrue();
 }

 /** Deleting refuses the Active Map, keeps the dependency rules and only clears the rollback target. */
 @Test void deleteRefusesTheActiveMapAndClearsOnlyTheRollbackTarget() throws Exception{
  as(owner,delete("/api/maps/"+map1)).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MAP_ACTIVE"));
  as(owner,delete("/api/maps/"+map2)).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MAP_IN_USE"));
  var deps=mapping.dependencies(owner,map2);
  assertThat(deps.workflowCount()).isEqualTo(1);assertThat(deps.robotCount()).isZero();
  assertThat(mapping.dependencies(owner,map1).robotCount()).as("the House's Robot uses its Active Map").isEqualTo(1);
  Long spare=new TransactionTemplate(manager).execute(tx->{
   var m=new RobotMap();m.setHouse(houses.findById(house).orElseThrow());m.setMapName("spare");m.setStatus("READY");m.setRobotMapKey("map_spare");m.setFrameId("map");m.setImageSha256(SHA1);
   m.setResolution(BigDecimal.ONE);m.setOriginX(BigDecimal.ZERO);m.setOriginY(BigDecimal.ZERO);m.setWidth(10);m.setHeight(10);m.setOriginYaw(BigDecimal.ZERO);m.setBundleKey(UUID.randomUUID().toString());
   var id=maps.saveAndFlush(m).getMapId();houses.findById(house).orElseThrow().setPreviousActiveMapId(id);return id;});
  as(owner,delete("/api/maps/"+spare)).andExpect(status().isOk());
  assertThat(previous()).isNull();assertThat(active()).isEqualTo(map1);
 }
}
