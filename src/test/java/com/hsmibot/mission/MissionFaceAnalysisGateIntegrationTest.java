package com.hsmibot.mission;

import com.hsmibot.account.entity.*;
import com.hsmibot.account.repository.AccountRepository;
import com.hsmibot.common.api.ApiException;
import com.hsmibot.house.entity.*;
import com.hsmibot.house.repository.*;
import com.hsmibot.mapping.entity.RobotMap;
import com.hsmibot.mapping.repository.MapRepository;
import com.hsmibot.media.repository.MediaRepository;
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
import org.springframework.http.HttpStatus;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * FACE_ANALYSIS_ENABLED=false (the production default today): an onDetect Mission is refused at start, before any
 * GatewayCommand, Media reservation or Mission Event exists, so it can never sit RUNNING waiting for the idle worker.
 */
@SpringBootTest(properties={"app.robot.mqtt.enabled=false","app.schedule.enabled=false","app.auth.allow-account-header=false",
    "app.face.analysis.enabled=false"})
@ActiveProfiles("test")
class MissionFaceAnalysisGateIntegrationTest {
 @Autowired AccountRepository accounts; @Autowired HouseRepository houses; @Autowired HouseMemberRepository members;
 @Autowired RobotRepository robots; @Autowired MapRepository maps;
 @Autowired WorkflowRepository workflows; @Autowired WorkflowTaskRepository tasks; @Autowired TaskStepRepository definitions;
 @Autowired GatewayCommandRepository commands; @Autowired MissionEventRepository events; @Autowired MediaRepository media;
 @Autowired MissionService service; @Autowired MissionExecutionService execution; @Autowired MqttCommandService mqtt;
 @Autowired MqttContract contract; @Autowired MqttSettings settings; @Autowired JsonMapper json; @Autowired PlatformTransactionManager manager;
 @MockitoBean MqttWire wire;
 static final Map<String,Object> ON_DETECT=Map.of("captureEvidence",true,"captureMode","BEST_SHOT","durationSeconds",4,"maxImages",3,"upload",true);
 Long owner,house,robot;

 @BeforeEach void fixture(){
  new TransactionTemplate(manager).executeWithoutResult(tx->{
   var a=new Account();a.setEmail(UUID.randomUUID()+"@example.com");a.setFullName("Gate owner");a.setStatus(AccountStatus.ACTIVE);a.setEmailVerifiedAt(Instant.now());owner=accounts.saveAndFlush(a).getAccountId();
   var h=new House();h.setOwnerAccount(a);h.setHouseName("Gate house");h.setStatus("ACTIVE");house=houses.saveAndFlush(h).getHouseId();
   var member=new HouseMember();member.setHouse(h);member.setAccount(a);member.setRole(MemberRole.OWNER);member.setStatus(MemberStatus.ACTIVE);member.setDisplayName("Owner");members.save(member);
   var m=new RobotMap();m.setHouse(h);m.setMapName("Classroom");m.setStatus("READY");m.setRobotMapKey("map_"+UUID.randomUUID());m.setFrameId("map");
   m.setOriginYaw(BigDecimal.ZERO);m.setBundleKey(UUID.randomUUID().toString());maps.saveAndFlush(m);
   var r=new Robot();r.setHouse(h);r.setStatus("OFFLINE");r.setSerialNumber(UUID.randomUUID().toString());houses.findById(house).ifPresent(x->{x.setActiveMapId(m.getMapId());houses.saveAndFlush(x);});robot=robots.saveAndFlush(r).getRobotId();
  });
  settings.setEnabled(true);settings.setRobotDatabaseId(robot);
  when(wire.ready()).thenReturn(true);
 }
 @AfterEach void disable(){settings.setEnabled(false);}

 record Spec(String name,String type,String action,Map<String,Object> config,int timeout){}
 static Spec waitStep(){return new Spec("Chờ","CONDITION","WAIT",Map.of("schemaVersion",1,"durationSeconds",1),30);}
 static Spec detect(Map<String,Object> config){return new Spec("Có người?","SENSE_AND_DETECT","ANALYZE_VISION",config,15);}

