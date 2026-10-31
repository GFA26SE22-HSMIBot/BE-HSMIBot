package com.hsmibot.mission;

import com.hsmibot.account.entity.*;
import com.hsmibot.account.repository.AccountRepository;
import com.hsmibot.alert.repository.*;
import com.hsmibot.house.entity.*;
import com.hsmibot.house.repository.*;
import com.hsmibot.mapping.entity.Endpoint;
import com.hsmibot.mapping.entity.RobotMap;
import com.hsmibot.mapping.repository.*;
import com.hsmibot.mission.api.MissionDtos;
import com.hsmibot.mission.execution.MissionExecutionService;
import com.hsmibot.mission.repository.MissionEventRepository;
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
import tools.jackson.databind.json.JsonMapper;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import org.springframework.mock.web.MockMultipartFile;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** H2 + MQTT doubles: sequential multi-step Missions, backend NOTIFY/CHECK_IF handlers and deferred navigation arming. */
@SpringBootTest(properties={"app.robot.mqtt.enabled=false","app.schedule.enabled=false","app.auth.allow-account-header=false","app.robot.gateway.shared-secret=capture-test-key"})
@AutoConfigureMockMvc @ActiveProfiles("test")
class MissionMultiStepIntegrationTest {
 @Autowired AccountRepository accounts; @Autowired HouseRepository houses; @Autowired HouseMemberRepository members;
 @Autowired RobotRepository robots; @Autowired MapRepository maps; @Autowired EndpointRepository endpoints;
 @Autowired WorkflowRepository workflows; @Autowired WorkflowTaskRepository tasks; @Autowired TaskStepRepository definitions;
 @Autowired GatewayCommandRepository commands; @Autowired MissionEventRepository events; @Autowired com.hsmibot.media.repository.MediaRepository media;
 @Autowired AlertRepository alerts; @Autowired AlertRecipientRepository recipients;
 @Autowired MissionService service; @Autowired MissionExecutionService execution; @Autowired MqttCommandService mqtt;
 @Autowired MqttContract contract; @Autowired MqttSettings settings; @Autowired JsonMapper json;
 @Autowired MockMvc mvc; @Autowired PlatformTransactionManager manager;
 @MockitoBean NavigationLease lease; // owns no PostgreSQL advisory session in this offline suite
 @MockitoBean MqttWire wire;
 @MockitoBean com.hsmibot.media.service.SupabaseMediaStorage storage;
 @Autowired com.hsmibot.media.service.MediaUploadService uploads;
 @Autowired com.hsmibot.configsync.service.ConfigurationSyncService configurations;
 @MockitoBean com.hsmibot.mapping.service.MapStorage configurationStorage;
 Long owner,house,robot;

 record Spec(int task,boolean required,String name,String type,String action,Map<String,Object> config,Integer timeout){}
 static Spec step(String name,String type,String action,Map<String,Object> config){return new Spec(1,true,name,type,action,config,null);}
 static Spec waitStep(String name){return step(name,"CONDITION","WAIT",Map.of("schemaVersion",1,"duration_seconds",1));}
 static Spec log(String name){return step(name,"NOTIFY","LOG_EVENT",Map.of("schemaVersion",1,"eventType","PATROL_LOG","severity","INFO","description",name));}
 static Spec alert(String name){return step(name,"NOTIFY","PUSH_ALERT",Map.of("schemaVersion",1,"alertType","FIRE_DETECTED","severity","CRITICAL","message","Robot phát hiện cháy.","recipientScope","HOUSE_MEMBERS"));}
 static Spec check(String name,String left,String operator,Object right,String onTrue,String onFalse){
  return step(name,"CONDITION","CHECK_IF",Map.of("schemaVersion",1,"leftOperand",left,"operator",operator,"rightOperand",right,"onTrue",onTrue,"onFalse",onFalse));
 }
 static Spec move(String name){return new Spec(1,true,name,"NAVIGATE","MOVE_TO_POINT",Map.of("schemaVersion",1,"endpointKey","EP_DOOR"),30);}
 static Spec inTask(Spec s,int task,boolean required){return new Spec(task,required,s.name(),s.type(),s.action(),s.config(),s.timeout());}

 @BeforeEach void fixture(){
  new TransactionTemplate(manager).executeWithoutResult(tx->{
   var a=new Account();a.setEmail(UUID.randomUUID()+"@example.com");a.setFullName("Fixture owner");a.setStatus(AccountStatus.ACTIVE);a.setEmailVerifiedAt(Instant.now());owner=accounts.saveAndFlush(a).getAccountId();
   var h=new House();h.setOwnerAccount(a);h.setHouseName("Fixture house");h.setStatus("ACTIVE");house=houses.saveAndFlush(h).getHouseId();
   var member=new HouseMember();member.setHouse(h);member.setAccount(a);member.setRole(MemberRole.OWNER);member.setStatus(MemberStatus.ACTIVE);member.setDisplayName("Owner");members.save(member);
   var m=new RobotMap();m.setHouse(h);m.setMapName("Classroom");m.setStatus("READY");m.setRobotMapKey("map_"+UUID.randomUUID());m.setFrameId("map");
   m.setResolution(BigDecimal.ONE);m.setOriginX(BigDecimal.ZERO);m.setOriginY(BigDecimal.ZERO);m.setWidth(10);m.setHeight(10);m.setOriginYaw(BigDecimal.ZERO);m.setBundleKey(UUID.randomUUID().toString());maps.saveAndFlush(m);
   var e=new Endpoint();e.setMap(m);e.setEndpointKey("EP_DOOR");e.setEndpointName("Cửa");e.setEndpointType("WAYPOINT");e.setFrameId("map");e.setStatus("ACTIVE");
   e.setPositionX(new BigDecimal("1.4"));e.setPositionY(new BigDecimal("2.0"));e.setOrientation(new BigDecimal("0.5"));endpoints.saveAndFlush(e);
   var r=new Robot();r.setHouse(h);r.setStatus("OFFLINE");r.setSerialNumber(UUID.randomUUID().toString());r.setCurrentMap(m);robot=robots.saveAndFlush(r).getRobotId();
  });
  settings.setEnabled(true);settings.setRobotDatabaseId(robot);settings.setNavigationEnabled(true);settings.setNavigationAuthorityUntil(Instant.now().plusSeconds(120));
  when(wire.ready()).thenReturn(true);
  when(configurationStorage.read(anyString(),anyString())).thenReturn("offline fixture bytes".getBytes(java.nio.charset.StandardCharsets.UTF_8));
  var requested=configurations.request(owner,house,robot);
  var claim=configurations.claim(robot,requested.requestId());
  configurations.acknowledge(robot,claim.requestId(),new com.hsmibot.configsync.api.ConfigurationSyncDtos.Ack(robot,claim.requestId(),claim.configVersion(),claim.configVersion(),"APPLIED",claim.snapshotSha256(),null));
 }
 @AfterEach void disable(){settings.setEnabled(false);settings.setNavigationEnabled(false);settings.setNavigationAuthorityUntil(null);}

