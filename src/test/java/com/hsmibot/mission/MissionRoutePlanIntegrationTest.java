package com.hsmibot.mission;

import com.hsmibot.alert.engine.AlertCategory;
import com.hsmibot.alert.engine.AlertEngineService;
import com.hsmibot.alert.engine.AlertObservation;
import com.hsmibot.alert.engine.AlertSourceType;
import com.hsmibot.alert.repository.AlertRepository;
import com.hsmibot.alert.repository.AlertRecipientRepository;
import com.hsmibot.account.entity.*;
import com.hsmibot.account.repository.AccountRepository;
import com.hsmibot.common.api.ApiException;
import com.hsmibot.house.entity.*;
import com.hsmibot.house.repository.*;
import com.hsmibot.mapping.entity.*;
import com.hsmibot.mapping.repository.*;
import com.hsmibot.media.service.MediaStorage;
import com.hsmibot.mission.api.MissionDtos;
import com.hsmibot.mission.execution.MissionExecutionService;
import com.hsmibot.mission.repository.MissionRepository;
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
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Offline Mission Route Plan: multi-zone ordering, Zone rules (SPEED_LIMIT, FREE_SPEED, KEEP_OUT), plan snapshot, DOCK and
 * WAIT durations, through the real services with MQTT doubles. Nothing reaches a Robot or a broker.
 */
@SpringBootTest(properties={"app.robot.mqtt.enabled=false","app.schedule.enabled=false","app.auth.allow-account-header=false",
    "app.robot.gateway.shared-secret=route-test-key","app.face.analysis.enabled=false"})
@AutoConfigureMockMvc @ActiveProfiles("test")
class MissionRoutePlanIntegrationTest {
 @Autowired AccountRepository accounts; @Autowired HouseRepository houses; @Autowired HouseMemberRepository members;
 @Autowired RobotRepository robots; @Autowired MapRepository maps; @Autowired EndpointRepository endpoints; @Autowired ZoneRepository zones;
 @Autowired WorkflowRepository workflows; @Autowired WorkflowTaskRepository tasks; @Autowired TaskStepRepository definitions;
 @Autowired GatewayCommandRepository commands; @Autowired MissionRepository missionRows;
 @Autowired MissionService service; @Autowired MissionExecutionService execution; @Autowired MqttCommandService mqtt;
 @Autowired AlertEngineService alertEngine;
 @Autowired AlertRepository alerts;
 @Autowired AlertRecipientRepository recipients;
 @Autowired MqttContract contract; @Autowired MqttSettings settings; @Autowired JsonMapper json;
 @Autowired MockMvc mvc; @Autowired PlatformTransactionManager manager;
 @Autowired org.springframework.jdbc.core.JdbcTemplate ledgerJdbc;
 @Autowired com.hsmibot.media.service.MediaUploadReadiness ledgerReadiness;
 @MockitoBean MqttWire wire;
 @MockitoBean com.hsmibot.media.service.MediaUploadRecovery uploadRecovery;
 @MockitoBean MediaStorage storage;
 @Autowired com.hsmibot.robot.service.RobotTelemetryService telemetry;
 @Autowired com.hsmibot.mission.route.MissionRoutePlanner routePlanner;
 @Autowired org.hibernate.SessionFactory sessionFactory;
 final String bootId=UUID.randomUUID().toString().replace("-","");
 long sequence;
 Long owner,house,robot,map;

