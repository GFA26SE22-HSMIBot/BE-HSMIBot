package com.hsmibot.mission;

import com.hsmibot.account.entity.*;
import com.hsmibot.account.repository.AccountRepository;
import com.hsmibot.alert.repository.AlertRepository;
import com.hsmibot.face.entity.*;
import com.hsmibot.face.recognition.FaceAiClient;
import com.hsmibot.face.recognition.FaceEvidenceAnalysisWorker;
import com.hsmibot.face.repository.*;
import com.hsmibot.house.entity.*;
import com.hsmibot.house.repository.*;
import com.hsmibot.mapping.entity.RobotMap;
import com.hsmibot.mapping.repository.MapRepository;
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
import java.util.concurrent.ConcurrentHashMap;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Offline E2E of DETECT_PERSON + onDetect: Backend command -> mock Robot BEST_SHOT upload -> STEP_RESULT evidence ->
 * Backend face recognition (mock AI service, real gallery/decision/workflow code) -> CHECK_IF -> PUSH_ALERT.
 */
// Analysis is enabled (onDetect requires it); poll-ms of a day leaves only the immediate first poll, which fixture()
// waits out, so the tests drive the worker themselves.
@SpringBootTest(properties={"app.robot.mqtt.enabled=false","app.schedule.enabled=false","app.auth.allow-account-header=false",
    "app.robot.gateway.shared-secret=evidence-test-key","app.face.analysis.enabled=true","app.face.analysis.poll-ms=86400000"})
@AutoConfigureMockMvc @ActiveProfiles("test")
class MissionPersonEvidenceIntegrationTest {
 @Autowired AccountRepository accounts; @Autowired HouseRepository houses; @Autowired HouseMemberRepository members;
 @Autowired RobotRepository robots; @Autowired MapRepository maps;
 @Autowired WorkflowRepository workflows; @Autowired WorkflowTaskRepository tasks; @Autowired TaskStepRepository definitions;
 @Autowired GatewayCommandRepository commands; @Autowired MissionEventRepository events; @Autowired com.hsmibot.media.repository.MediaRepository media;
 @Autowired AlertRepository alerts; @Autowired com.hsmibot.alert.repository.AlertEvidenceRepository evidenceRepo; @Autowired FaceProfileRepository profiles; @Autowired FaceImageRepository faceImages;
 @Autowired FaceEmbeddingRepository embeddings; @Autowired com.hsmibot.mission.repository.MissionStepRepository missionSteps;
 @Autowired MissionService service; @Autowired MissionExecutionService execution; @Autowired MqttCommandService mqtt;
 @Autowired MqttContract contract; @Autowired MqttSettings settings; @Autowired MqttCancelPublisher cancels; @Autowired JsonMapper json;
 @Autowired MockMvc mvc; @Autowired PlatformTransactionManager manager; @Autowired FaceEvidenceAnalysisWorker worker;
 @MockitoBean MqttWire wire;
 @MockitoBean MediaStorage storage;
 @MockitoBean com.hsmibot.face.service.PrivateFaceStorage faceFiles;
 @MockitoBean FaceAiClient ai;
 @Autowired @org.springframework.beans.factory.annotation.Qualifier("faceAnalysisScheduler") org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler poller;
 static final String FP1="0123456789abcdef01234567", FP2="fedcba9876543210fedcba98";
 static final Map<String,Object> ON_DETECT=Map.of("captureEvidence",true,"captureMode","BEST_SHOT","durationSeconds",4,"maxImages",3,"upload",true);
 final Map<String,byte[]> stored=new ConcurrentHashMap<>();
 final Map<String,byte[]> stagedObjects=new ConcurrentHashMap<>();
 String fingerprint=FP1;
 Long owner,house,robot,profile,galleryImage;

 /** The poller's single thread finishes its first poll before this no-op runs; the next poll is a day away. */
 void awaitFirstPoll(){try{poller.getScheduledExecutor().submit(()->{}).get(30,java.util.concurrent.TimeUnit.SECONDS);}catch(Exception e){throw new IllegalStateException(e);}}