 Long workflow(Spec... specs){
  return new TransactionTemplate(manager).execute(tx->{
   var w=new Workflow();w.setHouse(houses.findById(house).orElseThrow());w.setWorkflowKey(UUID.randomUUID());w.setVersionNo(1);w.setWorkflowName("Multi");w.setWorkflowType("PATROL");w.setStatus(WorkflowStatus.ACTIVE);w.setVariableContract(Map.of());w=workflows.saveAndFlush(w);
   var byTask=new TreeMap<Integer,List<Spec>>();for(var s:specs)byTask.computeIfAbsent(s.task(),k->new ArrayList<>()).add(s);
   for(var entry:byTask.entrySet()){
    var t=new WorkflowTask();t.setWorkflow(w);t.setSequenceNo(entry.getKey());t.setTaskName("Task "+entry.getKey());t.setStatus(DefinitionStatus.ENABLED);t.setRequired(entry.getValue().getFirst().required());t=tasks.saveAndFlush(t);
    int seq=1;for(var s:entry.getValue()){
     var d=new TaskStep();d.setWorkflowTask(t);d.setSequenceNo(seq++);d.setStepName(s.name());d.setStepType(s.type());d.setAction(s.action());d.setStatus(DefinitionStatus.ENABLED);
     d.setStaticConfig(new LinkedHashMap<>(s.config()));d.setInputContract(Map.of());d.setOutputMapping(Map.of());d.setTimeoutSeconds(s.timeout()==null?120:s.timeout());d.setRetryCount(0);definitions.saveAndFlush(d);
    }
   }
   return w.getWorkflowId();
  });
 }
 Long mission(Spec... specs){return service.create(owner,house,new MissionDtos.Create(robot,"Multi","PATROL",0,"MANUAL",null,null,workflow(specs))).id();}
 Long started(Spec... specs){var id=mission(specs);execution.start(owner,id);return id;}
 List<GatewayCommand> sent(Long id){return commands.forMission(id);}
 GatewayCommand last(Long id){return sent(id).getLast();}
 Map<String,String> stepStatus(Long id){var r=new LinkedHashMap<String,String>();for(var s:execution.detail(owner,id).steps())r.put(name(s),s.status());return r;}
 String name(MissionExecutionService.StepDetail s){return json.readTree(s.inputData()).path("name").asText();}
 String missionStatus(Long id){return service.get(owner,id).status();}
 Map<Long,String> taskStatus(Long id){var r=new LinkedHashMap<Long,String>();for(var t:execution.detail(owner,id).tasks())r.put(t.id(),t.status());return r;}
 void robotResult(Long id,GatewayCommand c,boolean success,String error){deliver(c);report(id,c,success,error);}
 void deliver(GatewayCommand c){
  if("MOVE_TO_POINT".equals(c.getAction()))assertThat(mqtt.prepareNavigation(c.getCommandId())).isNotNull();else assertThat(mqtt.prepare(c.getCommandId())).isNotNull();
 }
 void report(Long id,GatewayCommand c,boolean success,String error){
  boolean nav="MOVE_TO_POINT".equals(c.getAction());
  var stepId=new TransactionTemplate(manager).execute(tx->commands.findById(c.getCommandId()).orElseThrow().getMissionStep().getMissionStepId());
  var n=json.createObjectNode().put("schemaVersion",2).put("type","STEP_RESULT").put("robotId","hsmibot").put("commandId",c.getCommandId())
   .put("missionId",id).put("missionStepId",stepId).put("status",success?"SUCCEEDED":"FAILED");
  if(success){if(nav)n.putObject("output").put("action","MOVE_TO_POINT");else n.putObject("output").put("duration_seconds",1);n.putNull("error");}
  else{n.putNull("output");n.put("error",error);}
  assertThat(mqtt.receive(contract.parse(n.toString().getBytes(),"STEP_RESULT"))).contains("ACCEPTED");
 }