 @BeforeEach void fixture(){
  H2MediaLedgerFixture.prepare(ledgerJdbc,ledgerReadiness);
  new TransactionTemplate(manager).executeWithoutResult(tx->{
   var a=new Account();a.setEmail(UUID.randomUUID()+"@example.com");a.setFullName("Fixture owner");a.setStatus(AccountStatus.ACTIVE);a.setEmailVerifiedAt(Instant.now());owner=accounts.saveAndFlush(a).getAccountId();
   var h=new House();h.setOwnerAccount(a);h.setHouseName("Fixture house");h.setStatus("ACTIVE");house=houses.saveAndFlush(h).getHouseId();
   var member=new HouseMember();member.setHouse(h);member.setAccount(a);member.setRole(MemberRole.OWNER);member.setStatus(MemberStatus.ACTIVE);member.setDisplayName("Owner");members.save(member);
   var m=new RobotMap();m.setHouse(h);m.setMapName("Home");m.setStatus("READY");m.setRobotMapKey("map_"+UUID.randomUUID());m.setFrameId("map");m.setImageSha256("a".repeat(64));
   m.setResolution(BigDecimal.ONE);m.setOriginX(BigDecimal.ZERO);m.setOriginY(BigDecimal.ZERO);m.setWidth(20);m.setHeight(20);m.setOriginYaw(BigDecimal.ZERO);m.setBundleKey(UUID.randomUUID().toString());
   map=maps.saveAndFlush(m).getMapId();
   var a1=zone(m,"ZONE_A","SPEED",null,0,0,5,5);
   var b=zone(m,"ZONE_B","SPEED",new BigDecimal("0.10"),6,0,10,5);
   zone(m,"ZONE_NS","FREE_SPEED",null,12,0,15,3);
   zone(m,"ZONE_KO","KEEP_OUT",null,12,10,15,13);
   var g=zone(m,"ZONE_G","KEEP_OUT",null,0,10,4,14);
   zone(m,"ZONE_EMPTY","FREE_SPEED",null,6,10,9,13);
   endpoint(m,"A1","1","1","WAYPOINT",a1,1);endpoint(m,"A2","4","1","WAYPOINT",a1,2);endpoint(m,"A3","4","4","WAYPOINT",a1,3);endpoint(m,"A4","1","4","WAYPOINT",a1,4);
   endpoint(m,"B1","7","1","WAYPOINT",b,1);endpoint(m,"B2","9","1","WAYPOINT",b,2);endpoint(m,"B3","8","4","WAYPOINT",b,3);
   endpoint(m,"G1","1","11","WAYPOINT",g,1);endpoint(m,"G2","3","13","WAYPOINT",g,2);
   endpoint(m,"DOCK1","17","17","CHARGER",null,null);
   endpoint(m,"WP1","17","8","WAYPOINT",null,null);
   endpoint(m,"NEAR_NS","11.85","1","PARK",null,null);
   endpoint(m,"IN_NS","13","1","WAYPOINT",null,null);
   endpoint(m,"KO1","13","11","WAYPOINT",null,null);
   var r=new Robot();r.setHouse(h);r.setStatus("OFFLINE");r.setSerialNumber(UUID.randomUUID().toString());houses.findById(house).ifPresent(x->{x.setActiveMapId(m.getMapId());houses.saveAndFlush(x);});robot=robots.saveAndFlush(r).getRobotId();
  });
  settings.setEnabled(true);settings.setRobotDatabaseId(robot);settings.setNavigationEnabled(true);
  when(wire.ready()).thenReturn(true);
 }
 @AfterEach void disable(){settings.setEnabled(false);settings.setNavigationEnabled(false);}

 Zone zone(RobotMap m,String key,String type,BigDecimal speed,double x0,double y0,double x1,double y1){
  var z=new Zone();z.setMap(m);z.setZoneKey(key);z.setZoneName(key);z.setZoneType(type);z.setFrameId("map");z.setStatus("ACTIVE");z.setWallFollowingEnabled(false);z.setSpeedLimit(speed);
  z.setBoundaryData(String.format(Locale.ROOT,"[{\"x\":%s,\"y\":%s},{\"x\":%s,\"y\":%s},{\"x\":%s,\"y\":%s},{\"x\":%s,\"y\":%s}]",x0,y0,x1,y0,x1,y1,x0,y1));
  return zones.saveAndFlush(z);
 }
 void endpoint(RobotMap m,String key,String x,String y,String type,Zone zone,Integer sequence){
  var e=new Endpoint();e.setMap(m);e.setEndpointKey(key);e.setEndpointName(key);e.setEndpointType(type);e.setFrameId("map");e.setStatus("ACTIVE");
  e.setPositionX(new BigDecimal(x));e.setPositionY(new BigDecimal(y));e.setOrientation(BigDecimal.ZERO);
  if(zone!=null){e.setZoneId(zone.getZoneId());e.setZoneSequenceNo(sequence);}
  endpoints.saveAndFlush(e);
 }

