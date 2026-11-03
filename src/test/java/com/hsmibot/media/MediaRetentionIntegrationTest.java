package com.hsmibot.media;

import com.hsmibot.account.entity.*;
import com.hsmibot.account.repository.AccountRepository;
import com.hsmibot.face.recognition.FaceAiClient;
import com.hsmibot.face.recognition.FaceEvidenceAnalysisWorker;
import com.hsmibot.house.entity.*;
import com.hsmibot.house.repository.*;
import com.hsmibot.mapping.entity.RobotMap;
import com.hsmibot.mapping.repository.MapRepository;
import com.hsmibot.media.entity.Media;
import com.hsmibot.media.repository.MediaRepository;
import com.hsmibot.media.service.MediaRetentionCleanup;
import com.hsmibot.media.service.SupabaseMediaStorage;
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
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Evidence retention offline (H2, mocked Storage/AI): only automatically captured Robot evidence expires; user
 * captures, face registration, pinned and unknown-origin media are kept; Storage failures keep metadata.
 */
// Analysis is enabled (onDetect requires it); poll-ms of a day leaves only the immediate first poll, which fixture()
// waits out, so the tests drive the worker themselves.
@SpringBootTest(properties={"app.robot.mqtt.enabled=false","app.schedule.enabled=false","app.auth.allow-account-header=false",
    "app.robot.gateway.shared-secret=retention-test-key","app.face.analysis.enabled=true","app.face.analysis.poll-ms=86400000"})
@AutoConfigureMockMvc @ActiveProfiles("test")
class MediaRetentionIntegrationTest {
 @Autowired AccountRepository accounts; @Autowired HouseRepository houses; @Autowired HouseMemberRepository members;
 @Autowired RobotRepository robots; @Autowired MapRepository maps;
 @Autowired WorkflowRepository workflows; @Autowired WorkflowTaskRepository tasks; @Autowired TaskStepRepository definitions;
 @Autowired GatewayCommandRepository commands; @Autowired MissionEventRepository events; @Autowired MediaRepository media;
 @Autowired MissionService service; @Autowired MissionExecutionService execution; @Autowired MqttCommandService mqtt;
 @Autowired MqttContract contract; @Autowired MqttSettings settings; @Autowired JsonMapper json;
 @Autowired MockMvc mvc; @Autowired PlatformTransactionManager manager; @Autowired FaceEvidenceAnalysisWorker worker;
 @Autowired MediaRetentionCleanup cleanup;
 @MockitoBean MqttWire wire;
 @MockitoBean SupabaseMediaStorage storage;
 @MockitoBean com.hsmibot.face.service.PrivateFaceStorage faceFiles;
 @MockitoBean FaceAiClient ai;
 @Autowired @org.springframework.beans.factory.annotation.Qualifier("faceAnalysisScheduler") org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler poller;
 Long owner,memberAccount,house,robot;
 static final String FP="0123456789abcdef01234567";

 /** The poller's single thread finishes its first poll before this no-op runs; the next poll is a day away. */
 void awaitFirstPoll(){try{poller.getScheduledExecutor().submit(()->{}).get(30,java.util.concurrent.TimeUnit.SECONDS);}catch(Exception e){throw new IllegalStateException(e);}}

