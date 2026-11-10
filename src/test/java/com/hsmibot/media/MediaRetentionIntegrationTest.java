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
import com.hsmibot.media.service.MediaStorage;
import com.hsmibot.media.service.MediaService;
import com.hsmibot.media.service.MediaOperationLock;
import com.hsmibot.media.service.MediaUploadService;
import com.hsmibot.media.api.MediaUploadStatusRequest;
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
import org.springframework.boot.test.web.server.LocalServerPort;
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
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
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
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={"app.robot.mqtt.enabled=false","app.schedule.enabled=false","app.auth.allow-account-header=false",
    "app.robot.gateway.shared-secret=retention-test-key","app.face.analysis.enabled=true","app.face.analysis.poll-ms=86400000"})
@AutoConfigureMockMvc @ActiveProfiles("test")
class MediaRetentionIntegrationTest {
 @Autowired AccountRepository accounts; @Autowired HouseRepository houses; @Autowired HouseMemberRepository members;
 @Autowired RobotRepository robots; @Autowired MapRepository maps;
 @Autowired WorkflowRepository workflows; @Autowired WorkflowTaskRepository tasks; @Autowired TaskStepRepository definitions;
 @Autowired GatewayCommandRepository commands; @Autowired MissionEventRepository events; @Autowired MediaRepository media;
 @Autowired org.springframework.context.ApplicationContext legacyContext;
 @Autowired MissionService service; @Autowired MissionExecutionService execution; @Autowired MqttCommandService mqtt;
 @Autowired MqttContract contract; @Autowired MqttSettings settings; @Autowired JsonMapper json;
 @Autowired MockMvc mvc; @Autowired PlatformTransactionManager manager; @Autowired FaceEvidenceAnalysisWorker worker;
 @Autowired MediaRetentionCleanup cleanup;
 @Autowired MediaService mediaService;
 @Autowired MediaOperationLock operationLock;
 @Autowired MediaUploadService uploads;
 @Autowired org.springframework.jdbc.core.JdbcTemplate jdbc;
 @Autowired com.hsmibot.media.service.MediaUploadReadiness uploadReadiness;
 @Autowired com.hsmibot.auth.config.AuthProperties authProperties;
 @Autowired org.springframework.security.oauth2.jwt.JwtEncoder jwtEncoder;
 @LocalServerPort int serverPort;
 @MockitoBean MqttWire wire;
 @MockitoBean MediaStorage storage;
 @MockitoBean com.hsmibot.media.service.MediaUploadRecovery uploadRecovery;
 @MockitoBean com.hsmibot.face.service.PrivateFaceStorage faceFiles;
 @MockitoBean FaceAiClient ai;
 @Autowired @org.springframework.beans.factory.annotation.Qualifier("faceAnalysisScheduler") org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler poller;
 final Map<String,byte[]> mediaBytes=new java.util.concurrent.ConcurrentHashMap<>();
 final Map<String,byte[]> stagedBytes=new java.util.concurrent.ConcurrentHashMap<>();
 Long owner,memberAccount,house,robot;
 static final String FP="0123456789abcdef01234567";

 /** The poller's single thread finishes its first poll before this no-op runs; the next poll is a day away. */
 void awaitFirstPoll(){try{poller.getScheduledExecutor().submit(()->{}).get(30,java.util.concurrent.TimeUnit.SECONDS);}catch(Exception e){throw new IllegalStateException(e);}}