 record Spec(String name,String type,String action,Map<String,Object> config,int timeout){}
 static Spec patrol(String zone){return new Spec("Tuần tra "+zone,"NAVIGATE","PATROL_ZONE",Map.of("schemaVersion",1,"zoneKey",zone,"sensors",List.of("SMOKE")),30);}
 static Spec patrol(String zone,boolean back){return new Spec("Tuần tra "+zone,"NAVIGATE","PATROL_ZONE",Map.of("schemaVersion",1,"zoneKey",zone,"sensors",List.of("SMOKE"),"returnToStart",back),30);}
 static Spec move(String endpoint){return new Spec("Tới "+endpoint,"NAVIGATE","MOVE_TO_POINT",Map.of("schemaVersion",1,"endpointKey",endpoint),60);}
 static Spec dock(String endpoint){return new Spec("Về dock","NAVIGATE","DOCK",Map.of("schemaVersion",1,"dockEndpointKey",endpoint),120);}
 static Spec waitFor(String name,int seconds){return new Spec(name,"CONDITION","WAIT",Map.of("schemaVersion",1,"duration_seconds",seconds),120);}
 static Spec nobody(){return new Spec("Không có người?","CONDITION","CHECK_IF",Map.of("schemaVersion",1,"leftOperand","person_detected","operator","EQ","rightOperand",false,"onTrue","CONTINUE","onFalse","END"),120);}

 Long workflow(Spec... specs){
  return new TransactionTemplate(manager).execute(tx->{
   var w=new Workflow();w.setHouse(houses.findById(house).orElseThrow());w.setWorkflowKey(UUID.randomUUID());w.setVersionNo(1);w.setWorkflowName("Route");w.setWorkflowType("PATROL");w.setStatus(WorkflowStatus.ACTIVE);w.setTemplate(false);w.setVariableContract(Map.of());w=workflows.saveAndFlush(w);
   var t=new WorkflowTask();t.setWorkflow(w);t.setSequenceNo(1);t.setTaskName("Task 1");t.setStatus(DefinitionStatus.ENABLED);t.setRequired(true);t=tasks.saveAndFlush(t);
   int seq=1;for(var s:specs){
    var d=new TaskStep();d.setWorkflowTask(t);d.setSequenceNo(seq++);d.setStepName(s.name());d.setStepType(s.type());d.setAction(s.action());d.setStatus(DefinitionStatus.ENABLED);
    d.setStaticConfig(new LinkedHashMap<>(s.config()));d.setInputContract(Map.of());d.setOutputMapping(Map.of());d.setTimeoutSeconds(s.timeout());d.setRetryCount(0);definitions.saveAndFlush(d);
   }
   return w.getWorkflowId();
  });
 }
 Long mission(Spec... specs){return service.create(owner,house,new MissionDtos.Create(robot,"Route","MANUAL",null,null,workflow(specs))).id();}
 Long started(Spec... specs){var id=mission(specs);execution.start(owner,id);return id;}
 void refused(Long id,String code){
  assertThatThrownBy(()->execution.start(owner,id)).isInstanceOfSatisfying(ApiException.class,e->assertThat(e.code()).isEqualTo(code));
  assertThat(commands.forMission(id)).as("nothing is sent").isEmpty();
  execution.cancel(owner,id,null);
 }
 JsonNode plan(Long id){return new TransactionTemplate(manager).execute(tx->json.valueToTree(missionRows.findById(id).orElseThrow().getRoutePlan()));}
 JsonNode routeView(Long id) throws Exception{
  return json.readTree(mvc.perform(get("/api/missions/"+id+"/route-plan").with(jwt().jwt(j->j.subject(owner.toString()))))
   .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).path("data");
 }
 JsonNode published(Long id){var p=mqtt.prepare(id);assertThat(p).isNotNull();return json.readTree(p.payload()).path("commands");}
 List<String> keys(JsonNode plan){var out=new ArrayList<String>();plan.path("targets").forEach(t->out.add(t.path("endpointKey").asText()));return out;}
 Long stepId(GatewayCommand c){return new TransactionTemplate(manager).execute(tx->commands.findById(c.getCommandId()).orElseThrow().getMissionStep().getMissionStepId());}
 String receive(Long id,GatewayCommand c,JsonNode output,String error){
  var n=json.createObjectNode().put("schemaVersion",2).put("type","STEP_RESULT").put("robotId","hsmibot").put("commandId",c.getCommandId())
   .put("missionId",id).put("missionStepId",stepId(c)).put("status",output!=null?"SUCCEEDED":"FAILED");
  if(output!=null){n.set("output",output);n.putNull("error");}else{n.putNull("output");n.put("error",error);}
  return mqtt.receive(contract.parse(n.toString().getBytes(),"STEP_RESULT"));
 }
 ObjectNode patrolOutput(int stops){
  var out=json.createObjectNode().put("action","PATROL_ZONE").put("person_detected",false);var list=out.putArray("stops");
  for(int i=0;i<stops;i++)list.addObject().put("smoke",10).putNull("temperature").putNull("humidity").putNull("air_quality_raw").put("person_count",0).putNull("media_id");
  return out;
 }
 String missionStatus(Long id){return service.get(owner,id).status();}
 /** One Robot TELEMETRY sample (map frame) with an optional Nav2 plan, as the Gateway publishes it. */
 void telemetry(double x,double y,double[]... plan){
  var n=json.createObjectNode().put("schemaVersion",2).put("type","TELEMETRY").put("robotId","hsmibot").put("bootId",bootId)
   .put("sequence",++sequence).put("sentAt",Instant.now().toString());
  n.putObject("pose").put("frameId","map").put("x",x).put("y",y).put("yaw",0.0).put("ageMs",100);
  n.putNull("batteryMillivolts");n.putNull("navigation");
  if(plan.length>0){var p=n.putObject("plan").put("frameId","map").put("ageMs",100);var pts=p.putArray("points");for(var pt:plan)pts.addArray().add(pt[0]).add(pt[1]);}
  telemetry.accept(n.toString().getBytes(),false);
  assertThat(telemetry.liveStatus(robot)).isNotNull();
 }