 @BeforeEach void fixture(){
  awaitFirstPoll();
  new TransactionTemplate(manager).executeWithoutResult(tx->{
   var a=account("owner");owner=a.getAccountId();var b=account("member");memberAccount=b.getAccountId();
   var h=new House();h.setOwnerAccount(a);h.setHouseName("Retention house");h.setStatus("ACTIVE");house=houses.saveAndFlush(h).getHouseId();
   for(var acc:List.of(a,b)){var m=new HouseMember();m.setHouse(h);m.setAccount(acc);m.setRole(acc==a?MemberRole.OWNER:MemberRole.MEMBER);m.setStatus(MemberStatus.ACTIVE);m.setDisplayName(acc==a?"Owner":"Member");members.save(m);}
   var m=new RobotMap();m.setHouse(h);m.setMapName("Classroom");m.setStatus("READY");m.setRobotMapKey("map_"+UUID.randomUUID());m.setFrameId("map");
   m.setOriginYaw(BigDecimal.ZERO);m.setBundleKey(UUID.randomUUID().toString());maps.saveAndFlush(m);
   var r=new Robot();r.setHouse(h);r.setStatus("OFFLINE");r.setSerialNumber(UUID.randomUUID().toString());r.setCurrentMap(m);robot=robots.saveAndFlush(r).getRobotId();
  });
  settings.setEnabled(true);settings.setRobotDatabaseId(robot);
  when(wire.ready()).thenReturn(true);
  when(storage.upload(anyString(),anyString(),any())).thenAnswer(call->"https://storage.example.com/"+call.getArgument(0));
  when(storage.download(anyString(),anyString())).thenReturn(new SupabaseMediaStorage.Download(new byte[]{'x'},"image/jpeg"));
  when(storage.delete(anyString())).thenReturn(SupabaseMediaStorage.Deletion.DELETED);
  // The H2 schema is shared by the class: clear anything an earlier test left due, then count only this test's calls.
  cleanup.run(days(1000),false);clearInvocations(storage);
 }
 @AfterEach void disable(){settings.setEnabled(false);}
 Account account(String name){var a=new Account();a.setEmail(name+UUID.randomUUID()+"@example.com");a.setFullName(name);a.setStatus(AccountStatus.ACTIVE);a.setEmailVerifiedAt(Instant.now());return accounts.saveAndFlush(a);}

 /** The (mocked) AI service sees no face: Backend recognition is UNVERIFIED (KNOWN/UNKNOWN flows: MissionPersonEvidenceIntegrationTest). */
 void recognize(){when(ai.analyze(any(),anyString())).thenReturn(new FaceAiClient.Analysis(FP,640,480,List.of()));}

