package com.hsmibot.mission;

import com.hsmibot.account.entity.*;
import com.hsmibot.account.repository.AccountRepository;
import com.hsmibot.alert.repository.*;
import com.hsmibot.house.entity.*;
import com.hsmibot.house.repository.*;
import com.hsmibot.mapping.entity.Endpoint;
import com.hsmibot.mapping.entity.RobotMap;
import com.hsmibot.mapping.repository.*;
import com.hsmibot.media.service.MediaStorage;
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
@org.springframework.context.annotation.Import(MissionMultiStepIntegrationTest.Clocks.class)
class MissionMultiStepIntegrationTest {
 @org.springframework.boot.test.context.TestConfiguration static class Clocks{
  @org.springframework.context.annotation.Bean @org.springframework.context.annotation.Primary com.hsmibot.support.OffsetClock offsetClock(){return new com.hsmibot.support.OffsetClock();}
 }
 @Autowired com.hsmibot.support.OffsetClock clock;
 @Autowired AccountRepository accounts; @Autowired HouseRepository houses; @Autowired HouseMemberRepository members;
 @Autowired RobotRepository robots; @Autowired MapRepository maps; @Autowired EndpointRepository endpoints;
 @Autowired WorkflowRepository workflows; @Autowired WorkflowTaskRepository tasks; @Autowired TaskStepRepository definitions;
 @Autowired GatewayCommandRepository commands; @Autowired MissionEventRepository events; @Autowired com.hsmibot.media.repository.MediaRepository media;
 @Autowired AlertRepository alerts; @Autowired AlertRecipientRepository recipients;
 @Autowired org.springframework.context.ApplicationContext legacyContext;
 @Autowired MissionService service; @Autowired MissionExecutionService execution; @Autowired MqttCommandService mqtt;
 @Autowired MqttContract contract; @Autowired MqttSettings settings; @Autowired JsonMapper json;
 @Autowired MockMvc mvc; @Autowired PlatformTransactionManager manager;
 @Autowired MqttCancelPublisher cancels;
 @Autowired org.springframework.jdbc.core.JdbcTemplate ledgerJdbc;
 @Autowired com.hsmibot.media.service.MediaUploadReadiness ledgerReadiness;
 @MockitoBean MqttWire wire;
 @MockitoBean com.hsmibot.media.service.MediaUploadRecovery uploadRecovery;
 @MockitoBean com.hsmibot.media.service.MediaStorage storage;
 @Autowired com.hsmibot.media.service.MediaUploadService uploads;
 @Autowired com.hsmibot.media.service.MediaService mediaService;
 @Autowired com.hsmibot.configsync.service.ConfigurationSyncService configurations;
 @MockitoBean com.hsmibot.mapping.service.MapStorage configurationStorage;
 final Map<String,byte[]> stagedObjects=new java.util.concurrent.ConcurrentHashMap<>();
 final Map<String,byte[]> publishedObjects=new java.util.concurrent.ConcurrentHashMap<>();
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