 @Test void routePlannerSqlCountForTenRepeatedNavigationSteps(){
  var views=new ArrayList<com.hsmibot.mission.route.MissionRoutePlanner.PlanStep>();
  for(long i=1;i<=10;i++)views.add(new com.hsmibot.mission.route.MissionRoutePlanner.PlanStep(null,
   new com.hsmibot.workflow.dto.WorkflowDtos.StepView(i,"Waypoint "+i,"NAVIGATE","MOVE_TO_POINT",null,(int)i,60,0,0,
    DefinitionStatus.ENABLED,Map.of("schemaVersion",1,"endpointKey",i%2==0?"A1":"A2"),Map.of(),Map.of())));
  var stats=sessionFactory.getStatistics();boolean wasEnabled=stats.isStatisticsEnabled();stats.setStatisticsEnabled(true);
  try{
   var result=new TransactionTemplate(manager).execute(tx->{
    var selected=maps.findById(map).orElseThrow();stats.clear();
    var planned=routePlanner.plan(selected,null,null,views,null,com.hsmibot.mission.route.MissionRoutePlanner.PREVIEW);
    return new Object[]{planned,stats.getPrepareStatementCount()};
   });
   assertThat(((com.hsmibot.mission.route.MissionRoutePlanner.Result)result[0]).valid()).isTrue();
   assertThat((Long)result[1]).as("one Zone read, one Endpoint read and one House speed read for ten steps").isLessThanOrEqualTo(3L);
  }finally{stats.setStatisticsEnabled(wasEnabled);}
 }