 Long mission(String type,String action,Map<String,Object> config){
  var workflowId=new TransactionTemplate(manager).execute(tx->{
   var w=new Workflow();w.setHouse(houses.findById(house).orElseThrow());w.setWorkflowKey(UUID.randomUUID());w.setVersionNo(1);w.setWorkflowName("Retention");w.setWorkflowType("PATROL");w.setStatus(WorkflowStatus.ACTIVE);w.setVariableContract(Map.of());w=workflows.saveAndFlush(w);
   var t=new WorkflowTask();t.setWorkflow(w);t.setSequenceNo(1);t.setTaskName("Task 1");t.setStatus(DefinitionStatus.ENABLED);t.setRequired(true);t=tasks.saveAndFlush(t);
   var d=new TaskStep();d.setWorkflowTask(t);d.setSequenceNo(1);d.setStepName("Step");d.setStepType(type);d.setAction(action);d.setStatus(DefinitionStatus.ENABLED);
   d.setStaticConfig(new LinkedHashMap<>(config));d.setInputContract(Map.of());d.setOutputMapping(Map.of());d.setTimeoutSeconds(15);d.setRetryCount(0);definitions.saveAndFlush(d);
   return w.getWorkflowId();
  });
  var id=service.create(owner,house,new MissionDtos.Create(robot,"Retention","PATROL",0,"MANUAL",null,null,workflowId)).id();
  execution.start(owner,id);return id;
 }
 GatewayCommand command(Long id){return commands.forMission(id).getLast();}
 JsonNode input(GatewayCommand c){var p=mqtt.prepare(commands.missionId(c.getCommandId()).orElseThrow());assertThat(p).isNotNull();
  for(var cmd:json.readTree(p.payload()).path("commands"))if(cmd.path("commandId").asLong()==c.getCommandId())return cmd.path("input");
  throw new AssertionError("Command thiếu trong WORKFLOW");}
 Long stepId(GatewayCommand c){return new TransactionTemplate(manager).execute(tx->commands.findById(c.getCommandId()).orElseThrow().getMissionStep().getMissionStepId());}
 void upload(long mediaId,int size) throws Exception {
  mvc.perform(multipart("/api/gateway/robots/{robotId}/media/{mediaId}/upload",robot,mediaId)
    .file(new MockMultipartFile("file","f.jpg","image/jpeg",new byte[size])).header("X-Robot-Gateway-Key","retention-test-key")).andExpect(status().isOk());
 }
 void succeed(Long id,GatewayCommand c,ObjectNode output){
  var n=json.createObjectNode().put("schemaVersion",2).put("type","STEP_RESULT").put("robotId","hsmibot").put("commandId",c.getCommandId())
   .put("missionId",id).put("missionStepId",stepId(c)).put("status","SUCCEEDED");n.set("output",output);n.putNull("error");
  assertThat(mqtt.receive(contract.parse(n.toString().getBytes(),"STEP_RESULT"))).contains("ACCEPTED");
 }
 record Evidence(Long mission,Long step,long media,long[] reserved){}
 /** A detected person: Backend reserves evidence, the Robot uploads one JPEG and reports it; analyzed unless awaiting. */
 Evidence evidence(boolean analyze) throws Exception {
  var id=mission("SENSE_AND_DETECT","ANALYZE_VISION",Map.of("schemaVersion",1,"mode","PERSON_DETECTION","onDetect",Map.of()));
  var c=command(id);var in=input(c);var ids=new long[3];for(int i=0;i<3;i++)ids[i]=in.path("on_detect").path("media_ids").get(i).asLong();
  upload(ids[0],2000);
  var out=json.createObjectNode().put("action","ANALYZE_VISION").put("mode","PERSON_DETECTION").put("detected",true).put("count",1).put("max_confidence",0.9)
   .putNull("recognition_status").putNull("person_id").putNull("unknown_person");
  out.putObject("evidence").put("capture_mode","BEST_SHOT").put("face_status","USABLE_FACE").put("frames",9)
   .putArray("media").addObject().put("media_id",ids[0]).put("size_bytes",2000).put("face_count",1).put("face_score",0.8);
  succeed(id,c,out);
  if(analyze){recognize();assertThat(worker.analyze(stepId(c))).isTrue();}
  return new Evidence(id,stepId(c),ids[0],ids);
 }
 /** A user-configured CAPTURE_MEDIA snapshot, completed. */
 long capture() throws Exception {
  var id=mission("EXECUTE_ACTION","CAPTURE_MEDIA",Map.of("schemaVersion",1,"mode","SNAPSHOT"));
  var c=command(id);long mediaId=input(c).path("media_id").asLong();upload(mediaId,3000);
  succeed(id,c,json.createObjectNode().put("action","CAPTURE_MEDIA").put("mode","SNAPSHOT").put("media_id",mediaId).put("mime_type","image/jpeg")
   .put("size_bytes",3000).putNull("duration_seconds").put("upload_status","AVAILABLE"));
  return mediaId;
 }
 /** Stored media of another origin on a finished Mission's event, uploaded long ago. */
 long stored(long besideMediaId,String source){
  return new TransactionTemplate(manager).execute(tx->{
   var beside=media.findById(besideMediaId).orElseThrow();var m=new Media();m.setMissionEvent(beside.getMissionEvent());m.setMediaType("IMAGE");
   m.setFileName("old.jpg");m.setMimeType("image/jpeg");m.setUploadStatus("AVAILABLE");m.setObjectKey("media/old/"+UUID.randomUUID()+".jpg");
   m.setUploadedAt(LocalDateTime.now(ZoneOffset.UTC).minusDays(400));m.setCreatedAt(m.getUploadedAt());m.setMediaSource(source);
   return media.saveAndFlush(m).getMediaId();
  });
 }
 Media row(long id){return new TransactionTemplate(manager).execute(tx->media.findById(id).orElseThrow());}
 LocalDateTime days(int n){return LocalDateTime.now(ZoneOffset.UTC).plusDays(n).plusMinutes(1);}