 @BeforeEach void fixture() throws Exception {
  H2MediaLedgerFixture.prepare(ledgerJdbc,ledgerReadiness);
  new TransactionTemplate(manager).executeWithoutResult(tx->{
   var a=new Account();a.setEmail(UUID.randomUUID()+"@example.com");a.setFullName("Fixture owner");a.setStatus(AccountStatus.ACTIVE);a.setEmailVerifiedAt(Instant.now());owner=accounts.saveAndFlush(a).getAccountId();
   var h=new House();h.setOwnerAccount(a);h.setHouseName("Fixture house");h.setStatus("ACTIVE");house=houses.saveAndFlush(h).getHouseId();
   var member=new HouseMember();member.setHouse(h);member.setAccount(a);member.setRole(MemberRole.OWNER);member.setStatus(MemberStatus.ACTIVE);member.setDisplayName("Owner");members.save(member);
   var m=new RobotMap();m.setHouse(h);m.setMapName("Classroom");m.setStatus("READY");m.setRobotMapKey("map_"+UUID.randomUUID());m.setFrameId("map");
   m.setResolution(BigDecimal.ONE);m.setOriginX(BigDecimal.ZERO);m.setOriginY(BigDecimal.ZERO);m.setWidth(10);m.setHeight(10);m.setOriginYaw(BigDecimal.ZERO);m.setBundleKey(UUID.randomUUID().toString());maps.saveAndFlush(m);
   var e=new Endpoint();e.setMap(m);e.setEndpointKey("EP_DOOR");e.setEndpointName("Cửa");e.setEndpointType("WAYPOINT");e.setFrameId("map");e.setStatus("ACTIVE");
   e.setPositionX(new BigDecimal("1.4"));e.setPositionY(new BigDecimal("2.0"));e.setOrientation(new BigDecimal("0.5"));endpoints.saveAndFlush(e);
   var r=new Robot();r.setHouse(h);r.setStatus("OFFLINE");r.setSerialNumber(UUID.randomUUID().toString());houses.findById(house).ifPresent(x->{x.setActiveMapId(m.getMapId());houses.saveAndFlush(x);});robot=robots.saveAndFlush(r).getRobotId();
  });
  settings.setEnabled(true);settings.setRobotDatabaseId(robot);settings.setNavigationEnabled(true);
  when(wire.ready()).thenReturn(true);
  configureStorage();
  when(configurationStorage.read(anyString(),anyString())).thenReturn("offline fixture bytes".getBytes(java.nio.charset.StandardCharsets.UTF_8));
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
 @AfterEach void disable(){settings.setEnabled(false);settings.setNavigationEnabled(false);clock.reset();}

 Long workflow(Spec... specs){
  return new TransactionTemplate(manager).execute(tx->{
   var w=new Workflow();w.setHouse(houses.findById(house).orElseThrow());w.setWorkflowKey(UUID.randomUUID());w.setVersionNo(1);w.setWorkflowName("Multi");w.setWorkflowType("PATROL");w.setStatus(WorkflowStatus.ACTIVE);w.setTemplate(false);w.setVariableContract(Map.of());w=workflows.saveAndFlush(w);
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
 Long mission(Spec... specs){Long wf=workflow(specs);return Arrays.stream(specs).anyMatch(s->"CAPTURE_MEDIA".equals(s.action()))
  ?com.hsmibot.support.LegacyCaptureMissionFixture.seed(manager,legacyContext,owner,house,robot,wf,"Multi")
  :service.create(owner,house,new MissionDtos.Create(robot,"Multi","MANUAL",null,null,wf)).id();}
 Long started(Spec... specs){var id=mission(specs);execution.start(owner,id);return id;}
 List<GatewayCommand> sent(Long id){return commands.forMission(id);}
 GatewayCommand last(Long id){return sent(id).getLast();}
 Map<String,String> stepStatus(Long id){var r=new LinkedHashMap<String,String>();for(var s:execution.detail(owner,id).steps())r.put(name(s),s.status());return r;}
 String name(MissionExecutionService.StepDetail s){return json.readTree(s.inputData()).path("name").asText();}
 String missionStatus(Long id){return service.get(owner,id).status();}
 Map<Long,String> taskStatus(Long id){var r=new LinkedHashMap<Long,String>();for(var t:execution.detail(owner,id).tasks())r.put(t.id(),t.status());return r;}
 void robotResult(Long id,GatewayCommand c,boolean success,String error){deliver(c);report(id,c,success,error);}
 /** The first delivery publishes the Mission's WORKFLOW message; later commands of that batch were sent with it. */
 void deliver(GatewayCommand c){
  if("QUEUED".equals(commands.findById(c.getCommandId()).orElseThrow().getStatus()))assertThat(mqtt.prepare(commands.missionId(c.getCommandId()).orElseThrow())).isNotNull();
 }
 /** The COMMAND exactly as it travels inside the WORKFLOW message. */
 tools.jackson.databind.JsonNode publish(GatewayCommand c){
  deliver(c);
  return new TransactionTemplate(manager).execute(tx->json.readTree(contract.command(commands.findById(c.getCommandId()).orElseThrow())));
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
 @Test void robotStepsAreSentTogetherOnceAndBackendStepsRunInOrder(){
  var id=started(waitStep("Chờ 1"),log("Ghi giữa"),waitStep("Chờ 2"));
  assertThat(sent(id)).hasSize(2);assertThat(stepStatus(id)).containsExactly(entry("Chờ 1","QUEUED"),entry("Ghi giữa","PENDING"),entry("Chờ 2","QUEUED"));
  var publication=mqtt.prepare(id);assertThat(publication.expirySeconds()).isEqualTo(1);
  var message=json.readTree(publication.payload());
  assertThat(message.path("type").asText()).isEqualTo("WORKFLOW");assertThat(message.path("missionId").asLong()).isEqualTo(id);
  assertThat(message.path("commands")).extracting(n->n.path("commandId").asLong()).containsExactly(sent(id).get(0).getCommandId(),sent(id).get(1).getCommandId());
  assertThat(mqtt.prepare(id)).as("nothing is resent inside the retry window").isNull();
  var first=sent(id).getFirst();report(id,first,true,null);
  assertThat(missionStatus(id)).isEqualTo("RUNNING");
  assertThat(stepStatus(id)).containsExactly(entry("Chờ 1","COMPLETED"),entry("Ghi giữa","COMPLETED"),entry("Chờ 2","DISPATCHED"));
  report(id,last(id),true,null);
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
  var id=service.create(owner,house,new MissionDtos.Create(robot,"Multi","MANUAL",null,null,wf)).id();execution.start(owner,id);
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
 @Test void aRequiredRobotFailureStopsTheMissionAndCancelsTheQueuedRobotSteps(){
  var id=started(waitStep("Chờ"),alert("Báo cháy"),waitStep("Chờ 2"));
  var first=sent(id).getFirst();var second=last(id);
  robotResult(id,first,false,"WAIT_FAILED");
  assertThat(missionStatus(id)).isEqualTo("FAILED");assertThat(sent(id)).hasSize(2);
  assertThat(stepStatus(id)).containsExactly(entry("Chờ","FAILED"),entry("Báo cháy","SKIPPED"),entry("Chờ 2","SKIPPED"));
  assertThat(alerts.findAll().stream().filter(a->a.getHouse()!=null&&a.getHouse().getHouseId().equals(house))).isEmpty();
  assertThat(cancels.pending(second.getCommandId())).as("the Robot still holds the queued step").isTrue();
  assertThat(cancels.pending(first.getCommandId())).isFalse();
  // The Robot's report for the queued step is acknowledged without reopening the Mission.
  report(id,second,false,"PREVIOUS_STEP_FAILED");
  assertThat(missionStatus(id)).isEqualTo("FAILED");assertThat(stepStatus(id).get("Chờ 2")).isEqualTo("SKIPPED");
  assertThat(commands.findById(second.getCommandId()).orElseThrow().getStatus()).isEqualTo("ACKED");
 }
 @Test void aQueuedCommandExpiringAfterTheMissionEndedNeverReopensIt(){
  var id=started(waitStep("Chờ"),waitStep("Chờ 2"));
  var first=sent(id).getFirst();var second=last(id);
  robotResult(id,first,false,"WAIT_FAILED");
  pastDeadline(second,1);
  assertThat(mqtt.prepare(id)).isNull();
  assertThat(missionStatus(id)).isEqualTo("FAILED");
  assertThat(commands.findById(second.getCommandId()).orElseThrow().getStatus()).isEqualTo("EXPIRED");
 }
 @Test void mediaReservedForStepsThatNeverRunIsReleased(){
  var snapshot=Map.<String,Object>of("schemaVersion",1,"mode","SNAPSHOT");
  var id=started(waitStep("Chờ"),step("Chụp","EXECUTE_ACTION","CAPTURE_MEDIA",snapshot));
  var capture=last(id);long mediaId=contract.captureMediaId(capture);
  robotResult(id,sent(id).getFirst(),false,"WAIT_FAILED");
  assertThat(media.findById(mediaId).orElseThrow().getUploadStatus()).isEqualTo("PENDING");
  report(id,capture,false,"PREVIOUS_STEP_FAILED");
  assertThat(media.findById(mediaId).orElseThrow().getUploadStatus()).isEqualTo("FAILED");
  var unsent=started(step("Chụp","EXECUTE_ACTION","CAPTURE_MEDIA",snapshot));
  long unsentMedia=contract.captureMediaId(last(unsent));
  execution.cancel(owner,unsent,null);
  assertThat(missionStatus(unsent)).isEqualTo("CANCELLED");
  assertThat(media.findById(unsentMedia).orElseThrow().getUploadStatus()).isEqualTo("FAILED");
 }
 @Test void aFailureInsideANonRequiredTaskSkipsItsRemainderAndTheMissionContinues(){
  var id=started(inTask(waitStep("Chờ tùy chọn"),1,false),inTask(log("Trong task tùy chọn"),1,false),inTask(log("Task bắt buộc"),2,true));
  robotResult(id,last(id),false,"WAIT_FAILED");
  assertThat(missionStatus(id)).isEqualTo("COMPLETED");
  assertThat(stepStatus(id)).containsExactly(entry("Chờ tùy chọn","FAILED"),entry("Trong task tùy chọn","SKIPPED"),entry("Task bắt buộc","COMPLETED"));
  assertThat(taskStatus(id).values()).containsExactly("FAILED","COMPLETED");
 }
 void removeDoor(){
  new TransactionTemplate(manager).executeWithoutResult(tx->endpoints.findAll().stream().filter(e->"EP_DOOR".equals(e.getEndpointKey())&&e.getMap().getHouse().getHouseId().equals(house))
   .forEach(e->e.setStatus("INACTIVE")));
 }
 String error(Long id,String name){return execution.detail(owner,id).steps().stream().filter(s->name.equals(name(s))).findFirst().orElseThrow().errorMessage();}
 /** The batch after a CHECK_IF is built inside the Robot-result transaction; a step that can no longer be prepared must not lose that result. */
 @Test void aRobotStepThatCanNoLongerBePreparedAfterACheckIfFailsWithoutLosingTheRobotResult(){
  var id=started(waitStep("Chờ"),check("Kiểm tra","duration_seconds","EQ",1,"CONTINUE","END"),move("Tới cửa"),waitStep("Không chạy"));
  assertThat(sent(id)).as("the first batch stops before the CHECK_IF").hasSize(1);
  removeDoor(); // validated at start, gone by the time the CHECK_IF branch is sent
  robotResult(id,last(id),true,null); // still committed and ACCEPTED
  assertThat(missionStatus(id)).isEqualTo("FAILED");assertThat(sent(id)).hasSize(1);
  assertThat(stepStatus(id)).containsExactly(entry("Chờ","COMPLETED"),entry("Kiểm tra","COMPLETED"),entry("Tới cửa","FAILED"),entry("Không chạy","SKIPPED"));
  assertThat(error(id,"Tới cửa")).contains("Endpoint");
 }
 @Test void aLaterStepThatCanNoLongerBePreparedEndsTheBatchAndFailsOnlyWhenReached(){
  var id=started(waitStep("Chờ"),check("Kiểm tra","duration_seconds","EQ",1,"CONTINUE","END"),waitStep("Chụp"),
   inTask(move("Tới cửa"),2,false),inTask(waitStep("Tuần tra tiếp"),3,true));
  removeDoor();
  robotResult(id,last(id),true,null);
  assertThat(sent(id)).extracting(GatewayCommand::getAction).as("the earlier step of the branch still goes to the Robot").containsExactly("WAIT","WAIT");
  assertThat(stepStatus(id)).containsEntry("Chụp","QUEUED").containsEntry("Tới cửa","PENDING");
  robotResult(id,last(id),true,null);
  assertThat(stepStatus(id)).containsEntry("Tới cửa","FAILED").containsEntry("Tuần tra tiếp","QUEUED");
  assertThat(missionStatus(id)).as("the failed Task is optional").isEqualTo("RUNNING");
  robotResult(id,last(id),true,null);
  assertThat(missionStatus(id)).isEqualTo("COMPLETED");assertThat(taskStatus(id).values()).containsExactly("COMPLETED","FAILED","COMPLETED");
 }
 @Test void cancelDuringAnEarlierRobotStepCancelsTheQueuedOnes(){
  var id=started(waitStep("Chờ 1"),waitStep("Chờ 2"));
  var first=sent(id).getFirst();deliver(first);
  execution.cancel(owner,id,"dừng");assertThat(missionStatus(id)).isEqualTo("CANCEL_REQUESTED");
  assertThat(sent(id)).allMatch(c->cancels.pending(c.getCommandId()));
  report(id,first,true,null);
  assertThat(missionStatus(id)).isEqualTo("CANCELLED");assertThat(sent(id)).hasSize(2);
  assertThat(stepStatus(id)).containsExactly(entry("Chờ 1","COMPLETED"),entry("Chờ 2","CANCELLED"));
 }
 @Test void startValidatesEveryStepBeforeAnythingRuns(){
  // RECEIVE_COMMAND has no execution handler (DOCK now has one: a navigation to a CHARGER/PARK Endpoint).
  var unsupported=mission(log("Ghi"),step("Nhận lệnh","COMMUNICATE","RECEIVE_COMMAND",Map.of("input_type","TEXT")));
  assertThatThrownBy(()->execution.start(owner,unsupported)).isInstanceOfSatisfying(com.hsmibot.common.api.ApiException.class,e->{
   assertThat(e.code()).isEqualTo("WORKFLOW_ACTION_NOT_EXECUTABLE");assertThat(e.getMessage()).contains("Nhận lệnh");});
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
 @Test void waitAfterMoveAddsItsOwnBudgetOntoTheEarlierCommand(){
  settings.setRetrySeconds(5);
  var id=started(move("Tới cửa"),waitStep("Chờ"));
  var batch=sent(id);
  assertThat(batch).extracting(GatewayCommand::getAction).containsExactly("MOVE_TO_POINT","WAIT");
  var move=batch.get(0);var wait=batch.get(1);
  assertThat(Duration.between(move.getCreatedAt(),move.getExpiresAt())).as("MOVE_TO_POINT only reserves the 60s ACK wait").isEqualTo(Duration.ofSeconds(60+com.hsmibot.mission.execution.MissionExecutionService.DELIVERY_SLACK_SECONDS));
  assertThat(Duration.between(move.getExpiresAt(),wait.getExpiresAt())).isEqualTo(Duration.ofSeconds(10+com.hsmibot.mission.execution.MissionExecutionService.DELIVERY_SLACK_SECONDS));
  assertThat(publish(wait).path("input").path("duration_seconds").asInt()).isEqualTo(1);
 }
 @Test void navigationStepsTravelInTheWorkflowMessageWithoutALease(){
  var id=started(move("Tới cửa"),log("Đến nơi"),move("Quay lại"));
  assertThat(sent(id)).hasSize(2);
  var message=json.readTree(mqtt.prepare(id).payload());
  for(var command:message.path("commands")){
   assertThat(command.path("action").asText()).isEqualTo("MOVE_TO_POINT");
   assertThat(command.path("input").toString()).isEqualTo("{\"x\":1.4,\"y\":2.0,\"yaw\":0.5,\"timeout_seconds\":30,\"frame_id\":\"map\",\"max_speed\":0.2,\"max_angular\":0.5}");
  }
  var first=sent(id).getFirst();var second=last(id);
  assertThat(second.getExpiresAt()).as("the queued step waits for the first").isAfter(first.getExpiresAt());
  // After COMMAND_ACK nothing is resent, even once the retry window has passed.
  for(var c:sent(id)){
   Long stepId=new TransactionTemplate(manager).execute(tx->commands.findById(c.getCommandId()).orElseThrow().getMissionStep().getMissionStepId());
   var ack=json.createObjectNode().put("schemaVersion",2).put("type","COMMAND_ACK").put("robotId","hsmibot").put("commandId",c.getCommandId())
    .put("missionId",id).put("missionStepId",stepId).put("status","RECEIVED");
   assertThat(mqtt.receive(contract.parse(ack.toString().getBytes(),"COMMAND_ACK"))).isNull();
  }
  new TransactionTemplate(manager).executeWithoutResult(tx->commands.forMission(id).forEach(c->c.setDeliveredAt(LocalDateTime.now(ZoneOffset.UTC).minusMinutes(1))));
  assertThat(mqtt.prepare(id)).isNull();
  assertThat(sent(id)).extracting(GatewayCommand::getStatus).containsOnly("RECEIVED");
  report(id,first,true,null);
  assertThat(stepStatus(id)).containsExactly(entry("Tới cửa","COMPLETED"),entry("Đến nơi","COMPLETED"),entry("Quay lại","DISPATCHED"));
  report(id,second,true,null);
  assertThat(missionStatus(id)).isEqualTo("COMPLETED");
 }
 static Spec longMove(String name){return new Spec(1,true,name,"NAVIGATE","MOVE_TO_POINT",Map.of("schemaVersion",1,"endpointKey","EP_DOOR"),600);}
 void commandAck(Long id,GatewayCommand c){
  Long stepId=new TransactionTemplate(manager).execute(tx->commands.findById(c.getCommandId()).orElseThrow().getMissionStep().getMissionStepId());
  var ack=json.createObjectNode().put("schemaVersion",2).put("type","COMMAND_ACK").put("robotId","hsmibot").put("commandId",c.getCommandId())
   .put("missionId",id).put("missionStepId",stepId).put("status","RECEIVED");
  assertThat(mqtt.receive(contract.parse(ack.toString().getBytes(),"COMMAND_ACK"))).isNull();
 }
 /** T02: MOVE_TO_POINT -> WAIT -> MOVE_TO_POINT, one WORKFLOW message, results strictly in order. */
 @Test void moveWaitMoveGoesOutOnceAndCompletesOnlyThroughOrderedResults(){
  settings.setRetrySeconds(5);
  var id=started(longMove("Đi A"),waitStep("Chờ"),longMove("Đi B"));
  var batch=sent(id);
  assertThat(batch).extracting(GatewayCommand::getAction).containsExactly("MOVE_TO_POINT","WAIT","MOVE_TO_POINT");
  var a=batch.get(0);var w=batch.get(1);var b=batch.get(2);
  assertThat(Duration.between(a.getCreatedAt(),a.getExpiresAt())).as("COMMAND_ACK window, not the Nav2 deadline").isEqualTo(Duration.ofSeconds(60+com.hsmibot.mission.execution.MissionExecutionService.DELIVERY_SLACK_SECONDS));
  var message=json.readTree(mqtt.prepare(id).payload());assertThat(mqtt.prepare(id)).as("one WORKFLOW message").isNull();
  assertThat(message.path("type").asText()).isEqualTo("WORKFLOW");
  assertThat(message.path("commands")).extracting(n->n.path("action").asText()).containsExactly("MOVE_TO_POINT","WAIT","MOVE_TO_POINT");
  assertThat(message.path("commands").get(0).path("input").path("timeout_seconds").asInt()).isEqualTo(600);
  assertThat(message.path("commands").get(2).path("input").path("timeout_seconds").asInt()).isEqualTo(600);
  assertThat(message.path("commands").get(0).path("expiresAt").asText()).isEqualTo(a.getExpiresAt().atZone(ZoneOffset.UTC).toInstant().toString());
  for(var c:batch)commandAck(id,c);
  // A long Nav2 run passes every ACK deadline: accepted moves and the steps queued behind them never expire.
  // Time moves on; stored deadlines are not rewritten (PostgreSQL forbids that for the test, as for any client).
  var originalWait=w.getExpiresAt();
  clock.advance(Duration.ofSeconds(300+2L*com.hsmibot.mission.execution.MissionExecutionService.DELIVERY_SLACK_SECONDS));
  assertThat(mqtt.prepare(id)).isNull();
  assertThat(missionStatus(id)).isEqualTo("RUNNING");assertThat(sent(id)).extracting(GatewayCommand::getStatus).containsOnly("RECEIVED");
  assertThat(stepStatus(id)).containsExactly(entry("Đi A","DISPATCHED"),entry("Chờ","DISPATCHED"),entry("Đi B","DISPATCHED"));
  report(id,a,true,null);
  assertThat(stepStatus(id)).as("step 2 is never settled before its own result").containsExactly(entry("Đi A","COMPLETED"),entry("Chờ","DISPATCHED"),entry("Đi B","DISPATCHED"));
  assertThat(mqtt.prepare(id)).as("the WAIT behind the finished move gets a fresh budget, not an expiry").isNull();
  var extended=commands.findById(w.getCommandId()).orElseThrow().getExpiresAt();
  assertThat(extended).as("only extended forward, from the Backend clock").isAfter(originalWait).isAfter(LocalDateTime.ofInstant(clock.instant(),ZoneOffset.UTC));
  assertThat(missionStatus(id)).isEqualTo("RUNNING");
  report(id,w,true,null);
  assertThat(stepStatus(id)).containsEntry("Chờ","COMPLETED").containsEntry("Đi B","DISPATCHED");
  report(id,b,true,null);
  assertThat(missionStatus(id)).isEqualTo("COMPLETED");
  report(id,b,true,null); // duplicate STEP_RESULT: same ACK, nothing changes
  assertThat(missionStatus(id)).isEqualTo("COMPLETED");
  var stepId=new TransactionTemplate(manager).execute(tx->commands.findById(b.getCommandId()).orElseThrow().getMissionStep().getMissionStepId());
  var conflicting=json.createObjectNode().put("schemaVersion",2).put("type","STEP_RESULT").put("robotId","hsmibot").put("commandId",b.getCommandId())
   .put("missionId",id).put("missionStepId",stepId).put("status","FAILED").putNull("output").put("error","NAV2_EXECUTION_FAILED");
  assertThatThrownBy(()->mqtt.receive(contract.parse(conflicting.toString().getBytes(),"STEP_RESULT")))
   .isInstanceOfSatisfying(com.hsmibot.common.api.ApiException.class,e->assertThat(e.code()).isEqualTo("MQTT_RESULT_CONFLICT"));
  assertThat(missionStatus(id)).isEqualTo("COMPLETED");
 }
 @Test void aNavigationTimeoutInTheFirstMoveFailsTheMissionAndSkipsTheRest(){
  var id=started(longMove("Đi A"),waitStep("Chờ"),longMove("Đi B"));
  var a=sent(id).get(0);deliver(a);
  report(id,a,false,"NAVIGATION_EXECUTION_TIMEOUT");
  assertThat(missionStatus(id)).isEqualTo("FAILED");
  assertThat(stepStatus(id)).containsExactly(entry("Đi A","FAILED"),entry("Chờ","SKIPPED"),entry("Đi B","SKIPPED"));
  assertThat(error(id,"Đi A")).isEqualTo("NAVIGATION_EXECUTION_TIMEOUT");
  assertThat(sent(id).subList(1,3)).as("the Robot is told to drop the queued steps").allMatch(c->cancels.pending(c.getCommandId()));
 }
 @Test void cancelDuringTheSecondMoveEndsCancelledOnlyOnCanceledByBackend(){
  var id=started(longMove("Đi A"),waitStep("Chờ"),longMove("Đi B"));
  var batch=sent(id);deliver(batch.get(0));
  report(id,batch.get(0),true,null);report(id,batch.get(1),true,null);
  execution.cancel(owner,id,"dừng");
  assertThat(missionStatus(id)).isEqualTo("CANCEL_REQUESTED");assertThat(cancels.pending(batch.get(2).getCommandId())).isTrue();
  report(id,batch.get(2),false,com.hsmibot.workflow.mqtt.MqttContract.CANCELED_BY_BACKEND);
  assertThat(missionStatus(id)).isEqualTo("CANCELLED");
  assertThat(stepStatus(id)).containsExactly(entry("Đi A","COMPLETED"),entry("Chờ","COMPLETED"),entry("Đi B","CANCELLED"));
 }
 @Test void navigationDoesNotNeedSyncNowAndUsesTheCurrentEndpoint(){
  new TransactionTemplate(manager).executeWithoutResult(tx->endpoints.findAll().stream().filter(e->"EP_DOOR".equals(e.getEndpointKey())&&e.getMap().getHouse().getHouseId().equals(house))
   .forEach(e->e.setPositionX(new BigDecimal("2.5"))));
  var id=started(move("Tới cửa"));
  assertThat(json.readTree(mqtt.prepare(id).payload()).path("commands").get(0).path("input").path("x").asDouble()).isEqualTo(2.5);
 }
 @Test void aSeededNavigationRetryCountIsIgnoredLikeBeforeButWaitStillRequiresZero(){
  var nav=workflow(move("Tới cửa"));var wait=workflow(waitStep("Chờ"));
  new TransactionTemplate(manager).executeWithoutResult(tx->definitions.findAll().stream()
   .filter(d->List.of(nav,wait).contains(d.getWorkflowTask().getWorkflow().getWorkflowId())).forEach(d->d.setRetryCount(1)));
  var id=service.create(owner,house,new MissionDtos.Create(robot,"Nav","MANUAL",null,null,nav)).id();
  execution.start(owner,id);
  assertThat(missionStatus(id)).isEqualTo("RUNNING");assertThat(sent(id)).hasSize(1);
  execution.cancel(owner,id,null);
  var waiting=service.create(owner,house,new MissionDtos.Create(robot,"Wait","MANUAL",null,null,wait)).id();
  assertThatThrownBy(()->execution.start(owner,waiting)).hasMessageContaining("retry");
 }
 @Test void anUnsentCommandThatExpiresCancelsTheMissionThroughTheOutbox(){
  var id=started(log("Ghi"),move("Tới cửa"));
  var c=last(id);
  pastDeadline(c,1);
  assertThat(mqtt.prepare(id)).isNull();
  assertThat(missionStatus(id)).isEqualTo("CANCELLED");
  assertThat(commands.findById(c.getCommandId()).orElseThrow().getStatus()).isEqualTo("EXPIRED");
 }
 @Test void stepTypeCatalogReportsInstalledHandlersAndOwners() throws Exception{
  var body=json.readTree(mvc.perform(get("/api/step-types").with(jwt().jwt(j->j.subject(owner.toString())))).andExpect(status().isOk())
   .andReturn().getResponse().getContentAsString()).path("data");
  var executable=new TreeMap<String,Boolean>();var owners=new HashMap<String,String>();
  for(var type:body)for(var action:type.path("actions")){executable.put(action.path("action").asText(),action.path("executable").asBoolean());owners.put(action.path("action").asText(),action.path("owner").asText());}
  assertThat(executable).hasSize(11).doesNotContainKey("CAPTURE_MEDIA");
  assertThat(executable.entrySet().stream().filter(Map.Entry::getValue).map(Map.Entry::getKey)).containsExactlyInAnyOrder("MOVE_TO_POINT","PATROL_ZONE","DOCK","WAIT","CHECK_IF","PUSH_ALERT","LOG_EVENT",
   "READ_ENVIRONMENT","ANALYZE_VISION","PLAY_AUDIO");
  assertThat(owners).containsEntry("CHECK_IF","BACKEND").containsEntry("WAIT","ROBOT").containsEntry("PUSH_ALERT","BACKEND").containsEntry("MOVE_TO_POINT","ROBOT").containsEntry("PATROL_ZONE","ROBOT");
 }

 static Spec environment(String name){return step(name,"SENSE_AND_DETECT","READ_ENVIRONMENT",Map.of("schemaVersion",1,"sensors",List.of("SMOKE","TEMPERATURE"),"durationSeconds",5,"sampleIntervalMs",500));}
 /** Delivers the robot command through the WAIT outbox and answers it with the given success output. */
 tools.jackson.databind.JsonNode sense(Long id,GatewayCommand c,tools.jackson.databind.node.ObjectNode output){
  var sent=publish(c);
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
  var c=last(id);var input=publish(c).path("input");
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
  mvc.perform(multipart("/api/gateway/robots/{robotId}/media/{mediaId}/upload",robot,mediaId)
    .file(new MockMultipartFile("file","capture",mime,new byte[48211])).header("X-Robot-Gateway-Key","capture-test-key"))
   .andExpect(status().isOk()).andExpect(jsonPath("$.data.id").value(mediaId)).andExpect(jsonPath("$.data.uploadStatus").value("AVAILABLE"));
 }
 @Test void captureSnapshotReservesStepMediaAndCompletesOnlyForThatMedia() throws Exception {
  var id=started(step("Chụp","EXECUTE_ACTION","CAPTURE_MEDIA",Map.of("schemaVersion",1,"mode","SNAPSHOT")));
  var c=last(id);var input=publish(c).path("input");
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
  verify(storage,times(1)).stage(anyString(),any(),anyLong());
  verify(storage,times(1)).publish(anyString(),anyString(),any());
  mvc.perform(get("/api/media/{id}/download-url",mediaId).with(jwt().jwt(j->j.subject(owner.toString()))))
   .andExpect(status().isGone());
  mediaService.delete(owner,mediaId);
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
  assertThat(stored.getMimeType()).isEqualTo("video/webm");assertThat(stored.getFileName()).isEqualTo("capture.mp4");assertThat(stored.getDuration()).isEqualTo(5);
  for(var bad:List.<Map<String,Object>>of(Map.of("mode","STREAM"),Map.of("mode","VIDEO","durationSeconds",16),
    Map.of("mode","SNAPSHOT","durationSeconds",3),Map.of("mode","SNAPSHOT","storage_required",true))){
   var m=mission(step("Quay","EXECUTE_ACTION","CAPTURE_MEDIA",bad));
   assertThatThrownBy(()->execution.start(owner,m)).as(bad.toString()).hasMessageContaining("Quay");execution.cancel(owner,m,null);
  }
 }
 @Test void mediaIsReservedOnceWhenTheWorkflowIsSent(){
  long before=media.count();
  var rejected=mission(step("Chụp","EXECUTE_ACTION","CAPTURE_MEDIA",Map.of("schemaVersion",1,"mode","SNAPSHOT")),step("Còi","EXECUTE_ACTION","PLAY_AUDIO",Map.of("schemaVersion",1,"mode","SIREN")));
  assertThatThrownBy(()->execution.start(owner,rejected)).hasMessageContaining("Còi");
  assertThat(media.count()).as("a rejected start reserves nothing").isEqualTo(before);
  execution.cancel(owner,rejected,null);
  var id=started(environment("Đọc khói"),step("Chụp","EXECUTE_ACTION","CAPTURE_MEDIA",Map.of("schemaVersion",1,"mode","SNAPSHOT")));
  assertThat(media.count()).isEqualTo(before+1);
  sense(id,sent(id).getFirst(),readings(10));
  assertThat(media.count()).isEqualTo(before+1);
 }
 @Test void captureUploadFailureCommitsAndTheSameMediaCanBeRetried() throws Exception {
  var id=started(step("Quay","EXECUTE_ACTION","CAPTURE_MEDIA",Map.of("mode","VIDEO")));
  var c=last(id);long mediaId=contract.captureMediaId(c);
  doThrow(new java.io.IOException("disk failure")).when(storage).stage(anyString(),any(),anyLong());
  mvc.perform(multipart("/api/gateway/robots/{robotId}/media/{mediaId}/upload",robot,mediaId)
    .file(new MockMultipartFile("file","capture.webm","video/webm",new byte[48211])).header("X-Robot-Gateway-Key","capture-test-key"))
   .andExpect(status().isBadGateway()).andExpect(jsonPath("$.code").value("MEDIA_STORAGE_UPLOAD_FAILED"));
  var failed=media.findById(mediaId).orElseThrow();
  assertThat(failed.getUploadStatus()).isEqualTo("PENDING");
  assertThat(ledgerJdbc.queryForObject("select count(*) from media_storage_operation where media_id=? and status='ABORTED'",Long.class,mediaId)).isEqualTo(1);
  reset(storage);configureStorage();
  upload(mediaId,"video/webm");
  assertThat(ledgerJdbc.queryForObject("select count(*) from media_storage_operation where media_id=? and status='FINALIZED'",Long.class,mediaId)).isEqualTo(1);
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
  verify(storage,never()).stage(anyString(),any(),anyLong());
  verify(storage,never()).publish(anyString(),anyString(),any());
  upload(mediaId,"image/jpeg");
  Long member=new TransactionTemplate(manager).execute(tx->{
   var a=new Account();a.setEmail(UUID.randomUUID()+"@example.com");a.setFullName("Fixture member");a.setStatus(AccountStatus.ACTIVE);a.setEmailVerifiedAt(Instant.now());accounts.saveAndFlush(a);
   var hm=new HouseMember();hm.setHouse(houses.findById(house).orElseThrow());hm.setAccount(a);hm.setRole(MemberRole.MEMBER);hm.setStatus(MemberStatus.ACTIVE);hm.setDisplayName("Member");members.save(hm);return a.getAccountId();
  });
  mvc.perform(get("/api/media/{id}/download-url",mediaId).with(jwt().jwt(j->j.subject(member.toString()))))
   .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("HOUSE_POLICY_DENIED"));
  mvc.perform(get("/api/media/{id}/content",mediaId).with(jwt().jwt(j->j.subject(member.toString())))).andExpect(status().isForbidden());
  mvc.perform(get("/api/media/{id}/download-url",mediaId)).andExpect(status().isUnauthorized());
  verify(storage,never()).open(anyString());
 }
 @Test void concurrentUploadRetriesWriteStorageOnlyOnce() throws Exception {
  var id=started(step("Chụp","EXECUTE_ACTION","CAPTURE_MEDIA",Map.of("mode","SNAPSHOT")));
  long mediaId=contract.captureMediaId(last(id));
  var entered=new java.util.concurrent.CountDownLatch(1);var release=new java.util.concurrent.CountDownLatch(1);
  doAnswer(call->{
   String token=call.getArgument(0);byte[] bytes=((java.io.InputStream)call.getArgument(1)).readAllBytes();
   stagedObjects.put(token,bytes);entered.countDown();assertThat(release.await(5,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
   return new MediaStorage.StagedObject(token,bytes.length,hash(bytes));
  }).when(storage).stage(anyString(),any(),anyLong());
  var pool=java.util.concurrent.Executors.newFixedThreadPool(2);
  try {
   java.util.concurrent.Callable<Integer> request=()->mvc.perform(multipart("/api/gateway/robots/{robotId}/media/{mediaId}/upload",robot,mediaId)
    .file(new MockMultipartFile("file","capture.jpg","image/jpeg",new byte[48211])).header("X-Robot-Gateway-Key","capture-test-key"))
    .andReturn().getResponse().getStatus();
   var first=pool.submit(request);assertThat(entered.await(5,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
   var second=pool.submit(request);release.countDown();
   assertThat(first.get(10,java.util.concurrent.TimeUnit.SECONDS)).isEqualTo(200);assertThat(second.get(10,java.util.concurrent.TimeUnit.SECONDS)).isEqualTo(200);
  } finally {release.countDown();pool.shutdownNow();}
  verify(storage,times(1)).publish(anyString(),anyString(),any());
  assertThat(ledgerJdbc.queryForObject("select count(*) from media_storage_operation where media_id=? and status='FINALIZED'",Long.class,mediaId)).isEqualTo(1);
 }
 @Test void missingLocalObjectReturns404AndCommitsMissingMetadata() throws Exception {
  var id=started(step("Chụp","EXECUTE_ACTION","CAPTURE_MEDIA",Map.of("mode","SNAPSHOT")));
  long mediaId=contract.captureMediaId(last(id));
  upload(mediaId,"image/jpeg");
  when(storage.exists(anyString())).thenReturn(false);
  mvc.perform(get("/api/media/{id}/content",mediaId).with(jwt().jwt(j->j.subject(owner.toString()))))
   .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("MEDIA_MISSING"));
  assertThat(media.findById(mediaId).orElseThrow().getUploadStatus()).isEqualTo("MISSING");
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
 /** Moves the Backend clock past this command's stored deadline instead of rewriting the row (PostgreSQL forbids that). */
 void pastDeadline(GatewayCommand c,long seconds){
  var stored=commands.findById(c.getCommandId()).orElseThrow().getExpiresAt();
  clock.advance(java.time.Duration.between(java.time.LocalDateTime.ofInstant(clock.instant(),java.time.ZoneOffset.UTC),stored).plusSeconds(seconds));
 }
}