 @Test void twoZonesAndADockBecomeOneOrderedRoutePlanAndOneWorkflowMessage() throws Exception{
  var id=started(patrol("ZONE_A"),patrol("ZONE_B"),dock("DOCK1"));
  var plan=plan(id);
  assertThat(plan.path("schemaVersion").asInt()).isEqualTo(1);assertThat(plan.path("planVersion").asInt()).isEqualTo(1);
  assertThat(plan.path("planId").asText()).hasSize(36);assertThat(plan.path("snapshotPolicy").asText()).isEqualTo("FROZEN_AT_MISSION_START");
  assertThat(keys(plan)).as("A1..A4 then B1..B3 then the dock, no revisit").containsExactly("A1","A2","A3","A4","B1","B2","B3","DOCK1");
  assertThat(plan.path("targets").get(7).path("kind").asText()).isEqualTo("DOCK");
  var speed=new HashMap<String,JsonNode>();plan.path("policies").forEach(p->speed.put(p.path("zoneKey").asText(),p));
  assertThat(speed.get("ZONE_A").path("ruleType").asText()).isEqualTo("SPEED_LIMIT");
  assertThat(speed.get("ZONE_A").path("maxLinearVelocity").asDouble()).isEqualTo(0.15);assertThat(speed.get("ZONE_A").path("maxAngularVelocity").asDouble()).isEqualTo(0.50);
  assertThat(speed.get("ZONE_B").path("maxLinearVelocity").asDouble()).as("the lower Zone limit wins").isEqualTo(0.10);
  assertThat(speed.get("ZONE_NS").path("ruleType").asText()).isEqualTo("FREE_SPEED");assertThat(speed.get("ZONE_NS").path("enforcement").asText()).isEqualTo("DISABLED");
  assertThat(speed.get("ZONE_KO").path("ruleType").asText()).isEqualTo("KEEP_OUT");
  assertThat(plan.path("navigationDefaults").path("maxLinearVelocity").asDouble()).isEqualTo(0.20);
  assertThat(plan.path("navigationDefaults").path("maxAngularVelocity").asDouble()).isEqualTo(0.50);
  assertThat(plan.path("warnings").toString()).as("B3 -> dock as a straight line crosses ZONE_KO").contains("SEGMENT_MAY_CROSS_KEEP_OUT");

  var sent=published(id);
  assertThat(sent).hasSize(3);
  assertThat(List.of(sent.get(0).path("action").asText(),sent.get(1).path("action").asText(),sent.get(2).path("action").asText()))
   .as("DOCK travels as MOVE_TO_POINT").containsExactly("PATROL_ZONE","PATROL_ZONE","MOVE_TO_POINT");
  for(var c:sent){assertThat(c.path("input").path("speed_zones")).hasSize(2);assertThat(c.toString().getBytes().length).isLessThanOrEqualTo(4096);}
  assertThat(sent.get(0).path("input").path("speed_zones").get(0).path("max_speed").asDouble()).isEqualTo(0.15);
  assertThat(sent.get(1).path("input").path("waypoints")).hasSize(3);
  assertThat(sent.get(1).path("input").path("return_to_start").asBoolean()).isFalse();
  assertThat(sent.get(2).path("input").path("x").asDouble()).isEqualTo(17.0);
  assertThat(sent.toString()).as("the Robot never sees a Zone id or key").doesNotContain("ZONE_A").doesNotContain("zoneKey").doesNotContain("zone_id");

  var view=routeView(id);
  assertThat(view.path("plan").path("planId").asText()).isEqualTo(plan.path("planId").asText());
  assertThat(view.path("progress").path("currentTargetSeq").asInt()).as("no telemetry: the running patrol has no known waypoint").isEqualTo(1);
  assertThat(view.path("live").isNull()).as("no telemetry, no invented pose").isTrue();

  var cmds=commands.forMission(id);
  receive(id,cmds.get(0),patrolOutput(4),null);
  view=routeView(id);
  for(int i=0;i<4;i++){assertThat(view.path("progress").path("targets").get(i).path("status").asText()).isEqualTo("REACHED");
   assertThat(view.path("progress").path("targets").get(i).path("source").asText()).isEqualTo("STEP_RESULT");}
  assertThat(view.path("progress").path("currentTargetSeq").asInt()).isEqualTo(5);
  receive(id,cmds.get(1),patrolOutput(3),null);
  receive(id,cmds.get(2),json.createObjectNode().put("action","MOVE_TO_POINT"),null);
  assertThat(missionStatus(id)).isEqualTo("COMPLETED");
  var dockStep=execution.detail(owner,id).steps().stream().filter(s->"DOCK".equals(s.action())).findFirst().orElseThrow();
  assertThat(json.readTree(dockStep.outputData()).toString()).isEqualTo("{\"action\":\"DOCK\",\"endpointKey\":\"DOCK1\",\"arrived\":true,\"charging_verified\":false}");
  view=routeView(id);
  view.path("progress").path("targets").forEach(t->assertThat(t.path("status").asText()).isEqualTo("REACHED"));
 }