 @Test void robotEvidenceIsClassifiedAndExpiresFromItsUpload() throws Exception {
  var awaiting=evidence(false);
  var pending=row(awaiting.media());
  assertThat(pending.getMediaSource()).isEqualTo("ROBOT_EVENT");assertThat(pending.getRetentionClass()).isNull();
  assertThat(pending.getExpiresAt()).as("unclassified ROBOT_EVENT: 7 days").isEqualTo(pending.getUploadedAt().plusDays(7));
  assertThat(row(awaiting.reserved()[1]).getExpiresAt()).as("never uploaded").isNull();
  recognize();assertThat(worker.analyze(awaiting.step())).isTrue();
  assertThat(row(awaiting.media()).getRetentionClass()).isEqualTo("UNVERIFIED");
  for(var expected:Map.of("KNOWN",3,"UNKNOWN",14).entrySet()){
   // Without a gallery a clear face is UNVERIFIED; force the class to check the policy table through classify().
   var e=evidence(true);
   new TransactionTemplate(manager).executeWithoutResult(tx->retentionClassify(e.media(),expected.getKey()));
   var m=row(e.media());
   assertThat(m.getRetentionClass()).isEqualTo(expected.getKey());
   assertThat(m.getExpiresAt()).isEqualTo(m.getUploadedAt().plusDays(expected.getValue()));
  }
  var user=row(capture());
  assertThat(user.getMediaSource()).isEqualTo("USER_REQUEST");assertThat(user.getExpiresAt()).isNull();
 }
 @Autowired com.hsmibot.media.service.MediaRetentionPolicy retention;
 void retentionClassify(long mediaId,String cls){retention.classify(List.of(mediaId),cls);}

 @Test void cleanupRemovesOnlyExpiredUnpinnedRobotEvidence() throws Exception {
  var known=evidence(true);retentionTx(known.media(),"KNOWN");
  var unknown=evidence(true);retentionTx(unknown.media(),"UNKNOWN");
  var kept=evidence(true);retentionTx(kept.media(),"UNKNOWN");
  mvc.perform(put("/api/media/{id}/pin",kept.media()).with(jwt().jwt(j->j.subject(owner.toString())))).andExpect(status().isOk()).andExpect(jsonPath("$.pinned").value(true));
  long user=capture();long legacy=stored(user,null);long face=stored(user,"FACE_REGISTRATION");long olderUser=stored(user,"USER_REQUEST");
  var early=cleanup.run(days(2),false);
  assertThat(early.deleted()).isZero();
  var report=cleanup.run(days(4),false);
  assertThat(report.deleted()).isEqualTo(1);
  var gone=row(known.media());
  assertThat(gone.getUploadStatus()).isEqualTo("DELETED");assertThat(gone.getDeletedAt()).isNotNull();assertThat(gone.getStorageUrl()).isNull();
  verify(storage).delete(gone.getObjectKey());
  mvc.perform(get("/api/media/{id}/download-url",known.media()).with(jwt().jwt(j->j.subject(owner.toString())))).andExpect(status().isNotFound());
  assertThat(cleanup.run(days(15),false).deleted()).as("UNKNOWN after 14 days").isEqualTo(1);
  assertThat(row(unknown.media()).getUploadStatus()).isEqualTo("DELETED");
  assertThat(cleanup.run(days(400),false).deleted()).isZero();
  for(long id:List.of(kept.media(),user,legacy,face,olderUser))assertThat(row(id).getUploadStatus()).as("kept "+id).isEqualTo("AVAILABLE");
  verify(storage,times(2)).delete(anyString());
  verify(faceFiles,never()).delete(anyString());
  mvc.perform(delete("/api/media/{id}/pin",kept.media()).with(jwt().jwt(j->j.subject(owner.toString())))).andExpect(status().isOk());
  assertThat(cleanup.run(days(15),false).deleted()).as("unpinned evidence resumes its retention").isEqualTo(1);
 }
 void retentionTx(long mediaId,String cls){new TransactionTemplate(manager).executeWithoutResult(tx->retentionClassify(mediaId,cls));}