 @Test void backendOnlyMissionRunsToCompletionWithoutTheRobotOrMqtt(){
  settings.setEnabled(false);
  var id=started(log("Bắt đầu"),alert("Báo cháy"));
  assertThat(missionStatus(id)).isEqualTo("COMPLETED");
  assertThat(stepStatus(id)).containsExactly(entry("Bắt đầu","COMPLETED"),entry("Báo cháy","COMPLETED"));
  assertThat(sent(id)).isEmpty();
  var detail=execution.detail(owner,id);
  var logged=json.readTree(detail.steps().get(0).outputData());var pushed=json.readTree(detail.steps().get(1).outputData());
  assertThat(logged.path("action").asText()).isEqualTo("LOG_EVENT");
  var event=events.findById(logged.path("mission_event_id").asLong()).orElseThrow();
  assertThat(event.getEventType()).isEqualTo("PATROL_LOG");assertThat(event.getSource()).isEqualTo("MISSION");
  var alert=alerts.findById(pushed.path("alert_id").asLong()).orElseThrow();
  assertThat(alert.getAlertType()).isEqualTo("FIRE_DETECTED");assertThat(alert.getSeverity()).isEqualTo("CRITICAL");assertThat(alert.getHouse().getHouseId()).isEqualTo(house);
  assertThat(recipients.countByAlertAlertId(alert.getAlertId())).isEqualTo(1);assertThat(pushed.path("recipients").asInt()).isEqualTo(1);
  assertThat(taskStatus(id).values()).containsOnly("COMPLETED");
  assertThat(json.readTree(detail.context()).path("steps").size()).isEqualTo(2);
 }
 @Test void robotStepsRunOneAtATimeWithBackendStepsInBetween(){
  var id=started(waitStep("Chờ 1"),log("Ghi giữa"),waitStep("Chờ 2"));
  assertThat(sent(id)).hasSize(1);assertThat(stepStatus(id)).containsExactly(entry("Chờ 1","QUEUED"),entry("Ghi giữa","PENDING"),entry("Chờ 2","PENDING"));
  robotResult(id,last(id),true,null);
  assertThat(sent(id)).hasSize(2);assertThat(missionStatus(id)).isEqualTo("RUNNING");
  assertThat(stepStatus(id)).containsExactly(entry("Chờ 1","COMPLETED"),entry("Ghi giữa","COMPLETED"),entry("Chờ 2","QUEUED"));
  robotResult(id,last(id),true,null);
  assertThat(missionStatus(id)).isEqualTo("COMPLETED");assertThat(stepStatus(id).values()).containsOnly("COMPLETED");
  assertThat(sent(id)).extracting(GatewayCommand::getStatus).containsOnly("ACKED");
  assertThat(json.readTree(execution.detail(owner,id).context()).path("steps").size()).isEqualTo(3);
 }
 @Test void checkIfTrueSkipsForwardToTheNamedStep(){
  var id=started(waitStep("Chờ"),check("Kiểm tra","duration_seconds","EQ",1,"Báo cháy","END"),log("Bị bỏ qua"),alert("Báo cháy"));
  robotResult(id,last(id),true,null);
  assertThat(missionStatus(id)).isEqualTo("COMPLETED");
  assertThat(stepStatus(id)).containsExactly(entry("Chờ","COMPLETED"),entry("Kiểm tra","COMPLETED"),entry("Bị bỏ qua","SKIPPED"),entry("Báo cháy","COMPLETED"));
  var checked=json.readTree(execution.detail(owner,id).steps().get(1).outputData());
  assertThat(checked.path("condition_met").asBoolean()).isTrue();assertThat(checked.path("next").asText()).isEqualTo("Báo cháy");
 }
 @Test void checkIfFalseEndsTheMissionSuccessfullyAndSkipsTheRest(){
  var id=started(waitStep("Chờ"),check("Kiểm tra","duration_seconds","GT",5,"CONTINUE","END"),alert("Không gửi"));
  robotResult(id,last(id),true,null);
  assertThat(missionStatus(id)).isEqualTo("COMPLETED");
  assertThat(stepStatus(id)).containsExactly(entry("Chờ","COMPLETED"),entry("Kiểm tra","COMPLETED"),entry("Không gửi","SKIPPED"));
  assertThat(taskStatus(id).values()).containsOnly("COMPLETED");
 }
 @Test void checkIfReferencesAPriorStepByDefinitionIdAndFailKeywordFailsTheMission(){
  var wf=workflow(waitStep("Chờ"),check("Kiểm tra","steps.0.output.duration_seconds","EQ",1,"FAIL","CONTINUE"),log("Sau"));
  var waitDefinition=new TransactionTemplate(manager).execute(tx->definitions.findAll().stream().filter(d->d.getWorkflowTask().getWorkflow().getWorkflowId().equals(wf)&&"Chờ".equals(d.getStepName())).findFirst().orElseThrow().getTaskStepId());
  new TransactionTemplate(manager).executeWithoutResult(tx->definitions.findAll().stream().filter(d->d.getWorkflowTask().getWorkflow().getWorkflowId().equals(wf)&&"Kiểm tra".equals(d.getStepName()))
   .forEach(d->{var c=new LinkedHashMap<>(d.getStaticConfig());c.put("leftOperand","steps."+waitDefinition+".output.duration_seconds");d.setStaticConfig(c);}));
  var id=service.create(owner,house,new MissionDtos.Create(robot,"Multi","PATROL",0,"MANUAL",null,null,wf)).id();execution.start(owner,id);
  robotResult(id,last(id),true,null);
  assertThat(missionStatus(id)).isEqualTo("FAILED");assertThat(service.get(owner,id).errorMessage()).contains("Kiểm tra");
  assertThat(stepStatus(id)).containsExactly(entry("Chờ","COMPLETED"),entry("Kiểm tra","COMPLETED"),entry("Sau","SKIPPED"));
 }
 @Test void missingOperandFailsTheConditionStepAndTheMission(){
  var id=started(waitStep("Chờ"),check("Kiểm tra","fireDetected","EQ",true,"CONTINUE","END"),alert("Báo cháy"));
  robotResult(id,last(id),true,null);
  assertThat(missionStatus(id)).isEqualTo("FAILED");
  var checked=execution.detail(owner,id).steps().get(1);
  assertThat(checked.status()).isEqualTo("FAILED");assertThat(checked.errorMessage()).startsWith("CONDITION_OPERAND_NOT_FOUND");
  assertThat(stepStatus(id).get("Báo cháy")).isEqualTo("SKIPPED");
 }
 @Test void aRequiredRobotFailureStopsTheMissionAndNothingElseIsDispatched(){
  var id=started(waitStep("Chờ"),alert("Báo cháy"),waitStep("Chờ 2"));
  robotResult(id,last(id),false,"WAIT_FAILED");
  assertThat(missionStatus(id)).isEqualTo("FAILED");assertThat(sent(id)).hasSize(1);
  assertThat(stepStatus(id)).containsExactly(entry("Chờ","FAILED"),entry("Báo cháy","SKIPPED"),entry("Chờ 2","SKIPPED"));
  assertThat(alerts.findAll().stream().filter(a->a.getHouse()!=null&&a.getHouse().getHouseId().equals(house))).isEmpty();
 }
 @Test void aFailureInsideANonRequiredTaskSkipsItsRemainderAndTheMissionContinues(){
  var id=started(inTask(waitStep("Chờ tùy chọn"),1,false),inTask(log("Trong task tùy chọn"),1,false),inTask(log("Task bắt buộc"),2,true));
  robotResult(id,last(id),false,"WAIT_FAILED");
  assertThat(missionStatus(id)).isEqualTo("COMPLETED");
  assertThat(stepStatus(id)).containsExactly(entry("Chờ tùy chọn","FAILED"),entry("Trong task tùy chọn","SKIPPED"),entry("Task bắt buộc","COMPLETED"));
  assertThat(taskStatus(id).values()).containsExactly("FAILED","COMPLETED");
 }
 @Test void cancelDuringAnEarlierRobotStepNeverDispatchesTheNextStep(){
  var id=started(waitStep("Chờ 1"),waitStep("Chờ 2"));
  var first=last(id);deliver(first);
  execution.cancel(owner,id,"dừng");assertThat(missionStatus(id)).isEqualTo("CANCEL_REQUESTED");
  report(id,first,true,null);
  assertThat(missionStatus(id)).isEqualTo("CANCELLED");assertThat(sent(id)).hasSize(1);
  assertThat(stepStatus(id)).containsExactly(entry("Chờ 1","COMPLETED"),entry("Chờ 2","CANCELLED"));
 }
 @Test void startValidatesEveryStepBeforeAnythingRuns(){
  var unsupported=mission(log("Ghi"),step("Về dock","NAVIGATE","DOCK",Map.of("dock_endpoint_id","1")));
  assertThatThrownBy(()->execution.start(owner,unsupported)).isInstanceOfSatisfying(com.hsmibot.common.api.ApiException.class,e->{
   assertThat(e.code()).isEqualTo("WORKFLOW_ACTION_NOT_EXECUTABLE");assertThat(e.getMessage()).contains("Về dock");});
  assertThat(missionStatus(unsupported)).isEqualTo("QUEUED");assertThat(events.findAll().stream().filter(e->e.getMission()!=null&&e.getMission().getMissionId().equals(unsupported))).isEmpty();
  execution.cancel(owner,unsupported,null);
  var invalid=mission(waitStep("Chờ"),step("Ghi","NOTIFY","LOG_EVENT",Map.of("eventType","lower case","severity","INFO","description","x")));
  assertThatThrownBy(()->execution.start(owner,invalid)).isInstanceOfSatisfying(com.hsmibot.common.api.ApiException.class,e->
   assertThat(e.code()).isEqualTo("WORKFLOW_STATIC_CONFIG_INVALID"));
  assertThat(sent(invalid)).isEmpty();
 }
 @Test void robotStepsStillRequireConfiguredMqtt(){
  settings.setEnabled(false);
  var id=mission(log("Ghi"),waitStep("Chờ"));
  assertThatThrownBy(()->execution.start(owner,id)).hasMessageContaining("MQTT");
  assertThat(missionStatus(id)).isEqualTo("QUEUED");
 }
 @Test void aNavigationAfterARobotResultIsArmedAfterCommitOnTheLeaseScheduler(){
  var id=started(move("Tới cửa"),log("Đến nơi"),move("Quay lại"));
  var first=last(id);verify(lease).start(id,first.getCommandId(),30);
  robotResult(id,first,true,null);
  var second=last(id);assertThat(second.getCommandId()).isNotEqualTo(first.getCommandId());
  // Poll recorded invocations: verify(timeout) holds the mock and would delay the scheduler thread's call.
  await(()->invoked("start",id,second.getCommandId()));
  var calls=mockingDetails(lease).getInvocations().stream().map(i->i.getMethod().getName()).toList();
  assertThat(calls.lastIndexOf("stopMission")).as("previous lease released before arming").isLessThan(calls.lastIndexOf("start"));
  verify(lease).start(id,second.getCommandId(),30);
  assertThat(stepStatus(id)).containsExactly(entry("Tới cửa","COMPLETED"),entry("Đến nơi","COMPLETED"),entry("Quay lại","QUEUED"));
  robotResult(id,second,true,null);
  assertThat(missionStatus(id)).isEqualTo("COMPLETED");
 }
 @Test void aNavigationThatCannotBeArmedFailsWithoutEverBeingPublished(){
  var id=started(move("Tới cửa"),move("Quay lại"));
  var first=last(id);
  doThrow(new com.hsmibot.common.api.ApiException(org.springframework.http.HttpStatus.CONFLICT,"NAVIGATION_NOT_ARMED","busy"))
   .when(lease).start(eq(id),longThat(c->!c.equals(first.getCommandId())),anyInt());
  robotResult(id,first,true,null);
  var second=last(id);
  await(()->"FAILED".equals(missionStatus(id)));
  assertThat(commands.findById(second.getCommandId()).orElseThrow().getStatus()).isEqualTo("CANCELED");
  assertThat(commands.findById(second.getCommandId()).orElseThrow().getAttempts()).isZero();
  assertThat(execution.detail(owner,id).steps().get(1).errorMessage()).isEqualTo("NAVIGATION_NOT_ARMED");
 }
 @Test void expiredAuthorityAtTheNextNavigationFailsThatStepInsteadOfDispatching(){
  var id=started(move("Tới cửa"),move("Quay lại"));
  var first=last(id);deliver(first);
  settings.setNavigationAuthorityUntil(Instant.now().minusSeconds(1));
  report(id,first,true,null);
  assertThat(missionStatus(id)).isEqualTo("FAILED");assertThat(sent(id)).hasSize(1);
  assertThat(execution.detail(owner,id).steps().get(1).errorMessage()).contains("Điều hướng MQTT");
 }
 @Test void aSeededNavigationRetryCountIsIgnoredLikeBeforeButWaitStillRequiresZero(){
  var nav=workflow(move("Tới cửa"));var wait=workflow(waitStep("Chờ"));
  new TransactionTemplate(manager).executeWithoutResult(tx->definitions.findAll().stream()
   .filter(d->List.of(nav,wait).contains(d.getWorkflowTask().getWorkflow().getWorkflowId())).forEach(d->d.setRetryCount(1)));
  var id=service.create(owner,house,new MissionDtos.Create(robot,"Nav","PATROL",0,"MANUAL",null,null,nav)).id();
  execution.start(owner,id);
  assertThat(missionStatus(id)).isEqualTo("RUNNING");verify(lease).start(eq(id),anyLong(),eq(30));
  execution.cancel(owner,id,null);
  var waiting=service.create(owner,house,new MissionDtos.Create(robot,"Wait","PATROL",0,"MANUAL",null,null,wait)).id();
  assertThatThrownBy(()->execution.start(owner,waiting)).hasMessageContaining("retry");
 }
 @Test void aNeverArmedNavigationCommandExpiresUnpublishedThroughTheOutbox(){
  var id=started(log("Ghi"),move("Tới cửa"));
  var c=last(id);
  new TransactionTemplate(manager).executeWithoutResult(tx->commands.findById(c.getCommandId()).orElseThrow().setExpiresAt(LocalDateTime.now(ZoneOffset.UTC).minusSeconds(1)));
  assertThat(mqtt.prepare(c.getCommandId())).isNull();
  assertThat(missionStatus(id)).isEqualTo("CANCELLED");
  assertThat(commands.findById(c.getCommandId()).orElseThrow().getStatus()).isEqualTo("EXPIRED");
 }
 @Test void stepTypeCatalogReportsInstalledHandlersAndOwners() throws Exception{
  var body=json.readTree(mvc.perform(get("/api/step-types").with(jwt().jwt(j->j.subject(owner.toString())))).andExpect(status().isOk())
   .andReturn().getResponse().getContentAsString()).path("data");
  var executable=new TreeMap<String,Boolean>();var owners=new HashMap<String,String>();
  for(var type:body)for(var action:type.path("actions")){executable.put(action.path("action").asText(),action.path("executable").asBoolean());owners.put(action.path("action").asText(),action.path("owner").asText());}
  assertThat(executable).hasSize(12);
  assertThat(executable.entrySet().stream().filter(Map.Entry::getValue).map(Map.Entry::getKey)).containsExactlyInAnyOrder("MOVE_TO_POINT","WAIT","CHECK_IF","PUSH_ALERT","LOG_EVENT",
   "READ_ENVIRONMENT","ANALYZE_VISION","PLAY_AUDIO","CAPTURE_MEDIA");
  assertThat(owners).containsEntry("CHECK_IF","BACKEND").containsEntry("WAIT","ROBOT").containsEntry("PUSH_ALERT","BACKEND").containsEntry("MOVE_TO_POINT","ROBOT");
 }