 @Test void endpointCompletionChangesTheConfirmedZoneAndLateAlertsKeepTheirCaptureZone() throws Exception {
  var id=started(move("A1"),move("A2"),move("B1"));
  published(id);
  var commandsForMission=commands.forMission(id);
  var route=plan(id).path("targets");
  var before=routeView(id).path("progress");
  assertThat(before.path("steps").get(0).path("stepIndex").asInt()).isEqualTo(1);
  assertThat(before.path("steps").get(0).path("endpointZoneId").asLong()).isEqualTo(route.get(0).path("zoneId").asLong());
  assertThat(before.path("endpointTracking").path("currentEndpointId").asLong()).isEqualTo(route.get(0).path("endpointId").asLong());
  assertThat(before.path("endpointTracking").path("currentZoneId").isNull()).isTrue();

  var arrived=json.createObjectNode().put("action","MOVE_TO_POINT");
  receive(id,commandsForMission.get(0),arrived,null);
  receive(id,commandsForMission.get(1),arrived,null);
  var travelling=routeView(id).path("progress").path("endpointTracking");
  assertThat(travelling.path("currentStepIndex").asInt()).isEqualTo(3);
  assertThat(travelling.path("currentEndpointId").asLong()).isEqualTo(route.get(2).path("endpointId").asLong());
  assertThat(travelling.path("lastCompletedEndpointId").asLong()).isEqualTo(route.get(1).path("endpointId").asLong());
  assertThat(travelling.path("currentZoneName").asText()).isEqualTo("ZONE_A");
  assertThat(travelling.path("zoneHistory")).hasSize(1);
  var capturedAt=Instant.now();
  receive(id,commandsForMission.get(2),arrived,null);

  var arrivedInB=routeView(id).path("progress").path("endpointTracking");
  assertThat(arrivedInB.path("currentEndpointId").isNull()).isTrue();
  assertThat(arrivedInB.path("currentZoneName").asText()).isEqualTo("ZONE_B");
  assertThat(arrivedInB.path("zoneHistory")).hasSize(2);

  var result=alertEngine.accept(new AlertObservation(AlertCategory.FIRE_SAFETY, AlertSourceType.AI_FIRE,
          robot,house,UUID.randomUUID().toString(),capturedAt,"FIRE","Fire","Observation",0.99,
          null,null,null,List.of(),null,null,null));
  var alert=alerts.findById(result.alertId()).orElseThrow();
  assertThat(alert.getLocationSource()).isEqualTo("MISSION_ENDPOINT");
  assertThat(alert.getLocationStatus()).isEqualTo("ESTIMATED");
  assertThat(alert.getZoneNameSnapshot()).isEqualTo("ZONE_A");
  assertThat(alert.getPoseTimestamp()).isEqualTo(Instant.parse(travelling.path("confirmedAt").asText()));
  assertThat(alert.getPositionX()).isNull();
  assertThat(recipients.findByAlertAlertId(result.alertId())).singleElement()
          .satisfies(row->assertThat(row.getLocationSnapshot().getZoneName()).isEqualTo("ZONE_A"));
 }

 @Test void returnToStartIsOptInAndCountedInTheBudget(){
  var id=started(patrol("ZONE_A",true));
  assertThat(keys(plan(id))).containsExactly("A1","A2","A3","A4","A1");
  assertThat(plan(id).path("targets").get(4).path("kind").asText()).isEqualTo("PATROL_RETURN");
  assertThat(plan(id).path("warnings").toString()).as("the way back is not a duplicate visit").doesNotContain("DUPLICATE_ENDPOINT_VISIT");
  var input=published(id).get(0).path("input");
  assertThat(input.path("return_to_start").asBoolean()).isTrue();assertThat(input.path("waypoints")).hasSize(4);
  new TransactionTemplate(manager).executeWithoutResult(tx->{var c=commands.forMission(id).getFirst();
   assertThat(java.time.Duration.between(c.getCreatedAt(),c.getExpiresAt()).toSeconds()).isEqualTo(5*30+4*5+15+com.hsmibot.mission.execution.MissionExecutionService.DELIVERY_SLACK_SECONDS);});
 }