 @BeforeEach void fixture() throws Exception {
  awaitFirstPoll();
  new TransactionTemplate(manager).executeWithoutResult(tx->{
   var a=new Account();a.setEmail(UUID.randomUUID()+"@example.com");a.setFullName("Fixture owner");a.setStatus(AccountStatus.ACTIVE);a.setEmailVerifiedAt(Instant.now());owner=accounts.saveAndFlush(a).getAccountId();
   var h=new House();h.setOwnerAccount(a);h.setHouseName("Fixture house");h.setStatus("ACTIVE");house=houses.saveAndFlush(h).getHouseId();
   var member=new HouseMember();member.setHouse(h);member.setAccount(a);member.setRole(MemberRole.OWNER);member.setStatus(MemberStatus.ACTIVE);member.setDisplayName("Owner");members.save(member);
   var m=new RobotMap();m.setHouse(h);m.setMapName("Classroom");m.setStatus("READY");m.setRobotMapKey("map_"+UUID.randomUUID());m.setFrameId("map");m.setImageSha256("a".repeat(64));
   m.setResolution(BigDecimal.ONE);m.setOriginX(BigDecimal.ZERO);m.setOriginY(BigDecimal.ZERO);m.setWidth(20);m.setHeight(20);
   m.setOriginYaw(BigDecimal.ZERO);m.setBundleKey(UUID.randomUUID().toString());maps.saveAndFlush(m);
   var r=new Robot();r.setHouse(h);r.setStatus("OFFLINE");r.setSerialNumber(UUID.randomUUID().toString());houses.findById(house).ifPresent(x->{x.setActiveMapId(m.getMapId());houses.saveAndFlush(x);});robot=robots.saveAndFlush(r).getRobotId();
   // The registered gallery: one ACTIVE profile with one stored image of "Anna" (the Owner member).
   var p=new FaceProfile();p.setHouseMember(member);p.setStatus(FaceStatus.ACTIVE);p.setCreatedAt(LocalDateTime.now());p.setUpdatedAt(LocalDateTime.now());profile=profiles.saveAndFlush(p).getFaceProfileId();
   var i=new FaceImage();i.setProfile(p);i.setStorageKey("gallery-"+UUID.randomUUID());i.setContentType("image/jpeg");i.setSizeBytes(1);i.setWidth(200);i.setHeight(200);
   i.setStatus(ImageStatus.AVAILABLE);i.setUploadedBy(a);i.setCreatedAt(LocalDateTime.now());i.setUpdatedAt(LocalDateTime.now());galleryImage=faceImages.saveAndFlush(i).getImageId();
   when(faceFiles.read(i.getStorageKey())).thenReturn(new byte[]{'a'});
  });
  settings.setEnabled(true);settings.setRobotDatabaseId(robot);
  when(wire.ready()).thenReturn(true);
  configureStorage();
  // First byte selects what the (mocked) Python service sees: a=registered Anna, A=Anna on camera, S=stranger, N=no face, M=two faces.
  when(ai.analyze(any(),anyString())).thenAnswer(call->analysis(((byte[])call.getArgument(0))[0]));
 }
 void configureStorage() throws Exception {
  stagedObjects.clear();stored.clear();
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
   byte[] existing=stored.putIfAbsent(key,bytes);
   if(existing!=null && !Arrays.equals(existing,bytes))throw new java.nio.file.FileAlreadyExistsException(key);
   return new MediaStorage.StoredObject(key,type,bytes.length,hash(bytes));});
  when(storage.inspect(anyString(),anyString())).thenAnswer(call->{String key=call.getArgument(0),type=call.getArgument(1);byte[] bytes=stored.get(key);
   if(bytes==null)throw new java.nio.file.NoSuchFileException(key);return new MediaStorage.StoredObject(key,type,bytes.length,hash(bytes));});
  when(storage.inspectForDelete(anyString(),anyString())).thenAnswer(call->{String key=call.getArgument(0),type=call.getArgument(1);byte[] bytes=stored.get(key);
   if(bytes==null)throw new java.nio.file.NoSuchFileException(key);
   return new MediaStorage.DeleteEvidence(new MediaStorage.StoredObject(key,type,bytes.length,hash(bytes)),0,0,"test");});
  when(storage.exists(anyString())).thenAnswer(call->stored.containsKey((String)call.getArgument(0)));
  when(storage.open(anyString())).thenAnswer(call->{String key=call.getArgument(0);byte[] bytes=stored.get(key);
   if(bytes==null)throw new java.nio.file.NoSuchFileException(key);return new java.io.ByteArrayInputStream(bytes);});
  doAnswer(call->{stagedObjects.remove((String)call.getArgument(0));return null;}).when(storage).cleanup(anyString());
  doAnswer(call->{stored.remove((String)call.getArgument(0));return null;}).when(storage).delete(anyString());
 }
 private static String hash(byte[] bytes) throws Exception {return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes));}
 @AfterEach void disable(){settings.setEnabled(false);}

 static float[] axis(int i,double c){var v=new float[512];v[i]=(float)c;v[511]=(float)Math.sqrt(1-c*c);return v;}
 FaceAiClient.Face face(float[] v){return new FaceAiClient.Face(List.of(100,60,140,140),0.9,true,0.8,List.of(),v);}
 FaceAiClient.Analysis analysis(byte kind){
  var faces=switch(kind){
   case 'a'->List.of(face(axis(0,1)));
   case 'A'->List.of(face(axis(0,0.8)));
   case 'S'->List.of(face(axis(9,1)));
   case 'M'->List.of(face(axis(0,0.8)),face(axis(9,1)));
   default->List.<FaceAiClient.Face>of();
  };
  return new FaceAiClient.Analysis(fingerprint,640,480,faces);
 }

 record Spec(String name,String type,String action,Map<String,Object> config,int timeout){}
 static Spec vision(Map<String,Object> config){return new Spec("Có người?","SENSE_AND_DETECT","ANALYZE_VISION",config,15);}
 static Spec detect(){return vision(Map.of("schemaVersion",1,"mode","PERSON_DETECTION","minConfidence",0.5,"onDetect",ON_DETECT));}
 static Spec strangerCheck(){return new Spec("Người lạ?","CONDITION","CHECK_IF",Map.of("schemaVersion",1,"leftOperand","recognition_status","operator","EQ","rightOperand","UNKNOWN","onTrue","Báo người lạ","onFalse","END"),120);}
 static Spec strangerAlert(){return new Spec("Báo người lạ","NOTIFY","PUSH_ALERT",Map.of("schemaVersion",1,"alertType","UNKNOWN_PERSON","severity","HIGH","message","Robot thấy người lạ.","recipientScope","HOUSE_MEMBERS"),120);}
 // Patrol with an inline branch: CONTINUE runs the steps right after the CHECK_IF, onFalse skips to where the patrol goes on.
 static Spec strangerBranch(){return new Spec("Người lạ?","CONDITION","CHECK_IF",Map.of("schemaVersion",1,"leftOperand","recognition_status","operator","EQ","rightOperand","UNKNOWN","onTrue","CONTINUE","onFalse","Tuần tra tiếp"),120);}
 static Spec warn(){return new Spec("Cảnh báo bằng loa","EXECUTE_ACTION","PLAY_AUDIO",Map.of("schemaVersion",1,"mode","TTS","content","Bạn đang ở khu vực được giám sát."),30);}
 static Spec patrolOn(){return new Spec("Tuần tra tiếp","CONDITION","WAIT",Map.of("schemaVersion",1,"durationSeconds",1),30);}

 Long mission(Spec... specs){
  var workflowId=new TransactionTemplate(manager).execute(tx->{
   var w=new Workflow();w.setHouse(houses.findById(house).orElseThrow());w.setWorkflowKey(UUID.randomUUID());w.setVersionNo(1);w.setWorkflowName("Evidence");w.setWorkflowType("PATROL");w.setStatus(WorkflowStatus.ACTIVE);w.setTemplate(false);w.setVariableContract(Map.of());w=workflows.saveAndFlush(w);
   var t=new WorkflowTask();t.setWorkflow(w);t.setSequenceNo(1);t.setTaskName("Task 1");t.setStatus(DefinitionStatus.ENABLED);t.setRequired(true);t=tasks.saveAndFlush(t);
   int seq=1;for(var s:specs){
    var d=new TaskStep();d.setWorkflowTask(t);d.setSequenceNo(seq++);d.setStepName(s.name());d.setStepType(s.type());d.setAction(s.action());d.setStatus(DefinitionStatus.ENABLED);
    d.setStaticConfig(new LinkedHashMap<>(s.config()));d.setInputContract(Map.of());d.setOutputMapping(Map.of());d.setTimeoutSeconds(s.timeout());d.setRetryCount(0);definitions.saveAndFlush(d);
   }
   return w.getWorkflowId();
  });
  return service.create(owner,house,new MissionDtos.Create(robot,"Evidence","MANUAL",null,null,workflowId)).id();
 }
 Long started(Spec... specs){var id=mission(specs);execution.start(owner,id);return id;}
 GatewayCommand command(Long id){return commands.forMission(id).getLast();}
 JsonNode input(GatewayCommand c){var p=mqtt.prepare(commands.missionId(c.getCommandId()).orElseThrow());assertThat(p).isNotNull();
  for(var cmd:json.readTree(p.payload()).path("commands"))if(cmd.path("commandId").asLong()==c.getCommandId())return cmd.path("input");
  throw new AssertionError("Command thiếu trong WORKFLOW");}
 Long stepId(GatewayCommand c){return new TransactionTemplate(manager).execute(tx->commands.findById(c.getCommandId()).orElseThrow().getMissionStep().getMissionStepId());}
 void upload(long mediaId,byte kind,int size) throws Exception {
  var bytes=new byte[size];bytes[0]=kind;
  mvc.perform(multipart("/api/gateway/robots/{robotId}/media/{mediaId}/upload",robot,mediaId)
    .file(new MockMultipartFile("file","evidence.jpg","image/jpeg",bytes)).header("X-Robot-Gateway-Key","evidence-test-key")).andExpect(status().isOk());
 }
 ObjectNode output(boolean detected){
  var out=json.createObjectNode().put("action","ANALYZE_VISION").put("mode","PERSON_DETECTION").put("detected",detected).put("count",detected?1:0);
  if(detected)out.put("max_confidence",0.88);else out.putNull("max_confidence");
  return out.putNull("recognition_status").putNull("person_id").putNull("unknown_person");
 }
 ObjectNode withEvidence(String faceStatus,long[] ids,int size){
  var out=output(true);var e=out.putObject("evidence").put("capture_mode","BEST_SHOT").put("face_status",faceStatus).put("frames",12);
  var list=e.putArray("media");for(long id:ids)list.addObject().put("media_id",id).put("size_bytes",size).put("face_count",1).put("face_score",0.81);
  return out;
 }
 ObjectNode result(Long id,GatewayCommand c,JsonNode output,String error){
  var n=json.createObjectNode().put("schemaVersion",2).put("type","STEP_RESULT").put("robotId","hsmibot").put("commandId",c.getCommandId())
   .put("missionId",id).put("missionStepId",stepId(c)).put("status",output!=null?"SUCCEEDED":"FAILED");
  if(output!=null){n.set("output",output);n.putNull("error");}else{n.putNull("output");n.put("error",error);}
  return n;
 }
 String receive(ObjectNode n){return mqtt.receive(contract.parse(n.toString().getBytes(),"STEP_RESULT"));}
 long[] ids(JsonNode input){var r=new long[input.path("on_detect").path("media_ids").size()];for(int i=0;i<r.length;i++)r[i]=input.path("on_detect").path("media_ids").get(i).asLong();return r;}
 MissionExecutionService.StepDetail step(Long id,String name){
  return execution.detail(owner,id).steps().stream().filter(s->name.equals(json.readTree(s.inputData()).path("name").asText())).findFirst().orElseThrow();
 }
 String missionStatus(Long id){return service.get(owner,id).status();}
 String uploadStatus(long mediaId){return new TransactionTemplate(manager).execute(tx->media.findById(mediaId).orElseThrow().getUploadStatus());}
 /** Retention follows the Backend recognition outcome, counted from the upload. */
 void retained(long mediaId,String cls,int days){
  var m=new TransactionTemplate(manager).execute(tx->media.findById(mediaId).orElseThrow());
  assertThat(m.getMediaSource()).isEqualTo("ROBOT_EVENT");assertThat(m.getRetentionClass()).isEqualTo(cls);
  assertThat(m.getExpiresAt()).isEqualTo(m.getUploadedAt().plusDays(days));
 }

 @Test void onDetectIsValidatedAndPlainPersonDetectionIsUnchanged(){
  for(var bad:List.<Map<String,Object>>of(Map.of("captureMode","BURST"),Map.of("maxImages",4),Map.of("durationSeconds",11),
    Map.of("upload",false),Map.of("captureEvidence",false),Map.of("frames",3))){
   var m=mission(vision(Map.of("schemaVersion",1,"mode","PERSON_DETECTION","onDetect",bad)));
   assertThatThrownBy(()->execution.start(owner,m)).as(bad.toString()).isInstanceOfSatisfying(com.hsmibot.common.api.ApiException.class,
    e->assertThat(e.code()).isEqualTo("WORKFLOW_STATIC_CONFIG_INVALID"));
   execution.cancel(owner,m,null);
  }
  var face=mission(vision(Map.of("schemaVersion",1,"mode","FACE_DETECTION","onDetect",ON_DETECT)));
  assertThatThrownBy(()->execution.start(owner,face)).isInstanceOfSatisfying(com.hsmibot.common.api.ApiException.class,e->assertThat(e.getMessage()).contains("PERSON_DETECTION"));
  execution.cancel(owner,face,null);
  long before=media.count();
  var id=started(vision(Map.of("schemaVersion",1,"mode","PERSON_DETECTION","minConfidence",0.5)));
  var c=command(id);var in=input(c);
  assertThat(in.has("on_detect")).isFalse();assertThat(media.count()).isEqualTo(before);
  assertThatThrownBy(()->receive(result(id,c,withEvidence("USABLE_FACE",new long[]{1},10),null))).as("evidence the command never asked for").isInstanceOf(com.hsmibot.common.api.ApiException.class);
  receive(result(id,c,output(true),null));
  assertThat(missionStatus(id)).isEqualTo("COMPLETED");
 }

 @Test void detectedPersonEvidenceIsRecognizedAsKnownBeforeTheWorkflowContinues() throws Exception {
  var id=started(detect(),strangerCheck(),strangerAlert());
  var c=command(id);var in=input(c);var ids=ids(in);
  assertThat(in.path("on_detect").toString()).isEqualTo("{\"capture_mode\":\"BEST_SHOT\",\"duration_seconds\":4,\"max_images\":3,\"media_ids\":["+ids[0]+","+ids[1]+","+ids[2]+"]}");
  assertThat(in.path("timeout_seconds").asInt()).isEqualTo(15);
  new TransactionTemplate(manager).executeWithoutResult(tx->{
   var gc=commands.findById(c.getCommandId()).orElseThrow();
   assertThat(Duration.between(gc.getCreatedAt(),gc.getExpiresAt()).toSeconds()).as("person wait + capture + upload + transit").isEqualTo(15+17+4+40+com.hsmibot.mission.execution.MissionExecutionService.DELIVERY_SLACK_SECONDS);
   for(long m:ids){var row=media.findById(m).orElseThrow();
    assertThat(row.getUploadStatus()).isEqualTo("PENDING");assertThat(row.getMissionEvent().getEventType()).isEqualTo("PERSON_EVIDENCE_CAPTURED");
    assertThat(row.getMissionEvent().getMissionStep().getMissionStepId()).isEqualTo(gc.getMissionStep().getMissionStepId());}
  });
  upload(ids[1],(byte)'A',51234);upload(ids[0],(byte)'A',49876);
  var robotResult=result(id,c,withEvidence("USABLE_FACE",new long[]{ids[1]},51234),null);
  ((tools.jackson.databind.node.ArrayNode)robotResult.path("output").path("evidence").path("media")).addObject().put("media_id",ids[0]).put("size_bytes",49876).put("face_count",1).put("face_score",0.7);
  assertThat(receive(robotResult)).contains("ACCEPTED");
  assertThat(step(id,"Có người?").status()).as("awaiting Backend recognition").isEqualTo("RUNNING");
  assertThat(missionStatus(id)).isEqualTo("RUNNING");assertThat(uploadStatus(ids[2])).isEqualTo("FAILED");
  verify(ai,never()).analyze(any(),anyString());
  long alertsBefore=alerts.count();
  assertThat(missionSteps.awaitingAnalysis(org.springframework.data.domain.PageRequest.of(0,100))).contains(stepId(c));
  assertThat(worker.analyze(stepId(c))).isTrue();
  var out=json.readTree(step(id,"Có người?").outputData());
  assertThat(out.path("recognition_status").asText()).isEqualTo("KNOWN");assertThat(out.path("person_id").asText()).isEqualTo(profile.toString());
  retained(ids[0],"KNOWN",3);retained(ids[1],"KNOWN",3);
  assertThat(out.path("unknown_person").asBoolean()).isFalse();
  assertThat(out.path("recognition").path("display_name").asText()).isEqualTo("Owner");
  assertThat(out.path("recognition").path("images").size()).isEqualTo(2);assertThat(out.path("recognition").path("calibrated").asBoolean()).isFalse();
  assertThat(out.path("evidence").path("media").size()).isEqualTo(2);
  assertThat(step(id,"Người lạ?").status()).isEqualTo("COMPLETED");assertThat(step(id,"Báo người lạ").status()).isEqualTo("SKIPPED");
  assertThat(missionStatus(id)).isEqualTo("COMPLETED");assertThat(alerts.count()).isEqualTo(alertsBefore);
  assertThat(embeddings.findByFaceImageIdInAndModelFingerprint(List.of(galleryImage),FP1)).singleElement().satisfies(e->assertThat(e.getStatus()).isEqualTo("READY"));
  // MQTT redelivery: ACKed again, never analyzed twice.
  assertThat(receive(robotResult)).contains("ACCEPTED");
  assertThat(worker.analyze(stepId(c))).isFalse();
  verify(ai,times(3)).analyze(any(),anyString()); // two evidence images + one gallery image, once each
 }

 @Test void aStrangerAlertsOnlyThroughTheWorkflowAndOnlyOnce() throws Exception {
  var id=started(detect(),strangerCheck(),strangerAlert());
  var c=command(id);var ids=ids(input(c));
  upload(ids[0],(byte)'S',40000);
  long alertsBefore=alerts.count();
  receive(result(id,c,withEvidence("USABLE_FACE",new long[]{ids[0]},40000),null));
  assertThat(alerts.count()).as("no alert before recognition").isEqualTo(alertsBefore);
  assertThat(worker.processPending()).as("the poller picks the waiting step").isGreaterThanOrEqualTo(1);
  assertThat(worker.analyze(stepId(c))).as("completed once").isFalse();
  var out=json.readTree(step(id,"Có người?").outputData());
  assertThat(out.path("recognition_status").asText()).isEqualTo("UNKNOWN");assertThat(out.path("unknown_person").asBoolean()).isTrue();
  retained(ids[0],"UNKNOWN",14);
  assertThat(step(id,"Báo người lạ").status()).isEqualTo("COMPLETED");assertThat(alerts.count()).isEqualTo(alertsBefore+1);
  var alertCreated = alerts.findAll().stream().filter(a -> "UNKNOWN_PERSON".equals(a.getAlertType())).reduce((first, second) -> second).orElseThrow();
  var alertEvidence = evidenceRepo.findByAlertAlertIdOrderBySortOrderAsc(alertCreated.getAlertId());
  assertThat(alertEvidence).hasSize(1);
  assertThat(alertEvidence.get(0).getMedia().getMediaId()).isEqualTo(ids[0]);
  assertThat(missionStatus(id)).isEqualTo("COMPLETED");
 }

 /** The batch the Robot is running ends at the CHECK_IF; the branch and the rest of the patrol follow as the next WORKFLOW message. */
 List<GatewayCommand> nextBatch(Long id,int sentBefore){
  var all=commands.forMission(id);var batch=all.subList(sentBefore,all.size());
  var message=json.readTree(mqtt.prepare(id).payload());
  assertThat(message.path("type").asText()).isEqualTo("WORKFLOW");
  assertThat(message.path("commands")).extracting(n->n.path("commandId").asLong()).containsExactlyElementsOf(batch.stream().map(GatewayCommand::getCommandId).toList());
  return batch;
 }
 @Test void aStrangerRunsTheBranchThenThePatrolGoesOn() throws Exception {
  long alertsBefore=alerts.count();
  var id=started(detect(),strangerBranch(),warn(),strangerAlert(),patrolOn());
  assertThat(commands.forMission(id)).as("the Robot first runs up to the CHECK_IF").hasSize(1);
  var c=command(id);var ids=ids(input(c));
  upload(ids[0],(byte)'S',40000);
  receive(result(id,c,withEvidence("USABLE_FACE",new long[]{ids[0]},40000),null));
  assertThat(worker.analyze(stepId(c))).isTrue();
  assertThat(step(id,"Người lạ?").status()).isEqualTo("COMPLETED");
  var batch=nextBatch(id,1);
  assertThat(batch).extracting(GatewayCommand::getAction).containsExactly("PLAY_AUDIO","WAIT");
  assertThat(receive(result(id,batch.get(0),json.createObjectNode().put("action","PLAY_AUDIO").put("mode","TTS").put("backend","ESPEAK_NG_ALSA"),null))).contains("ACCEPTED");
  assertThat(step(id,"Báo người lạ").status()).isEqualTo("COMPLETED");assertThat(alerts.count()).isEqualTo(alertsBefore+1);
  assertThat(missionStatus(id)).as("back on the patrol").isEqualTo("RUNNING");
  assertThat(receive(result(id,batch.get(1),json.createObjectNode().put("duration_seconds",1),null))).contains("ACCEPTED");
  assertThat(missionStatus(id)).isEqualTo("COMPLETED");
  assertThat(execution.detail(owner,id).steps()).extracting(MissionExecutionService.StepDetail::status).containsOnly("COMPLETED");
 }
 @Test void aKnownPersonSkipsTheBranchAndThePatrolGoesOn() throws Exception {
  long alertsBefore=alerts.count();
  var id=started(detect(),strangerBranch(),warn(),strangerAlert(),patrolOn());
  var c=command(id);var ids=ids(input(c));
  upload(ids[0],(byte)'a',40000);
  receive(result(id,c,withEvidence("USABLE_FACE",new long[]{ids[0]},40000),null));
  assertThat(worker.analyze(stepId(c))).isTrue();
  var batch=nextBatch(id,1);
  assertThat(batch).extracting(GatewayCommand::getAction).containsExactly("WAIT");
  assertThat(step(id,"Cảnh báo bằng loa").status()).isEqualTo("SKIPPED");assertThat(step(id,"Báo người lạ").status()).isEqualTo("SKIPPED");
  receive(result(id,batch.getFirst(),json.createObjectNode().put("duration_seconds",1),null));
  assertThat(missionStatus(id)).isEqualTo("COMPLETED");assertThat(alerts.count()).isEqualTo(alertsBefore);
 }

 @Test void unverifiedEvidenceNeverAlertsAsAStranger() throws Exception {
  long alertsBefore=alerts.count();
  for(var kind:new byte[]{'N','M','X'}){
   var id=started(detect(),strangerCheck(),strangerAlert());
   var c=command(id);var ids=ids(input(c));
   upload(ids[0],kind,30000);
   if(kind=='X')doThrow(new FaceAiClient.UnavailableException("AI_UNAVAILABLE")).when(ai).analyze(any(),anyString());
   receive(result(id,c,withEvidence("NO_USABLE_FACE",new long[]{ids[0]},30000),null));
   assertThat(worker.analyze(stepId(c))).isTrue();
   var rec=json.readTree(step(id,"Có người?").outputData()).path("recognition");
   assertThat(rec.path("status").asText()).isEqualTo("UNVERIFIED");
   assertThat(rec.path("reason").asText()).isEqualTo(kind=='N'?"NO_USABLE_FACE":kind=='M'?"MULTIPLE_FACES":"AI_UNAVAILABLE");
   assertThat(step(id,"Báo người lạ").status()).isEqualTo("SKIPPED");assertThat(missionStatus(id)).isEqualTo("COMPLETED");
  }
  assertThat(alerts.count()).isEqualTo(alertsBefore);
 }

 @Test void noPersonCompletesWithoutCaptureOrAnalysis(){
  var id=started(detect(),strangerCheck(),strangerAlert());
  var c=command(id);var ids=ids(input(c));
  var nobody=output(false);nobody.putNull("evidence");
  receive(result(id,c,nobody,null));
  assertThat(step(id,"Có người?").status()).isEqualTo("COMPLETED");assertThat(missionStatus(id)).isEqualTo("COMPLETED");
  for(long m:ids)assertThat(uploadStatus(m)).isEqualTo("FAILED");
  assertThat(worker.analyze(stepId(c))).isFalse();verify(ai,never()).analyze(any(),anyString());
 }

 @Test void evidenceMustBeUploadedAndReservedForThisStep() throws Exception {
  // Media uploaded for an earlier step (reported without a person) stays bound to that step.
  var earlier=started(detect());var ec=command(earlier);var foreign=ids(input(ec));upload(foreign[0],(byte)'A',1000);
  var none=output(false);none.putNull("evidence");receive(result(earlier,ec,none,null));
  var id=started(detect());
  var c=command(id);var ids=ids(input(c));
  for(var bad:List.of(withEvidence("USABLE_FACE",new long[]{ids[0]},1000),          // not uploaded yet
                      output(true)))                                                   // evidence missing
   assertThatThrownBy(()->receive(result(id,c,bad,null))).isInstanceOf(com.hsmibot.common.api.ApiException.class);
  upload(ids[0],(byte)'A',1000);
  for(var bad:List.of(withEvidence("USABLE_FACE",new long[]{foreign[0]},1000),withEvidence("USABLE_FACE",new long[]{ids[0]},999)))
   assertThatThrownBy(()->receive(result(id,c,bad,null))).isInstanceOf(com.hsmibot.common.api.ApiException.class);
  assertThat(receive(result(id,c,withEvidence("USABLE_FACE",new long[]{ids[0]},1000),null))).contains("ACCEPTED");
  assertThat(worker.analyze(stepId(c))).isTrue();
 }

 @Test void robotCaptureFailureFailsTheStepAndIsNeverRecognized(){
  var id=started(detect(),strangerCheck(),strangerAlert());
  var c=command(id);var ids=ids(input(c));
  receive(result(id,c,null,"MEDIA_UPLOAD_HTTP_503"));
  assertThat(step(id,"Có người?").status()).isEqualTo("FAILED");assertThat(missionStatus(id)).isEqualTo("FAILED");
  for(long m:ids)assertThat(uploadStatus(m)).isEqualTo("FAILED");
  assertThat(worker.analyze(stepId(c))).isFalse();verify(ai,never()).analyze(any(),anyString());
 }

 @Test void cancelStopsTheCaptureAndDiscardsAPendingAnalysis() throws Exception {
  var id=started(detect(),strangerCheck(),strangerAlert());
  var c=command(id);input(c);
  execution.cancel(owner,id,null);
  assertThat(cancels.pending(c.getCommandId())).as("CANCEL published to stop sampling/upload").isTrue();
  receive(result(id,c,null,MqttContract.CANCELED_BY_BACKEND));
  assertThat(missionStatus(id)).isEqualTo("CANCELLED");
  var later=started(detect(),strangerCheck(),strangerAlert());
  var lc=command(later);var ids=ids(input(lc));upload(ids[0],(byte)'S',20000);
  receive(result(later,lc,withEvidence("USABLE_FACE",new long[]{ids[0]},20000),null));
  var awaiting=stepId(lc);
  execution.cancel(owner,later,null);
  assertThat(missionStatus(later)).isEqualTo("CANCELLED");
  assertThat(missionSteps.awaitingAnalysis(org.springframework.data.domain.PageRequest.of(0,100))).doesNotContain(awaiting);
  assertThat(worker.analyze(awaiting)).isFalse();
  assertThat(step(later,"Báo người lạ").status()).isEqualTo("CANCELLED");
 }

 @Test void aModelChangeRebuildsTheGalleryInsteadOfMixingEmbeddings() throws Exception {
  for(var model:List.of(FP1,FP2)){
   fingerprint=model;
   var id=started(detect());var c=command(id);var ids=ids(input(c));upload(ids[0],(byte)'A',10000);
   receive(result(id,c,withEvidence("USABLE_FACE",new long[]{ids[0]},10000),null));
   assertThat(worker.analyze(stepId(c))).isTrue();
   assertThat(json.readTree(step(id,"Có người?").outputData()).path("recognition").path("model").asText()).isEqualTo(model);
  }
  assertThat(embeddings.findByFaceImageIdInAndModelFingerprint(List.of(galleryImage),FP1)).hasSize(1);
  assertThat(embeddings.findByFaceImageIdInAndModelFingerprint(List.of(galleryImage),FP2)).hasSize(1);
 }
}