 Long mission(Spec... specs){
  var workflowId=new TransactionTemplate(manager).execute(tx->{
   var w=new Workflow();w.setHouse(houses.findById(house).orElseThrow());w.setWorkflowKey(UUID.randomUUID());w.setVersionNo(1);w.setWorkflowName("Gate");w.setWorkflowType("PATROL");w.setStatus(WorkflowStatus.ACTIVE);w.setVariableContract(Map.of());w=workflows.saveAndFlush(w);
   var t=new WorkflowTask();t.setWorkflow(w);t.setSequenceNo(1);t.setTaskName("Task 1");t.setStatus(DefinitionStatus.ENABLED);t.setRequired(true);t=tasks.saveAndFlush(t);
   int seq=1;for(var s:specs){
    var d=new TaskStep();d.setWorkflowTask(t);d.setSequenceNo(seq++);d.setStepName(s.name());d.setStepType(s.type());d.setAction(s.action());d.setStatus(DefinitionStatus.ENABLED);
    d.setStaticConfig(new LinkedHashMap<>(s.config()));d.setInputContract(Map.of());d.setOutputMapping(Map.of());d.setTimeoutSeconds(s.timeout());d.setRetryCount(0);definitions.saveAndFlush(d);
   }
   return w.getWorkflowId();
  });
  return service.create(owner,house,new MissionDtos.Create(robot,"Gate","MANUAL",null,null,workflowId)).id();
 }
 String missionStatus(Long id){return service.get(owner,id).status();}

 @Test void onDetectIsRefusedBeforeAnyRobotCommandWhileAnalysisIsDisabled(){
  long mediaBefore=media.count(),eventsBefore=events.count();
  // A WAIT ahead of the vision step must not be dispatched either: the whole Mission is refused at admission.
  var id=mission(waitStep(),detect(Map.of("schemaVersion",1,"mode","PERSON_DETECTION","minConfidence",0.5,"onDetect",ON_DETECT)));
  assertThatThrownBy(()->execution.start(owner,id)).isInstanceOfSatisfying(ApiException.class,e->{
   assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT);
   assertThat(e.code()).isEqualTo("FACE_ANALYSIS_DISABLED");
   assertThat(e.getMessage()).contains("Có người?");
  });
  assertThat(missionStatus(id)).as("never RUNNING").isEqualTo("QUEUED");
  assertThat(commands.forMission(id)).as("no GatewayCommand, so nothing in the MQTT outbox").isEmpty();
  assertThat(execution.detail(owner,id).steps()).allSatisfy(s->assertThat(s.status()).isEqualTo("PENDING"));
  assertThat(media.count()).as("no evidence Media reserved").isEqualTo(mediaBefore);
  assertThat(events.count()).as("no PERSON_EVIDENCE_CAPTURED event").isEqualTo(eventsBefore);
  verify(wire,never()).publish(anyString(),anyString(),anyLong());
  // As for any refused start, the QUEUED Mission is cancelled locally and frees the robot.
  execution.cancel(owner,id,null);
  assertThat(missionStatus(id)).isEqualTo("CANCELLED");
 }

 @Test void plainPersonDetectionStillRunsWhileAnalysisIsDisabled(){
  var id=mission(detect(Map.of("schemaVersion",1,"mode","PERSON_DETECTION","minConfidence",0.5)));
  execution.start(owner,id);
  var c=commands.forMission(id).getLast();
  var payload=mqtt.prepare(id);
  assertThat(payload).isNotNull();
  var sent=json.readTree(payload.payload()).path("commands");
  assertThat(sent).hasSize(1);
  assertThat(sent.get(0).path("commandId").asLong()).isEqualTo(c.getCommandId());
  assertThat(sent.get(0).path("input").has("on_detect")).isFalse();
  var stepId=new TransactionTemplate(manager).execute(tx->commands.findById(c.getCommandId()).orElseThrow().getMissionStep().getMissionStepId());
  var out=json.createObjectNode().put("action","ANALYZE_VISION").put("mode","PERSON_DETECTION").put("detected",true).put("count",1).put("max_confidence",0.88)
   .putNull("recognition_status").putNull("person_id").putNull("unknown_person");
  var result=json.createObjectNode().put("schemaVersion",2).put("type","STEP_RESULT").put("robotId","hsmibot").put("commandId",c.getCommandId())
   .put("missionId",id).put("missionStepId",stepId).put("status","SUCCEEDED");
  result.set("output",out);result.putNull("error");
  mqtt.receive(contract.parse(result.toString().getBytes(),"STEP_RESULT"));
  assertThat(missionStatus(id)).isEqualTo("COMPLETED");
 }
}