 @Test void aRevisitedEndpointIsAWarningNotAnError(){
  var id=started(move("A1"),patrol("ZONE_A"));
  assertThat(keys(plan(id))).containsExactly("A1","A1","A2","A3","A4");
  assertThat(plan(id).path("warnings").toString()).contains("DUPLICATE_ENDPOINT_VISIT");
 }

 @Test void freeSpeedAllowsStoppingAndExitEndpointsAreNotNavigable(){
  for(var specs:List.of(new Spec[]{move("IN_NS"),waitFor("Chờ trong vùng",5)},new Spec[]{waitFor("Chờ",5),move("WP1")},
    new Spec[]{move("WP1"),waitFor("Chờ ngoài vùng",5)},new Spec[]{move("NEAR_NS"),waitFor("Chờ sát vùng",5),dock("NEAR_NS")})){
   var ok=started(specs);
   assertThat(missionStatus(ok)).as("FREE_SPEED no longer refuses WAIT; KEEP_OUT still blocks entry").isEqualTo("RUNNING");
   execution.cancel(owner,ok,null);
  }
  new TransactionTemplate(manager).executeWithoutResult(tx->{
   var m=maps.findById(map).orElseThrow();
   endpoint(m,"EXIT1","16","8","EXIT",null,null);
  });
  refused(mission(move("EXIT1")),"EXIT_ENDPOINT_NOT_NAVIGABLE");
 }

 @Test void keepOutRefusesTargetsEvenWhenTheEndpointIsAssignedToTheZone(){
  refused(mission(move("KO1")),"TARGET_IN_KEEP_OUT");
  refused(mission(patrol("ZONE_G")),"PATROL_ZONE_TYPE_INVALID");
  refused(mission(move("G1")),"KEEP_OUT_ZONE_HAS_ASSIGNED_ENDPOINT");
 }

 @Test void unusableZonesAndDocksAreRefused(){
  refused(mission(patrol("ZONE_EMPTY")),"PATROL_ZONE_NO_ENDPOINTS");
  new TransactionTemplate(manager).executeWithoutResult(tx->{
   var m=maps.findById(map).orElseThrow();
   zone(m,"ZONE_EMPTY_SPEED","SPEED",null,16,10,18,12);
  });
  refused(mission(patrol("ZONE_EMPTY_SPEED")),"PATROL_ZONE_NO_ENDPOINTS");
  refused(mission(patrol("ZONE_MISSING")),"WORKFLOW_ZONE_NOT_FOUND");
  refused(mission(dock("WP1")),"DOCK_ENDPOINT_TYPE_INVALID");
  refused(mission(dock("NOPE")),"WORKFLOW_ENDPOINT_NOT_FOUND");
 }

 @Test void tooManySpeedZonesForTheRobotAreRefused(){
  new TransactionTemplate(manager).executeWithoutResult(tx->{var m=maps.findById(map).orElseThrow();for(int i=0;i<7;i++)zone(m,"ZONE_S"+i,"SPEED",null,i*2,18,i*2+1,19);});
  refused(mission(move("WP1")),"SPEED_POLICY_TOO_COMPLEX");
 }

 @Test void thePlanIsFrozenAtStartButARemovedEndpointIsNeverDrivenTo(){
  var moved=started(patrol("ZONE_A"),nobody(),move("WP1"));
  var first=commands.forMission(moved).getFirst();published(moved);
  new TransactionTemplate(manager).executeWithoutResult(tx->{var e=endpoints.findByMapMapIdAndEndpointKey(map,"WP1").orElseThrow();e.setPositionX(new BigDecimal("18"));e.setPositionY(new BigDecimal("9"));});
  receive(moved,first,patrolOutput(4),null);
  var after=commands.forMission(moved);assertThat(after).hasSize(2);
  var input=published(moved).get(0).path("input");
  assertThat(List.of(input.path("x").asDouble(),input.path("y").asDouble())).as("frozen at Mission start").containsExactly(17.0,8.0);
  receive(moved,after.get(1),json.createObjectNode().put("action","MOVE_TO_POINT"),null);
  assertThat(missionStatus(moved)).isEqualTo("COMPLETED");

  var removed=started(patrol("ZONE_A"),nobody(),move("WP1"));
  var patrol=commands.forMission(removed).getFirst();published(removed);
  new TransactionTemplate(manager).executeWithoutResult(tx->endpoints.findByMapMapIdAndEndpointKey(map,"WP1").orElseThrow().setStatus("INACTIVE"));
  receive(removed,patrol,patrolOutput(4),null);
  assertThat(missionStatus(removed)).isEqualTo("FAILED");
  assertThat(service.get(owner,removed).errorMessage()).contains("WP1");
 }