 @BeforeEach void fixture() throws Exception {
  awaitFirstPoll();
  ensureUploadLedgerSchema();
  uploadReadiness.markReady();
  if(jdbc.queryForObject("select count(*) from media_quota_account where account_id='vps'",Integer.class)==0)
   jdbc.update("insert into media_quota_account(account_id,max_bytes,published_bytes,reserved_bytes,updated_at) values ('vps',5368709120,0,0,?)",LocalDateTime.now(ZoneOffset.UTC));
  new TransactionTemplate(manager).executeWithoutResult(tx->{
   var a=account("owner");owner=a.getAccountId();var b=account("member");memberAccount=b.getAccountId();
   var h=new House();h.setOwnerAccount(a);h.setHouseName("Retention house");h.setStatus("ACTIVE");house=houses.saveAndFlush(h).getHouseId();
   for(var acc:List.of(a,b)){var m=new HouseMember();m.setHouse(h);m.setAccount(acc);m.setRole(acc==a?MemberRole.OWNER:MemberRole.MEMBER);m.setStatus(MemberStatus.ACTIVE);m.setDisplayName(acc==a?"Owner":"Member");members.save(m);}
   var m=new RobotMap();m.setHouse(h);m.setMapName("Classroom");m.setStatus("READY");m.setRobotMapKey("map_"+UUID.randomUUID());m.setFrameId("map");
   m.setOriginYaw(BigDecimal.ZERO);m.setOriginX(BigDecimal.ZERO);m.setOriginY(BigDecimal.ZERO);
   m.setResolution(new BigDecimal("0.05"));m.setWidth(100);m.setHeight(100);
   m.setBundleKey(UUID.randomUUID().toString());maps.saveAndFlush(m);
   var r=new Robot();r.setHouse(h);r.setStatus("OFFLINE");r.setSerialNumber(UUID.randomUUID().toString());houses.findById(house).ifPresent(x->{x.setActiveMapId(m.getMapId());houses.saveAndFlush(x);});robot=robots.saveAndFlush(r).getRobotId();
  });
  settings.setEnabled(true);settings.setRobotDatabaseId(robot);
  when(wire.ready()).thenReturn(true);
  mediaBytes.clear();
  stagedBytes.clear();
  when(storage.stage(anyString(),any(),anyLong())).thenAnswer(call->{
   var token=(String)call.getArgument(0);var bytes=((java.io.InputStream)call.getArgument(1)).readAllBytes();long expected=call.getArgument(2);
   if(bytes.length!=expected)throw new java.io.IOException("size mismatch");
   if(stagedBytes.putIfAbsent(token,bytes)!=null)throw new java.nio.file.FileAlreadyExistsException(token);
   return new MediaStorage.StagedObject(token,bytes.length,sha256(bytes));
  });
  when(storage.inspectStaging(anyString())).thenAnswer(call->{
   var token=(String)call.getArgument(0);var bytes=stagedBytes.get(token);
   if(bytes==null)throw new java.nio.file.NoSuchFileException(token);
   return new MediaStorage.StagedObject(token,bytes.length,sha256(bytes));
  });
  when(storage.publish(anyString(),anyString(),any())).thenAnswer(call->{
   var key=(String)call.getArgument(0);var type=(String)call.getArgument(1);
   var staged=(MediaStorage.StagedObject)call.getArgument(2);var bytes=stagedBytes.get(staged.token());
   if(bytes==null)throw new java.nio.file.NoSuchFileException(staged.token());
   var previous=mediaBytes.putIfAbsent(key,bytes);
   if(previous!=null && !java.util.Arrays.equals(previous,bytes))throw new java.nio.file.FileAlreadyExistsException(key);
   return new MediaStorage.StoredObject(key,type,bytes.length,sha256(bytes));
  });
  when(storage.inspect(anyString(),anyString())).thenAnswer(call->{
   var key=(String)call.getArgument(0);var type=(String)call.getArgument(1);var bytes=mediaBytes.get(key);
   if(bytes==null)throw new java.nio.file.NoSuchFileException(key);
   return new MediaStorage.StoredObject(key,type,bytes.length,sha256(bytes));
  });
  when(storage.inspectForDelete(anyString(),anyString())).thenAnswer(call->{
   var key=(String)call.getArgument(0);var type=(String)call.getArgument(1);var bytes=mediaBytes.get(key);
   if(bytes==null)throw new java.nio.file.NoSuchFileException(key);
   return new MediaStorage.DeleteEvidence(new MediaStorage.StoredObject(key,type,bytes.length,sha256(bytes)),0,0,"test");
  });
  when(storage.exists(anyString())).thenAnswer(call->mediaBytes.containsKey((String)call.getArgument(0)));
  doAnswer(call->{mediaBytes.remove((String)call.getArgument(0));return null;}).when(storage).delete(anyString());
  doAnswer(call->{stagedBytes.remove((String)call.getArgument(0));return null;}).when(storage).cleanup(anyString());
  when(storage.store(anyString(),anyString(),any(),anyLong())).thenAnswer(call->{var key=(String)call.getArgument(0);var type=(String)call.getArgument(1);var bytes=((java.io.InputStream)call.getArgument(2)).readAllBytes();mediaBytes.put(key,bytes);return new MediaStorage.StoredObject(key,type,bytes.length,java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes)));});
  when(storage.open(anyString())).thenAnswer(call->new java.io.ByteArrayInputStream(mediaBytes.get((String)call.getArgument(0))));
  // The H2 schema is shared by the class: clear anything an earlier test left due, then count only this test's calls.
  cleanup.run(days(1000),false);clearInvocations(storage);
 }
 private void ensureUploadLedgerSchema() {
  jdbc.execute("""
   create table if not exists media_storage_operation(
    operation_id uuid primary key,media_id bigint not null references media(media_id),generation bigint not null,
    attempt_token uuid not null unique,operation_type varchar(6) not null,object_key varchar(512) not null,
    staging_token uuid unique,status varchar(32) not null,accounting_status varchar(7) not null default 'PENDING',
    expected_size bigint,expected_sha256 varchar(64),content_type varchar(128),device_id bigint,inode bigint,
    mount_identity varchar(256),journal_generation bigint,journal_sequence bigint,receipt_sha256 varchar(64),
    created_at timestamp not null,updated_at timestamp not null,completed_at timestamp,accounting_applied_at timestamp,
    unique(media_id,generation))
   """);
  jdbc.execute("alter table media_storage_operation add column if not exists device_id bigint");
  jdbc.execute("alter table media_storage_operation add column if not exists inode bigint");
  jdbc.execute("alter table media_storage_operation add column if not exists mount_identity varchar(256)");
  jdbc.execute("alter table media_storage_operation add column if not exists journal_generation bigint");
  jdbc.execute("alter table media_storage_operation add column if not exists journal_sequence bigint");
  jdbc.execute("alter table media_storage_operation add column if not exists receipt_sha256 varchar(64)");
  jdbc.execute("alter table media_storage_operation alter column accounting_status set default 'PENDING'");
  jdbc.execute("""
    create table if not exists media_quota_account(
    account_id varchar(64) primary key,max_bytes bigint not null,published_bytes bigint not null,
    reserved_bytes bigint not null,updated_at timestamp not null)
   """);
  jdbc.execute("""
   create table if not exists media_quota_reservation(
    operation_id uuid primary key references media_storage_operation(operation_id),
    account_id varchar(64) not null references media_quota_account(account_id),
    spool_bytes bigint not null,staging_bytes bigint not null,status varchar(8) not null,
    created_at timestamp not null,updated_at timestamp not null)
   """);
  jdbc.execute("""
   create table if not exists media_upload_intent(
    media_id bigint primary key references media(media_id),object_key varchar(512) not null,
    staging_token varchar(36) not null,content_type varchar(128),size_bytes bigint,sha256 varchar(64),
    status varchar(16) not null,created_at timestamp not null,updated_at timestamp not null)
   """);
 }
 @AfterEach void disable(){settings.setEnabled(false);}
 Account account(String name){var a=new Account();a.setEmail(name+UUID.randomUUID()+"@example.com");a.setFullName(name);a.setStatus(AccountStatus.ACTIVE);a.setEmailVerifiedAt(Instant.now());return accounts.saveAndFlush(a);}

 /** The (mocked) AI service sees no face: Backend recognition is UNVERIFIED (KNOWN/UNKNOWN flows: MissionPersonEvidenceIntegrationTest). */
 void recognize(){when(ai.analyze(any(),anyString())).thenReturn(new FaceAiClient.Analysis(FP,640,480,List.of()));}

 Long mission(String type,String action,Map<String,Object> config){
  var workflowId=new TransactionTemplate(manager).execute(tx->{
   var w=new Workflow();w.setHouse(houses.findById(house).orElseThrow());w.setWorkflowKey(UUID.randomUUID());w.setVersionNo(1);w.setWorkflowName("Retention");w.setWorkflowType("PATROL");w.setTemplate(false);w.setStatus(WorkflowStatus.ACTIVE);w.setVariableContract(Map.of());w=workflows.saveAndFlush(w);
   var t=new WorkflowTask();t.setWorkflow(w);t.setSequenceNo(1);t.setTaskName("Task 1");t.setStatus(DefinitionStatus.ENABLED);t.setRequired(true);t=tasks.saveAndFlush(t);
   var d=new TaskStep();d.setWorkflowTask(t);d.setSequenceNo(1);d.setStepName("Step");d.setStepType(type);d.setAction(action);d.setStatus(DefinitionStatus.ENABLED);
   d.setStaticConfig(new LinkedHashMap<>(config));d.setInputContract(Map.of());d.setOutputMapping(Map.of());d.setTimeoutSeconds(15);d.setRetryCount(0);definitions.saveAndFlush(d);
   return w.getWorkflowId();
  });
  var id="CAPTURE_MEDIA".equals(action)
   ?com.hsmibot.support.LegacyCaptureMissionFixture.seed(manager,legacyContext,owner,house,robot,workflowId,"Retention")
   :service.create(owner,house,new MissionDtos.Create(robot,"Retention","MANUAL",null,null,workflowId)).id();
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

 @Test void gatewayUploadCommitsLedgerAndQuotaOnlyAfterCanonicalPublication() throws Exception {
  long publishedBefore=jdbc.queryForObject("select published_bytes from media_quota_account where account_id='vps'",Long.class);
  long reservedBefore=jdbc.queryForObject("select reserved_bytes from media_quota_account where account_id='vps'",Long.class);
  long id=capture();
  var operation=jdbc.queryForMap("""
    select o.status,o.accounting_status,o.expected_size,o.expected_sha256,r.status reservation_status,
           r.spool_bytes,r.staging_bytes,q.published_bytes,q.reserved_bytes
    from media_storage_operation o join media_quota_reservation r on r.operation_id=o.operation_id
    join media_quota_account q on q.account_id=r.account_id where o.media_id=?
    """,id);
  assertThat(operation.get("status")).isEqualTo("FINALIZED");
  assertThat(operation.get("accounting_status")).isEqualTo("APPLIED");
  assertThat(((Number)operation.get("expected_size")).longValue()).isEqualTo(3000);
  assertThat(operation.get("reservation_status")).isEqualTo("RELEASED");
  assertThat(((Number)operation.get("spool_bytes")).longValue()).isZero();
  assertThat(((Number)operation.get("staging_bytes")).longValue()).isZero();
  assertThat(((Number)operation.get("published_bytes")).longValue()).isEqualTo(publishedBefore+3000);
  assertThat(((Number)operation.get("reserved_bytes")).longValue()).isEqualTo(reservedBefore);
  var stored=row(id);
  assertThat(stored.getUploadStatus()).isEqualTo("AVAILABLE");
  assertThat(stored.getStorageSha256()).isEqualTo(sha256(new byte[3000]));
  assertThat(mediaBytes.get(stored.getObjectKey())).hasSize(3000);
  assertThat(stagedBytes).isEmpty();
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

 @Test void missionCaptureIsListedByEventAndContentMatchesUpload() throws Exception {
  long missionId=mission("EXECUTE_ACTION","CAPTURE_MEDIA",Map.of("schemaVersion",1,"mode","SNAPSHOT"));
  var c=command(missionId);long stepId=stepId(c);long mediaId=input(c).path("media_id").asLong();
  long eventId=new TransactionTemplate(manager).execute(tx->{
   var event=media.findById(mediaId).orElseThrow().getMissionEvent();
   assertThat(event.getMission().getMissionId()).isEqualTo(missionId);
   assertThat(event.getMissionStep().getMissionStepId()).isEqualTo(stepId);
   return event.getMissionEventId();
  });
  upload(mediaId,3000);
  succeed(missionId,c,json.createObjectNode().put("action","CAPTURE_MEDIA").put("mode","SNAPSHOT").put("media_id",mediaId)
   .put("mime_type","image/jpeg").put("size_bytes",3000).putNull("duration_seconds").put("upload_status","AVAILABLE"));
  mvc.perform(get("/api/media/event/{eventId}",eventId).with(jwt().jwt(j->j.subject(owner.toString()))))
   .andExpect(status().isOk()).andExpect(jsonPath("$.data.length()").value(1))
   .andExpect(jsonPath("$.data[0].id").value(mediaId)).andExpect(jsonPath("$.data[0].missionEventId").value(eventId))
   .andExpect(jsonPath("$.data[0].uploadStatus").value("AVAILABLE")).andExpect(jsonPath("$.data[0].sha256").value(sha256(new byte[3000])));
  var pending=mvc.perform(get("/api/media/{id}/content",mediaId).with(jwt().jwt(j->j.subject(owner.toString()))))
   .andExpect(request().asyncStarted()).andReturn();
  var response=mvc.perform(asyncDispatch(pending)).andExpect(status().isOk()).andReturn().getResponse();
  assertThat(response.getContentAsByteArray()).containsExactly(new byte[3000]);
 }
 /** Stored media of another origin on a finished Mission's event, uploaded long ago. */
 long stored(long besideMediaId,String source){
  return new TransactionTemplate(manager).execute(tx->{
   var beside=media.findById(besideMediaId).orElseThrow();var m=new Media();m.setMissionEvent(beside.getMissionEvent());m.setMediaType("IMAGE");
   m.setFileName("old.jpg");m.setMimeType("image/jpeg");m.setUploadStatus("AVAILABLE");m.setUploadAttempt(0);m.setObjectKey("media/old/"+UUID.randomUUID()+".jpg");
   m.setUploadedAt(LocalDateTime.now(ZoneOffset.UTC).minusDays(400));m.setCreatedAt(m.getUploadedAt());m.setMediaSource(source);
   return media.saveAndFlush(m).getMediaId();
  });
 }
 Media row(long id){return new TransactionTemplate(manager).execute(tx->media.findById(id).orElseThrow());}
 LocalDateTime days(int n){return LocalDateTime.now(ZoneOffset.UTC).plusDays(n).plusMinutes(1);}
 static String sha256(byte[] bytes) {
  try{return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes));}
  catch(java.security.NoSuchAlgorithmException e){throw new IllegalStateException(e);}
 }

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
   retentionTx(e.media(),expected.getKey());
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
  mvc.perform(put("/api/media/{id}/pin",kept.media()).with(jwt().jwt(j->j.subject(owner.toString())))).andExpect(status().isOk()).andExpect(jsonPath("$.data.pinned").value(true));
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
 void retentionTx(long mediaId,String cls){operationLock.withLock(mediaId,()->{new TransactionTemplate(manager).executeWithoutResult(tx->retentionClassify(mediaId,cls));return null;});}

 @Test void storageFailureKeepsMetadataAndIsRetried() throws Exception {
  var e=evidence(true);
  doThrow(new java.io.IOException("injected failure")).when(storage).delete(anyString());
  var failed=cleanup.run(days(8),false);
  assertThat(failed.failed()).isEqualTo(1);assertThat(failed.deleted()).isZero();
  var kept=row(e.media());
  assertThat(kept.getUploadStatus()).isEqualTo("AVAILABLE");assertThat(kept.getObjectKey()).isNotNull();assertThat(kept.getCleanupAttemptedAt()).isNotNull();
  doAnswer(call->{mediaBytes.remove((String)call.getArgument(0));return null;}).when(storage).delete(anyString());
  assertThat(cleanup.run(days(8),false).deleted()).as("an object Storage reports missing is verified absent").isEqualTo(1);
  assertThat(row(e.media()).getUploadStatus()).isEqualTo("DELETED");
 }

 @Test void failedStagingReleasesReservationAndRemovesPartialFile() throws Exception {
  long missionId=mission("EXECUTE_ACTION","CAPTURE_MEDIA",Map.of("schemaVersion",1,"mode","SNAPSHOT"));
  long id=input(command(missionId)).path("media_id").asLong();
  long published=jdbc.queryForObject("select published_bytes from media_quota_account where account_id='vps'",Long.class);
  long reserved=jdbc.queryForObject("select reserved_bytes from media_quota_account where account_id='vps'",Long.class);
  doAnswer(call->{String token=call.getArgument(0);stagedBytes.put(token,new byte[]{1,2});
   throw new java.nio.file.FileSystemException("staging",null,"No space left on device (injected)");})
   .when(storage).stage(anyString(),any(),anyLong());
  mvc.perform(multipart("/api/gateway/robots/{robotId}/media/{mediaId}/upload",robot,id)
   .file(new MockMultipartFile("file","capture.jpg","image/jpeg",new byte[]{1,2,3,4}))
   .header("X-Robot-Gateway-Key","retention-test-key"))
   .andExpect(status().isBadGateway()).andExpect(jsonPath("$.code").value("MEDIA_STORAGE_UPLOAD_FAILED"));
  assertThat(row(id).getUploadStatus()).isNotEqualTo("AVAILABLE");
  assertThat(stagedBytes).isEmpty();
  assertThat(jdbc.queryForObject("select published_bytes from media_quota_account where account_id='vps'",Long.class)).isEqualTo(published);
  assertThat(jdbc.queryForObject("select reserved_bytes from media_quota_account where account_id='vps'",Long.class)).isEqualTo(reserved);
  assertThat(jdbc.queryForObject("select status from media_storage_operation where media_id=?",String.class,id)).isEqualTo("ABORTED");
  verify(storage,never()).publish(anyString(),anyString(),any());
 }

 @Test void deleteWaitsUntilOpenDownloadIsClosed() throws Exception {
  long id=capture();long published=jdbc.queryForObject("select published_bytes from media_quota_account where account_id='vps'",Long.class);
  var file=uploads.download(owner,id);var stream=file.stream();var started=new java.util.concurrent.CountDownLatch(1);
  var pool=java.util.concurrent.Executors.newSingleThreadExecutor();
  try {
   var deletion=pool.submit(()->{started.countDown();mediaService.delete(owner,id);});
   assertThat(started.await(5,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
   assertThatThrownBy(()->deletion.get(300,java.util.concurrent.TimeUnit.MILLISECONDS)).isInstanceOf(java.util.concurrent.TimeoutException.class);
   assertThat(stream.readAllBytes()).containsExactly(new byte[3000]);
   assertThat(row(id).getUploadStatus()).isEqualTo("AVAILABLE");
   assertThat(jdbc.queryForObject("select published_bytes from media_quota_account where account_id='vps'",Long.class)).isEqualTo(published);
   verify(storage,never()).delete(anyString());
   stream.close();deletion.get(10,java.util.concurrent.TimeUnit.SECONDS);
   assertThat(row(id).getUploadStatus()).isEqualTo("DELETED");
   assertThat(jdbc.queryForObject("select published_bytes from media_quota_account where account_id='vps'",Long.class)).isEqualTo(published-3000);
   mediaService.delete(owner,id);verify(storage,times(1)).delete(anyString());
  } finally {stream.close();pool.shutdownNow();}
 }

 @Test void retentionWaitsUntilOpenDownloadIsClosed() throws Exception {
  var e=evidence(true);long id=e.media();
  long published=jdbc.queryForObject("select published_bytes from media_quota_account where account_id='vps'",Long.class);
  var stream=uploads.download(owner,id).stream();var started=new java.util.concurrent.CountDownLatch(1);
  var pool=java.util.concurrent.Executors.newSingleThreadExecutor();
  try {
   var retention=pool.submit(()->{started.countDown();return cleanup.run(days(8),false);});
   assertThat(started.await(5,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
   assertThatThrownBy(()->retention.get(300,java.util.concurrent.TimeUnit.MILLISECONDS)).isInstanceOf(java.util.concurrent.TimeoutException.class);
   assertThat(stream.readAllBytes()).containsExactly(new byte[2000]);
   assertThat(row(id).getUploadStatus()).isEqualTo("AVAILABLE");
   verify(storage,never()).delete(anyString());
   stream.close();assertThat(retention.get(10,java.util.concurrent.TimeUnit.SECONDS).deleted()).isEqualTo(1);
   assertThat(row(id).getUploadStatus()).isEqualTo("DELETED");
   assertThat(jdbc.queryForObject("select published_bytes from media_quota_account where account_id='vps'",Long.class)).isEqualTo(published-2000);
   assertThat(cleanup.run(days(8),false).deleted()).isZero();verify(storage,times(1)).delete(anyString());
  } finally {stream.close();pool.shutdownNow();}
 }

 @Test void ownerDeleteWaitsForRealRetentionTransactionAndDoesNotDeleteTwice() throws Exception {
  var e=evidence(true);
  var entered=new java.util.concurrent.CountDownLatch(1);
  var release=new java.util.concurrent.CountDownLatch(1);
  var started=new java.util.concurrent.CountDownLatch(1);
  doAnswer(call->{entered.countDown();if(!release.await(10,java.util.concurrent.TimeUnit.SECONDS))throw new java.io.IOException("test timeout");mediaBytes.remove((String)call.getArgument(0));return null;})
    .when(storage).delete(anyString());
  var pool=java.util.concurrent.Executors.newFixedThreadPool(2);
  try {
   var retained=pool.submit(()->cleanup.run(days(8),false));
   assertThat(entered.await(10,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
   var deleted=pool.submit(()->{started.countDown();mediaService.delete(owner,e.media());});
   assertThat(started.await(5,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
   assertThatThrownBy(()->deleted.get(300,java.util.concurrent.TimeUnit.MILLISECONDS))
     .isInstanceOf(java.util.concurrent.TimeoutException.class);
   release.countDown();
   assertThat(retained.get(10,java.util.concurrent.TimeUnit.SECONDS).deleted()).isEqualTo(1);
   deleted.get(10,java.util.concurrent.TimeUnit.SECONDS);
   assertThat(row(e.media()).getUploadStatus()).isEqualTo("DELETED");
   verify(storage,times(1)).delete(anyString());
  } finally {release.countDown();pool.shutdownNow();}
 }

 @Test void pinWaitingForRetentionRechecksDeletedState() throws Exception {
  var e=evidence(true);var entered=new java.util.concurrent.CountDownLatch(1);var release=new java.util.concurrent.CountDownLatch(1);
  doAnswer(call->{entered.countDown();if(!release.await(10,java.util.concurrent.TimeUnit.SECONDS))throw new java.io.IOException("test timeout");mediaBytes.remove((String)call.getArgument(0));return null;})
    .when(storage).delete(anyString());
  var pool=java.util.concurrent.Executors.newFixedThreadPool(2);
  try {
   var retained=pool.submit(()->cleanup.run(days(8),false));
   assertThat(entered.await(10,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
   var pin=pool.submit(()->mediaService.pin(owner,e.media(),true));
   assertThatThrownBy(()->pin.get(300,java.util.concurrent.TimeUnit.MILLISECONDS)).isInstanceOf(java.util.concurrent.TimeoutException.class);
   release.countDown();assertThat(retained.get(10,java.util.concurrent.TimeUnit.SECONDS).deleted()).isEqualTo(1);
   assertThatThrownBy(()->pin.get(10,java.util.concurrent.TimeUnit.SECONDS)).hasCauseInstanceOf(com.hsmibot.common.api.ApiException.class);
   assertThat(row(e.media()).getUploadStatus()).isEqualTo("DELETED");assertThat(row(e.media()).isPinned()).isFalse();
  } finally {release.countDown();pool.shutdownNow();}
 }

 @Test void missingDownloadWaitingForDeleteCannotOverwriteDeletedState() throws Exception {
  long id=capture();var entered=new java.util.concurrent.CountDownLatch(1);var release=new java.util.concurrent.CountDownLatch(1);
  doAnswer(call->{entered.countDown();if(!release.await(10,java.util.concurrent.TimeUnit.SECONDS))throw new java.io.IOException("test timeout");mediaBytes.remove((String)call.getArgument(0));return null;})
    .when(storage).delete(anyString());
  var pool=java.util.concurrent.Executors.newFixedThreadPool(2);
  try {
   var deletion=pool.submit(()->mediaService.delete(owner,id));
   assertThat(entered.await(10,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
   var download=pool.submit(()->uploads.download(owner,id));
   assertThatThrownBy(()->download.get(300,java.util.concurrent.TimeUnit.MILLISECONDS)).isInstanceOf(java.util.concurrent.TimeoutException.class);
   release.countDown();deletion.get(10,java.util.concurrent.TimeUnit.SECONDS);
   assertThatThrownBy(()->download.get(10,java.util.concurrent.TimeUnit.SECONDS)).hasCauseInstanceOf(com.hsmibot.common.api.ApiException.class);
   assertThat(row(id).getUploadStatus()).isEqualTo("DELETED");
  } finally {release.countDown();pool.shutdownNow();}
 }

 @Test void retentionWaitsForRealOwnerDeleteAndRechecksEligibility() throws Exception {
  var e=evidence(true);
  var entered=new java.util.concurrent.CountDownLatch(1);
  var release=new java.util.concurrent.CountDownLatch(1);
  var started=new java.util.concurrent.CountDownLatch(1);
  doAnswer(call->{entered.countDown();if(!release.await(10,java.util.concurrent.TimeUnit.SECONDS))throw new java.io.IOException("test timeout");mediaBytes.remove((String)call.getArgument(0));return null;})
    .when(storage).delete(anyString());
  var pool=java.util.concurrent.Executors.newFixedThreadPool(2);
  try {
   var deleted=pool.submit(()->mediaService.delete(owner,e.media()));
   assertThat(entered.await(10,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
   var retained=pool.submit(()->{started.countDown();return cleanup.run(days(8),false);});
   assertThat(started.await(5,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
   assertThatThrownBy(()->retained.get(300,java.util.concurrent.TimeUnit.MILLISECONDS))
     .isInstanceOf(java.util.concurrent.TimeoutException.class);
   release.countDown();
   deleted.get(10,java.util.concurrent.TimeUnit.SECONDS);
   assertThat(retained.get(10,java.util.concurrent.TimeUnit.SECONDS).deleted()).isZero();
   assertThat(row(e.media()).getUploadStatus()).isEqualTo("DELETED");
   verify(storage,times(1)).delete(anyString());
  } finally {release.countDown();pool.shutdownNow();}
 }

 @Test void ownerDeleteWaitsForMutexBeforeTakingDatabaseRowLock() throws Exception {
  long id=capture();
  assertMutationWaitsForMutexBeforeDatabase(id, ()->{mediaService.delete(owner,id);return null;});
  assertThat(row(id).getUploadStatus()).isEqualTo("DELETED");
 }

 @Test void retentionWaitsForMutexBeforeTakingDatabaseRowLock() throws Exception {
  long id=evidence(true).media();
  assertMutationWaitsForMutexBeforeDatabase(id, ()->cleanup.run(days(8),false));
  assertThat(row(id).getUploadStatus()).isEqualTo("DELETED");
 }

 @Test void pinWaitsForMutexBeforeTakingDatabaseRowLock() throws Exception {
  long id=capture();
  assertMutationWaitsForMutexBeforeDatabase(id, ()->mediaService.pin(owner,id,true));
  assertThat(row(id).isPinned()).isTrue();
 }

 @Test void uploadStatusWaitsForMutexBeforeTakingDatabaseRowLock() throws Exception {
  long id=evidence(true).reserved()[1];
  assertMutationWaitsForMutexBeforeDatabase(id, ()->mediaService.uploadStatus(owner,id,new MediaUploadStatusRequest("PENDING",null)));
  assertThat(row(id).getUploadStatus()).isEqualTo("PENDING");
 }

 @Test void uploadStatusAllowsNonterminalRetriesButNeverRevivesDeleted() throws Exception {
  long id=capture();
  for(var pair:List.of(new String[]{"PENDING","PENDING"},new String[]{"UPLOADING","FAILED"},new String[]{"FAILED","PENDING"})){
   new TransactionTemplate(manager).executeWithoutResult(tx->{var m=media.lockById(id).orElseThrow();m.setUploadStatus(pair[0]);});
   assertThat(mediaService.uploadStatus(owner,id,new MediaUploadStatusRequest(pair[1],null)).uploadStatus()).isEqualTo(pair[1]);
  }
  for(String terminal:List.of("AVAILABLE","MISSING","DELETED")){
   new TransactionTemplate(manager).executeWithoutResult(tx->{var m=media.lockById(id).orElseThrow();m.setUploadStatus(terminal);});
   assertThatThrownBy(()->mediaService.uploadStatus(owner,id,new MediaUploadStatusRequest("PENDING",null)))
     .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Invalid upload status transition");
   assertThat(row(id).getUploadStatus()).isEqualTo(terminal);
  }
 }

 @Test void missingDownloadWaitsForMutexBeforeTakingDatabaseRowLock() throws Exception {
  long id=capture(); String key=row(id).getObjectKey(); when(storage.exists(key)).thenReturn(false);
  assertMutationWaitsForMutexBeforeDatabase(id, ()->uploads.download(owner,id));
  assertThat(row(id).getUploadStatus()).isEqualTo("MISSING");
 }

 @Test void gatewayUploadWaitsForMutexBeforeTakingDatabaseRowLock() throws Exception {
  long id=evidence(true).reserved()[1];
  assertMutationWaitsForMutexBeforeDatabase(id, ()->uploads.uploadFromGateway(robot,id,new MockMultipartFile("file","f.jpg","image/jpeg",new byte[]{1,2})));
  assertThat(row(id).getUploadStatus()).isEqualTo("AVAILABLE");
 }

 @Test void retentionClassificationWaitsForMutexBeforeTakingDatabaseRowLock() throws Exception {
  long id=evidence(true).media();
  assertMutationWaitsForMutexBeforeDatabase(id, ()->{retentionTx(id,"KNOWN");return null;});
  assertThat(row(id).getRetentionClass()).isEqualTo("KNOWN");
 }

 private void assertMutationWaitsForMutexBeforeDatabase(long id, java.util.concurrent.Callable<?> action) throws Exception {
  var held=new java.util.concurrent.CountDownLatch(1);var release=new java.util.concurrent.CountDownLatch(1);
  var started=new java.util.concurrent.CountDownLatch(1);var pool=java.util.concurrent.Executors.newFixedThreadPool(2);
  try {
   var holder=pool.submit(()->operationLock.withLock(id,()->{held.countDown();try{if(!release.await(10,java.util.concurrent.TimeUnit.SECONDS))throw new IllegalStateException("test timeout");}catch(InterruptedException ex){Thread.currentThread().interrupt();throw new IllegalStateException(ex);}return null;}));
   assertThat(held.await(10,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
   var mutation=pool.submit(()->{started.countDown();return action.call();});
   assertThat(started.await(5,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
   assertThatThrownBy(()->mutation.get(300,java.util.concurrent.TimeUnit.MILLISECONDS)).isInstanceOf(java.util.concurrent.TimeoutException.class);
   Boolean rowLockAvailable=new TransactionTemplate(manager).execute(tx->media.lockById(id).isPresent());
   assertThat(rowLockAvailable).isTrue();
   release.countDown();holder.get(10,java.util.concurrent.TimeUnit.SECONDS);mutation.get(10,java.util.concurrent.TimeUnit.SECONDS);
  } finally {release.countDown();pool.shutdownNow();}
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

 @Test void retentionSkipsMediaWithoutFinalizedUploadAccounting() throws Exception {
  var e=evidence(true);
  jdbc.update("delete from media_quota_reservation where operation_id in (select operation_id from media_storage_operation where media_id=?)",e.media());
  jdbc.update("delete from media_storage_operation where media_id=?",e.media());

  var report=cleanup.run(days(8),false);

  assertThat(report.candidates()).isZero();
  assertThat(row(e.media()).getUploadStatus()).isEqualTo("AVAILABLE");
  verify(storage,never()).delete(anyString());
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

 @Test void httpDownloadStreamsLargeObjectAndClosesSourceWhenClientDisconnects() throws Exception {
  long id=capture();
  upload(id,3000);
  String key=row(id).getObjectKey();
  long total=16L*1024*1024;
  jdbc.update("update media set storage_size_bytes=? where media_id=?",total,id);
  var opened=new java.util.concurrent.CopyOnWriteArrayList<TrackingInputStream>();
  doAnswer(call->{var stream=new TrackingInputStream(total);opened.add(stream);return stream;})
    .when(storage).open(key);
  var client=HttpClient.newHttpClient();
  var request=HttpRequest.newBuilder(URI.create("http://localhost:"+serverPort+"/api/media/"+id+"/content"))
    .header("Authorization","Bearer "+accessToken(owner)).GET().build();

  var response=client.send(request,HttpResponse.BodyHandlers.ofInputStream());

  assertThat(response.statusCode()).isEqualTo(200);
  assertThat(response.headers().firstValueAsLong("Content-Length")).hasValue(total);
  try(var body=response.body()) {
   assertThat(body.read()).isEqualTo(0);
   assertThat(opened.getFirst().bytesRead()).isLessThan(total);
   byte[] buffer=new byte[32*1024];long count=1;int read;
   while((read=body.read(buffer))!=-1)count+=read;
   assertThat(count).isEqualTo(total);
  }
  assertThat(opened.getFirst().isClosed()).isTrue();

  var disconnected=client.send(request,HttpResponse.BodyHandlers.ofInputStream());
  assertThat(disconnected.statusCode()).isEqualTo(200);
  try(var body=disconnected.body()){assertThat(body.read()).isEqualTo(0);}
  long deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(10);
  while(!opened.getLast().isClosed()&&System.nanoTime()<deadline)Thread.sleep(10);
  assertThat(opened.getLast().isClosed()).isTrue();
 }

 @Test void httpDownloadOfMissingMediaReturnsNotFound() throws Exception {
  var request=HttpRequest.newBuilder(URI.create("http://localhost:"+serverPort+
      "/api/media/9223372036854775807/content"))
    .header("Authorization","Bearer "+accessToken(owner)).GET().build();

  var response=HttpClient.newHttpClient().send(request,HttpResponse.BodyHandlers.discarding());

  assertThat(response.statusCode()).isEqualTo(404);
 }

 String accessToken(Long accountId) {
  var now=Instant.now();
  var claims=org.springframework.security.oauth2.jwt.JwtClaimsSet.builder()
    .issuer(authProperties.issuer()).issuedAt(now).expiresAt(now.plusSeconds(60))
    .subject(accountId.toString()).claim("token_use","access").build();
  return jwtEncoder.encode(org.springframework.security.oauth2.jwt.JwtEncoderParameters.from(
    org.springframework.security.oauth2.jwt.JwsHeader.with(
      org.springframework.security.oauth2.jose.jws.MacAlgorithm.HS256).build(),claims)).getTokenValue();
 }

 private static final class TrackingInputStream extends InputStream {
  private final long total;
  private volatile long bytesRead;
  private volatile boolean closed;
  private TrackingInputStream(long total){this.total=total;}
  @Override public int read(){
   if(bytesRead>=total)return -1;
   bytesRead++;
   return 0;
  }
  @Override public int read(byte[] bytes,int offset,int length){
   if(bytesRead>=total)return -1;
   int count=(int)Math.min(length,total-bytesRead);
   Arrays.fill(bytes,offset,offset+count,(byte)0);
   bytesRead+=count;
   return count;
  }
  @Override public void close(){closed=true;}
  long bytesRead(){return bytesRead;}
  boolean isClosed(){return closed;}
 }
}