 boolean invoked(String method,Object... args){
  return mockingDetails(lease).getInvocations().stream().anyMatch(i->i.getMethod().getName().equals(method)&&Arrays.asList(i.getArguments()).subList(0,args.length).equals(Arrays.asList(args)));
 }
 static Spec environment(String name){return step(name,"SENSE_AND_DETECT","READ_ENVIRONMENT",Map.of("schemaVersion",1,"sensors",List.of("SMOKE","TEMPERATURE"),"durationSeconds",5,"sampleIntervalMs",500));}
 /** Delivers the robot command through the WAIT outbox and answers it with the given success output. */
 tools.jackson.databind.JsonNode sense(Long id,GatewayCommand c,tools.jackson.databind.node.ObjectNode output){
  var publication=mqtt.prepare(c.getCommandId());assertThat(publication).isNotNull();
  var sent=json.readTree(publication.payload());
  var stepId=new TransactionTemplate(manager).execute(tx->commands.findById(c.getCommandId()).orElseThrow().getMissionStep().getMissionStepId());
  var n=json.createObjectNode().put("schemaVersion",2).put("type","STEP_RESULT").put("robotId","hsmibot").put("commandId",c.getCommandId())
   .put("missionId",id).put("missionStepId",stepId).put("status","SUCCEEDED");n.set("output",output);n.putNull("error");
  assertThat(mqtt.receive(contract.parse(n.toString().getBytes(),"STEP_RESULT"))).contains("ACCEPTED");
  return sent;
 }
 tools.jackson.databind.node.ObjectNode readings(int smoke){
  var out=json.createObjectNode().put("action","READ_ENVIRONMENT");out.putArray("sensors").add("SMOKE").add("TEMPERATURE");
  return out.put("sample_count",11).put("smoke",smoke).put("temperature",31.5).putNull("humidity").put("air_quality_raw",230);
 }
 @Test void smokeReadingAboveThresholdBranchesToAnAlert(){
  var id=started(environment("Đọc khói"),check("Có khói?","smoke","GT",300,"Báo cháy","END"),log("Bình thường"),alert("Báo cháy"));
  var sent=sense(id,last(id),readings(412));
  assertThat(sent.path("stepType").asText()).isEqualTo("SENSE_AND_DETECT");assertThat(sent.path("action").asText()).isEqualTo("READ_ENVIRONMENT");
  assertThat(sent.path("input").toString()).isEqualTo("{\"sensors\":[\"SMOKE\",\"TEMPERATURE\"],\"duration_seconds\":5,\"sample_interval_ms\":500}");
  assertThat(missionStatus(id)).isEqualTo("COMPLETED");
  assertThat(stepStatus(id)).containsExactly(entry("Đọc khói","COMPLETED"),entry("Có khói?","COMPLETED"),entry("Bình thường","SKIPPED"),entry("Báo cháy","COMPLETED"));
  var low=started(environment("Đọc khói"),check("Có khói?","smoke","GT",300,"Báo cháy","END"),alert("Báo cháy"));
  sense(low,last(low),readings(120));
  assertThat(stepStatus(low)).containsEntry("Báo cháy","SKIPPED");assertThat(missionStatus(low)).isEqualTo("COMPLETED");
 }
 @Test void visionCommandClampsItsWaitAndRejectsAnotherActionsOutput(){
  var id=started(step("Có người?","SENSE_AND_DETECT","ANALYZE_VISION",Map.of("schemaVersion",1,"mode","PERSON_DETECTION","minConfidence",0.5)));
  var c=last(id);var publication=mqtt.prepare(c.getCommandId());
  var input=json.readTree(publication.payload()).path("input");
  assertThat(input.path("timeout_seconds").asInt()).as("Step timeout 120 s is clamped").isEqualTo(30);
  assertThat(input.path("min_confidence").asDouble()).isEqualTo(0.5);assertThat(input.has("max_age_seconds")).isFalse();
  var stepId=new TransactionTemplate(manager).execute(tx->commands.findById(c.getCommandId()).orElseThrow().getMissionStep().getMissionStepId());
  var wrong=json.createObjectNode().put("schemaVersion",2).put("type","STEP_RESULT").put("robotId","hsmibot").put("commandId",c.getCommandId())
   .put("missionId",id).put("missionStepId",stepId).put("status","SUCCEEDED");wrong.set("output",readings(1));wrong.putNull("error");
  assertThatThrownBy(()->mqtt.receive(contract.parse(wrong.toString().getBytes(),"STEP_RESULT"))).isInstanceOf(com.hsmibot.common.api.ApiException.class);
  var seen=json.createObjectNode().put("action","ANALYZE_VISION").put("mode","PERSON_DETECTION").put("detected",true).put("count",2).put("max_confidence",0.91)
   .putNull("recognition_status").putNull("person_id").putNull("unknown_person");
  wrong.set("output",seen);
  mqtt.receive(contract.parse(wrong.toString().getBytes(),"STEP_RESULT"));
  assertThat(missionStatus(id)).isEqualTo("COMPLETED");
 }
 @Test void playAudioOnlySpeaksVerifiedTtsAndRejectsSirenBeforeAnythingRuns(){
  var siren=mission(step("Còi","EXECUTE_ACTION","PLAY_AUDIO",Map.of("schemaVersion",1,"mode","SIREN")));
  assertThatThrownBy(()->execution.start(owner,siren)).isInstanceOfSatisfying(com.hsmibot.common.api.ApiException.class,e->{
   assertThat(e.code()).isEqualTo("WORKFLOW_STATIC_CONFIG_INVALID");assertThat(e.getMessage()).contains("TTS");});
  execution.cancel(owner,siren,null);
  var id=started(step("Nói","EXECUTE_ACTION","PLAY_AUDIO",Map.of("schemaVersion",1,"mode","TTS","content","  Moving forward  ")));
  var sent=sense(id,last(id),json.createObjectNode().put("action","PLAY_AUDIO").put("mode","TTS").put("backend","WONDERECHO_PRESET"));
  assertThat(sent.path("input").toString()).isEqualTo("{\"mode\":\"TTS\",\"content\":\"Moving forward\"}");
  assertThat(missionStatus(id)).isEqualTo("COMPLETED");
 }
 tools.jackson.databind.node.ObjectNode captured(long mediaId,String mode,String mime,Double seconds){
  var out=json.createObjectNode().put("action","CAPTURE_MEDIA").put("mode",mode).put("media_id",mediaId).put("mime_type",mime).put("size_bytes",48211);
  if(seconds==null)out.putNull("duration_seconds");else out.put("duration_seconds",seconds);
  return out.put("upload_status","AVAILABLE");
 }
 void upload(Long mediaId,String mime) throws Exception {
  when(storage.upload(anyString(),eq(mime),any())).thenAnswer(call->"https://storage.example.com/"+call.getArgument(0));
  mvc.perform(multipart("/api/gateway/robots/{robotId}/media/{mediaId}/upload",robot,mediaId)
    .file(new MockMultipartFile("file","capture",mime,new byte[48211])).header("X-Robot-Gateway-Key","capture-test-key"))
   .andExpect(status().isOk()).andExpect(jsonPath("$.data.id").value(mediaId)).andExpect(jsonPath("$.data.uploadStatus").value("AVAILABLE"));
 }
 @Test void captureSnapshotReservesStepMediaAndCompletesOnlyForThatMedia() throws Exception {
  var id=started(step("Chụp","EXECUTE_ACTION","CAPTURE_MEDIA",Map.of("schemaVersion",1,"mode","SNAPSHOT")));
  var c=last(id);var input=json.readTree(mqtt.prepare(c.getCommandId()).payload()).path("input");
  long mediaId=input.path("media_id").asLong();
  assertThat(input.path("mode").asText()).isEqualTo("SNAPSHOT");assertThat(input.has("duration_seconds")).isFalse();
  new TransactionTemplate(manager).executeWithoutResult(tx->{
   var m=media.findById(mediaId).orElseThrow();
   assertThat(m.getUploadStatus()).isEqualTo("PENDING");assertThat(m.getMediaType()).isEqualTo("IMAGE");
   assertThat(m.getMediaSource()).as("explicit capture step: never auto-deleted").isEqualTo("USER_REQUEST");
   assertThat(m.getMissionEvent().getEventType()).isEqualTo("MEDIA_CAPTURED");
   assertThat(m.getMissionEvent().getMission().getMissionId()).isEqualTo(id);
   assertThat(m.getMissionEvent().getMissionStep().getMissionStepId()).isEqualTo(commands.findById(c.getCommandId()).orElseThrow().getMissionStep().getMissionStepId());
  });
  var stepId=new TransactionTemplate(manager).execute(tx->commands.findById(c.getCommandId()).orElseThrow().getMissionStep().getMissionStepId());
  var result=json.createObjectNode().put("schemaVersion",2).put("type","STEP_RESULT").put("robotId","hsmibot").put("commandId",c.getCommandId())
   .put("missionId",id).put("missionStepId",stepId).put("status","SUCCEEDED");result.putNull("error");
  result.set("output",captured(mediaId+1,"SNAPSHOT","image/jpeg",null));
  assertThatThrownBy(()->mqtt.receive(contract.parse(result.toString().getBytes(),"STEP_RESULT"))).as("another media_id").isInstanceOf(com.hsmibot.common.api.ApiException.class);
  result.set("output",captured(mediaId,"SNAPSHOT","video/mp4",null));
  assertThatThrownBy(()->contract.parse(result.toString().getBytes(),"STEP_RESULT")).as("snapshot must be an image").isInstanceOf(com.hsmibot.common.api.ApiException.class);
  result.set("output",captured(mediaId,"SNAPSHOT","image/jpeg",null));
  assertThatThrownBy(()->mqtt.receive(contract.parse(result.toString().getBytes(),"STEP_RESULT"))).as("upload has not happened").isInstanceOf(com.hsmibot.common.api.ApiException.class);
  upload(mediaId,"image/jpeg");
  result.set("output",captured(mediaId,"VIDEO","video/mp4",5.0));
  assertThatThrownBy(()->mqtt.receive(contract.parse(result.toString().getBytes(),"STEP_RESULT"))).as("mode must match command").isInstanceOf(com.hsmibot.common.api.ApiException.class);
  result.set("output",captured(mediaId,"SNAPSHOT","image/jpeg",null).put("size_bytes",1));
  assertThatThrownBy(()->mqtt.receive(contract.parse(result.toString().getBytes(),"STEP_RESULT"))).as("size must match stored file").isInstanceOf(com.hsmibot.common.api.ApiException.class);
  result.set("output",captured(mediaId,"SNAPSHOT","image/jpeg",null));
  mqtt.receive(contract.parse(result.toString().getBytes(),"STEP_RESULT"));
  assertThat(mqtt.receive(contract.parse(result.toString().getBytes(),"STEP_RESULT"))).contains("ACCEPTED");
  assertThat(missionStatus(id)).isEqualTo("COMPLETED");
  upload(mediaId,"image/jpeg");
  verify(storage,times(1)).upload(anyString(),anyString(),any());
  when(storage.signedUrl(anyString(),anyInt())).thenReturn("https://storage.example.com/signed/capture.jpg");
  mvc.perform(get("/api/media/{id}/download-url",mediaId).with(jwt().jwt(j->j.subject(owner.toString()))))
   .andExpect(status().isOk()).andExpect(jsonPath("$.url").value("https://storage.example.com/signed/capture.jpg"));
  media.deleteById(mediaId);
  assertThat(mqtt.receive(contract.parse(result.toString().getBytes(),"STEP_RESULT"))).as("committed result stays ACKable after media deletion").contains("ACCEPTED");
 }
 @Test void captureVideoDefaultsToFiveSecondsAndConfigIsBounded() throws Exception {
  var id=started(step("Quay","EXECUTE_ACTION","CAPTURE_MEDIA",Map.of("schemaVersion",1,"mode","VIDEO")));
  var c=last(id);long mediaId=json.readTree(c.getPayload()).path("media_id").asLong();
  String type=new TransactionTemplate(manager).execute(tx->media.findById(mediaId).orElseThrow().getMediaType());
  assertThat(type).isEqualTo("VIDEO");
  upload(mediaId,"video/webm");
  var sent=sense(id,c,captured(mediaId,"VIDEO","video/webm",5.0));
  assertThat(sent.path("input").path("duration_seconds").asInt()).isEqualTo(5);
  assertThat(missionStatus(id)).isEqualTo("COMPLETED");
  var stored=media.findById(mediaId).orElseThrow();
  assertThat(stored.getMimeType()).isEqualTo("video/webm");assertThat(stored.getFileName()).endsWith(".webm");assertThat(stored.getDuration()).isEqualTo(5);
  for(var bad:List.<Map<String,Object>>of(Map.of("mode","STREAM"),Map.of("mode","VIDEO","durationSeconds",16),
    Map.of("mode","SNAPSHOT","durationSeconds",3),Map.of("mode","SNAPSHOT","storage_required",true))){
   var m=mission(step("Quay","EXECUTE_ACTION","CAPTURE_MEDIA",bad));
   assertThatThrownBy(()->execution.start(owner,m)).as(bad.toString()).hasMessageContaining("Quay");execution.cancel(owner,m,null);
  }
 }
 @Test void startValidationReservesNoMediaForStepsThatHaveNotRun(){
  long before=media.count();
  var id=started(environment("Đọc khói"),step("Chụp","EXECUTE_ACTION","CAPTURE_MEDIA",Map.of("schemaVersion",1,"mode","SNAPSHOT")));
  assertThat(media.count()).as("only dispatch reserves media").isEqualTo(before);
  sense(id,last(id),readings(10));
  assertThat(media.count()).isEqualTo(before+1);
 }
 @Test void captureUploadFailureCommitsAndTheSameMediaCanBeRetried() throws Exception {
  var id=started(step("Quay","EXECUTE_ACTION","CAPTURE_MEDIA",Map.of("mode","VIDEO")));
  var c=last(id);long mediaId=contract.captureMediaId(c);
  when(storage.upload(anyString(),anyString(),any())).thenThrow(new IllegalStateException("secret upstream URL"));
  mvc.perform(multipart("/api/gateway/robots/{robotId}/media/{mediaId}/upload",robot,mediaId)
    .file(new MockMultipartFile("file","capture.webm","video/webm",new byte[48211])).header("X-Robot-Gateway-Key","capture-test-key"))
   .andExpect(status().isBadGateway()).andExpect(jsonPath("$.code").value("MEDIA_STORAGE_UPLOAD_FAILED"));
  var failed=media.findById(mediaId).orElseThrow();
  assertThat(failed.getUploadStatus()).isEqualTo("FAILED");assertThat(failed.getUploadError()).doesNotContain("secret");
  assertThat(failed.getUploadAttempt()).isEqualTo(1);
  upload(mediaId,"video/webm");
  assertThat(media.findById(mediaId).orElseThrow().getUploadAttempt()).isEqualTo(2);
  sense(id,c,captured(mediaId,"VIDEO","video/webm",5.0));
  assertThat(missionStatus(id)).isEqualTo("COMPLETED");
 }
 @Test void captureUploadEnforcesGatewayIdentityFileTypeAndPrivateMediaPolicy() throws Exception {
  var id=started(step("Chụp","EXECUTE_ACTION","CAPTURE_MEDIA",Map.of("mode","SNAPSHOT")));
  long mediaId=contract.captureMediaId(last(id));
  var file=new MockMultipartFile("file","capture.jpg","image/jpeg",new byte[48211]);
  mvc.perform(multipart("/api/gateway/robots/{robotId}/media/{mediaId}/upload",robot,mediaId).file(file)).andExpect(status().isUnauthorized());
  mvc.perform(multipart("/api/gateway/robots/{robotId}/media/{mediaId}/upload",robot,mediaId).file(file).header("X-Robot-Gateway-Key","wrong"))
   .andExpect(status().isUnauthorized());
  mvc.perform(multipart("/api/gateway/robots/{robotId}/media/{mediaId}/upload",robot+1,mediaId).file(file).header("X-Robot-Gateway-Key","capture-test-key"))
   .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("MEDIA_ROBOT_MISMATCH"));
  mvc.perform(multipart("/api/gateway/robots/{robotId}/media/{mediaId}/upload",robot,Long.MAX_VALUE).file(file).header("X-Robot-Gateway-Key","capture-test-key"))
   .andExpect(status().isNotFound());
  mvc.perform(multipart("/api/gateway/robots/{robotId}/media/{mediaId}/upload",robot,mediaId)
    .file(new MockMultipartFile("file","capture.mp4","video/mp4",new byte[]{1})).header("X-Robot-Gateway-Key","capture-test-key"))
   .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("MEDIA_TYPE_MISMATCH"));
  verifyNoInteractions(storage);
  upload(mediaId,"image/jpeg");
  Long member=new TransactionTemplate(manager).execute(tx->{
   var a=new Account();a.setEmail(UUID.randomUUID()+"@example.com");a.setFullName("Fixture member");a.setStatus(AccountStatus.ACTIVE);a.setEmailVerifiedAt(Instant.now());accounts.saveAndFlush(a);
   var hm=new HouseMember();hm.setHouse(houses.findById(house).orElseThrow());hm.setAccount(a);hm.setRole(MemberRole.MEMBER);hm.setStatus(MemberStatus.ACTIVE);hm.setDisplayName("Member");members.save(hm);return a.getAccountId();
  });
  mvc.perform(get("/api/media/{id}/download-url",mediaId).with(jwt().jwt(j->j.subject(member.toString()))))
   .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("HOUSE_POLICY_DENIED"));
  mvc.perform(get("/api/media/{id}/content",mediaId).with(jwt().jwt(j->j.subject(member.toString())))).andExpect(status().isForbidden());
  mvc.perform(get("/api/media/{id}/download-url",mediaId)).andExpect(status().isUnauthorized());
  verify(storage,never()).signedUrl(anyString(),anyInt());
  verify(storage,never()).download(anyString(),anyString());
 }
 @Test void concurrentUploadRetriesWriteStorageOnlyOnce() throws Exception {
  var id=started(step("Chụp","EXECUTE_ACTION","CAPTURE_MEDIA",Map.of("mode","SNAPSHOT")));
  long mediaId=contract.captureMediaId(last(id));
  var entered=new java.util.concurrent.CountDownLatch(1);var release=new java.util.concurrent.CountDownLatch(1);
  when(storage.upload(anyString(),anyString(),any())).thenAnswer(call->{entered.countDown();assertThat(release.await(5,java.util.concurrent.TimeUnit.SECONDS)).isTrue();return "https://storage.example.com/capture";});
  var pool=java.util.concurrent.Executors.newFixedThreadPool(2);
  try {
   java.util.concurrent.Callable<String> request=()->uploads.uploadFromGateway(robot,mediaId,new MockMultipartFile("file","capture.jpg","image/jpeg",new byte[48211])).uploadStatus();
   var first=pool.submit(request);assertThat(entered.await(5,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
   var second=pool.submit(request);release.countDown();
   assertThat(first.get(5,java.util.concurrent.TimeUnit.SECONDS)).isEqualTo("AVAILABLE");assertThat(second.get(5,java.util.concurrent.TimeUnit.SECONDS)).isEqualTo("AVAILABLE");
  } finally {release.countDown();pool.shutdownNow();}
  verify(storage,times(1)).upload(anyString(),anyString(),any());
  assertThat(media.findById(mediaId).orElseThrow().getUploadAttempt()).isEqualTo(1);
 }
 @Test void cameraFailureMarksReservedMediaFailedWithoutPretendingAFileExists(){
  var id=started(step("Chụp","EXECUTE_ACTION","CAPTURE_MEDIA",Map.of("mode","SNAPSHOT")));
  var c=last(id);long mediaId=contract.captureMediaId(c);
  robotResult(id,c,false,"CAMERA_UNAVAILABLE");
  assertThat(missionStatus(id)).isEqualTo("FAILED");
  var stored=media.findById(mediaId).orElseThrow();assertThat(stored.getUploadStatus()).isEqualTo("FAILED");assertThat(stored.getObjectKey()).isNull();
 }
 @Test void sensingConfigsAreValidatedLikeTheSchema(){
  for(var bad:List.<Map<String,Object>>of(Map.of("sensors",List.of()),Map.of("sensors",List.of("SMOKE","SMOKE")),Map.of("sensors",List.of("CO2")),
    Map.of("sensors",List.of("SMOKE"),"durationSeconds",61),Map.of("sensors",List.of("SMOKE"),"sampleIntervalMs",50),Map.of("sensors",List.of("SMOKE"),"extra",1))){
   var id=mission(step("Đọc","SENSE_AND_DETECT","READ_ENVIRONMENT",bad));
   assertThatThrownBy(()->execution.start(owner,id)).as(bad.toString()).hasMessageContaining("Đọc");execution.cancel(owner,id,null);
  }
  var motion=mission(step("Chuyển động","SENSE_AND_DETECT","ANALYZE_VISION",Map.of("mode","MOTION","minConfidence",0.5)));
  assertThatThrownBy(()->execution.start(owner,motion)).hasMessageContaining("minConfidence");
 }
 static void await(java.util.function.BooleanSupplier condition){
  long deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(5);
  while(!condition.getAsBoolean()){if(System.nanoTime()>deadline)fail("condition not reached");try{Thread.sleep(20);}catch(InterruptedException e){Thread.currentThread().interrupt();fail("interrupted");}}
 }
}