 @Test void waitCarriesItsDurationAndTheResultMustMatchIt() throws Exception{
  var id=started(waitFor("Chờ nửa phút",30));
  var body=published(id).get(0);
  assertThat(body.path("action").asText()).isEqualTo("WAIT");assertThat(body.path("input").toString()).isEqualTo("{\"duration_seconds\":30}");
  var c=commands.forMission(id).getFirst();
  assertThatThrownBy(()->receive(id,c,json.createObjectNode().put("duration_seconds",1),null)).isInstanceOf(ApiException.class);
  receive(id,c,json.createObjectNode().put("duration_seconds",30),null);
  assertThat(missionStatus(id)).isEqualTo("COMPLETED");
  assertThat(routeView(id).path("plan").isNull()).as("no navigation, no route plan").isTrue();
 }

 @Test void previewUsesTheSamePlannerWithoutPersisting() throws Exception{
  var good=workflow(patrol("ZONE_A"),waitFor("Chờ",5),dock("DOCK1"));
  var bad=workflow(move("KO1"));
  var ok=json.readTree(mvc.perform(get("/api/houses/"+house+"/workflows/"+good+"/route-preview").with(jwt().jwt(j->j.subject(owner.toString()))))
   .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).path("data");
  assertThat(ok.path("valid").asBoolean()).isTrue();assertThat(keys(ok.path("plan"))).containsExactly("A1","A2","A3","A4","DOCK1");
  assertThat(ok.path("plan").path("snapshotPolicy").asText()).isEqualTo("PREVIEW");assertThat(ok.path("plan").path("missionId").isNull()).isTrue();
  var no=json.readTree(mvc.perform(get("/api/houses/"+house+"/workflows/"+bad+"/route-preview").with(jwt().jwt(j->j.subject(owner.toString()))))
   .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).path("data");
  assertThat(no.path("valid").asBoolean()).isFalse();
  assertThat(no.path("issues").toString()).contains("TARGET_IN_KEEP_OUT");
 }
 @Test void theLivePoseDrivesTheActiveWaypointAndTheActiveRule() throws Exception{
  telemetry(17,8);
  var waiting=started(waitFor("Chờ",5),move("WP1"));
  assertThat(missionStatus(waiting)).isEqualTo("RUNNING");
  execution.cancel(owner,waiting,null);

  var id=started(patrol("ZONE_A"));published(id);
  telemetry(2,1,new double[]{2,1},new double[]{3,1},new double[]{4.1,1.05});
  var view=routeView(id);var targets=view.path("progress").path("targets");
  assertThat(targets.get(0).path("status").asText()).isEqualTo("REACHED");assertThat(targets.get(0).path("source").asText()).isEqualTo("ORDER_INFERRED");
  assertThat(targets.get(1).path("status").asText()).isEqualTo("ACTIVE");assertThat(targets.get(1).path("source").asText()).isEqualTo("TELEMETRY_PLAN_GOAL");
  assertThat(targets.get(2).path("status").asText()).isEqualTo("PENDING");
  assertThat(view.path("progress").path("currentTargetSeq").asInt()).isEqualTo(2);
  var live=view.path("live");
  assertThat(live.path("pose").path("x").asDouble()).isEqualTo(2.0);
  assertThat(live.path("activePolicyIds").toString()).contains(plan(id).path("policies").get(0).path("policyId").asText());
  assertThat(live.path("effectiveMaxLinearVelocity").asDouble()).isEqualTo(0.15);
  assertThat(live.path("effectiveMaxAngularVelocity").asDouble()).isEqualTo(0.50);
  assertThat(live.path("velocityReported").asBoolean()).isFalse();
  assertThat(live.path("navigationPlan").path("points")).hasSize(3);
 }
}