 @Test void storageFailureKeepsMetadataAndIsRetried() throws Exception {
  var e=evidence(true);
  when(storage.delete(anyString())).thenThrow(new org.springframework.web.client.ResourceAccessException("timeout"))
   .thenReturn(SupabaseMediaStorage.Deletion.ALREADY_ABSENT);
  var failed=cleanup.run(days(8),false);
  assertThat(failed.failed()).isEqualTo(1);assertThat(failed.deleted()).isZero();
  var kept=row(e.media());
  assertThat(kept.getUploadStatus()).isEqualTo("AVAILABLE");assertThat(kept.getObjectKey()).isNotNull();assertThat(kept.getCleanupAttemptedAt()).isNotNull();
  assertThat(cleanup.run(days(8),false).deleted()).as("an object Storage reports missing is verified absent").isEqualTo(1);
  assertThat(row(e.media()).getUploadStatus()).isEqualTo("DELETED");
 }

 @Test void repeatedCleanupIsIdempotentAndDeletedEvidenceCannotBeUploadedAgain() throws Exception {
  var e=evidence(true);
  assertThat(cleanup.run(days(8),false).deleted()).isEqualTo(1);
  assertThat(cleanup.run(days(8),false).candidates()).isZero();
  verify(storage,times(1)).delete(anyString());
  mvc.perform(multipart("/api/gateway/robots/{robotId}/media/{mediaId}/upload",robot,e.media())
    .file(new MockMultipartFile("file","f.jpg","image/jpeg",new byte[2000])).header("X-Robot-Gateway-Key","retention-test-key"))
   .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MEDIA_DELETED"));
  mvc.perform(put("/api/media/{id}/pin",e.media()).with(jwt().jwt(j->j.subject(owner.toString())))).andExpect(status().isConflict());
 }

 @Test void evidenceStillUploadingOrAwaitingAnalysisIsNeverCleaned() throws Exception {
  var awaiting=evidence(false);
  var report=cleanup.run(days(30),false);
  assertThat(report.deleted()).isZero();
  assertThat(row(awaiting.media()).getUploadStatus()).isEqualTo("AVAILABLE");
  recognize();worker.analyze(awaiting.step());
  // Reserved for a step still running: PENDING/UPLOADING rows have no object and the Mission is busy.
  var id=mission("SENSE_AND_DETECT","ANALYZE_VISION",Map.of("schemaVersion",1,"mode","PERSON_DETECTION","onDetect",Map.of()));
  var in=input(command(id));long uploaded=in.path("on_detect").path("media_ids").get(0).asLong();upload(uploaded,1000);
  assertThat(cleanup.run(days(30),false).deleted()).as("only the analyzed evidence of the finished Mission").isEqualTo(1);
  assertThat(row(uploaded).getUploadStatus()).isEqualTo("AVAILABLE");
  assertThat(row(in.path("on_detect").path("media_ids").get(1).asLong()).getUploadStatus()).isEqualTo("PENDING");
  execution.cancel(owner,id,null);
 }

 @Test void cleanupIsDisabledByDefaultAndDryRunDeletesNothing() throws Exception {
  var e=evidence(true);
  cleanup.scheduled();
  var dry=cleanup.run(days(8),true);
  assertThat(dry.dryRun()).isTrue();assertThat(dry.candidates()).isGreaterThanOrEqualTo(1);assertThat(dry.deleted()).isZero();
  verify(storage,never()).delete(anyString());
  assertThat(row(e.media()).getUploadStatus()).isEqualTo("AVAILABLE");assertThat(row(e.media()).getCleanupAttemptedAt()).isNull();
 }

 @Test void onlyTheOwnerMayPin() throws Exception {
  var e=evidence(true);
  mvc.perform(put("/api/media/{id}/pin",e.media()).with(jwt().jwt(j->j.subject(memberAccount.toString())))).andExpect(status().isForbidden());
  assertThat(row(e.media()).isPinned()).isFalse();
 }
}
