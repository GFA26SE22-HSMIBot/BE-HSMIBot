package com.hsmibot.mission;

import com.hsmibot.account.entity.*;
import com.hsmibot.account.repository.AccountRepository;
import com.hsmibot.house.entity.*;
import com.hsmibot.house.repository.*;
import com.hsmibot.mission.api.MissionDtos;
import com.hsmibot.mission.entity.*;
import com.hsmibot.mission.repository.*;
import com.hsmibot.mission.service.MissionService;
import com.hsmibot.mission.execution.MissionExecutionService;
import com.hsmibot.robot.entity.Robot;
import com.hsmibot.robot.repository.RobotRepository;
import com.hsmibot.schedule.dto.ScheduleDtos;
import com.hsmibot.workflow.entity.*;
import com.hsmibot.workflow.repository.*;
import com.hsmibot.workflow.mqtt.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.json.JsonMapper;
import java.time.*;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties={"app.robot.mqtt.enabled=false","app.schedule.enabled=false","app.auth.allow-account-header=false"})
@AutoConfigureMockMvc @ActiveProfiles("test")
class MissionRuntimeIntegrationTest {
 @Autowired AccountRepository accounts; @Autowired HouseRepository houses; @Autowired HouseMemberRepository members;
 @Autowired RobotRepository robots; @Autowired WorkflowRepository workflows; @Autowired WorkflowTaskRepository tasks;
 @Autowired TaskStepRepository definitions; @Autowired MissionRepository missions; @Autowired MissionStepRepository steps;
 @Autowired GatewayCommandRepository commands; @Autowired GatewayMessageRepository messages;
 @Autowired MissionService service; @Autowired MissionExecutionService execution; @Autowired MqttCommandService mqtt;
 @Autowired MqttContract contract; @Autowired MqttSettings settings; @Autowired JsonMapper json; @Autowired MockMvc mvc;
 @Autowired PlatformTransactionManager manager;
 @Autowired com.hsmibot.schedule.service.ScheduleService schedules;
 @Autowired com.hsmibot.schedule.repository.ScheduleRepository scheduleRepository;
 @Autowired com.hsmibot.schedule.repository.ScheduleExecutionRepository scheduleExecutions;
 Long owner,house,robot,workflow;
 @BeforeEach void fixture(){
  new TransactionTemplate(manager).executeWithoutResult(tx->{
   var a=new Account();a.setEmail(UUID.randomUUID()+"@example.com");a.setFullName("Fixture owner");a.setStatus(AccountStatus.ACTIVE);a.setEmailVerifiedAt(Instant.now());owner=accounts.saveAndFlush(a).getAccountId();
   var h=new House();h.setOwnerAccount(a);h.setHouseName("Fixture house");h.setStatus("ACTIVE");house=houses.saveAndFlush(h).getHouseId();
   var member=new HouseMember();member.setHouse(h);member.setAccount(a);member.setRole(MemberRole.OWNER);member.setStatus(MemberStatus.ACTIVE);member.setDisplayName("Owner");members.save(member);
   var r=new Robot();r.setHouse(h);r.setStatus("ONLINE");r.setLastSeenAt(LocalDateTime.now(ZoneOffset.UTC));r.setSerialNumber(UUID.randomUUID().toString());robot=robots.saveAndFlush(r).getRobotId();
   var w=new Workflow();w.setHouse(h);w.setWorkflowKey(UUID.randomUUID());w.setVersionNo(1);w.setWorkflowName("Wait");w.setWorkflowType("PATROL");w.setStatus(WorkflowStatus.ACTIVE);w.setVariableContract(Map.of());workflow=workflows.saveAndFlush(w).getWorkflowId();
   var t=new WorkflowTask();t.setWorkflow(w);t.setSequenceNo(1);t.setTaskName("Wait task");t.setStatus(DefinitionStatus.ENABLED);t.setRequired(true);tasks.saveAndFlush(t);
   var s=new TaskStep();s.setWorkflowTask(t);s.setSequenceNo(1);s.setStepName("Wait step");s.setStepType("CONDITION");s.setAction("WAIT");s.setStatus(DefinitionStatus.ENABLED);s.setStaticConfig(Map.of("schemaVersion",1,"duration_seconds",1));s.setInputContract(Map.of());s.setOutputMapping(Map.of());s.setTimeoutSeconds(120);s.setRetryCount(0);definitions.saveAndFlush(s);
  });settings.setEnabled(true);settings.setRobotDatabaseId(robot);
 }
 @AfterEach void disable(){settings.setEnabled(false);}
 MissionDtos.Create request(){return new MissionDtos.Create(robot,"Test mission","MANUAL",null,null,workflow);}
 Long create(){return service.create(owner,house,request()).id();}
 GatewayCommand command(Long id){return commands.forMission(id).getFirst();}
 String result(GatewayCommand c,String status){var n=new TransactionTemplate(manager).execute(tx->json.readTree(contract.command(commands.findById(c.getCommandId()).orElseThrow())));var out=json.createObjectNode();for(String k:List.of("schemaVersion","robotId","commandId","missionId","missionStepId"))out.set(k,n.get(k));out.put("type","STEP_RESULT");out.put("status",status);if(status.equals("SUCCEEDED")){out.putObject("output").put("duration_seconds",1);out.putNull("error");}else{out.putNull("output");out.put("error","fixture failure");}return out.toString();}
 @Test void missionOwnsSnapshotAndQueuesASecondMission(){
  Long id=create();Long next=create();
  assertThat(execution.detail(owner,id).steps()).hasSize(1);assertThat(execution.detail(owner,id).snapshot()).containsKey("workflow");
  assertThat(service.get(owner,next).status()).isEqualTo("QUEUED");
  assertThatThrownBy(()->execution.start(owner,next)).hasMessageContaining("tới lượt");
  execution.start(owner,id);
  assertThat(service.get(owner,id).status()).isEqualTo("RUNNING");
 }
 @Autowired com.hsmibot.robot.service.TeleopService teleop;
 @Test void startingAMissionFencesATeleopAdmissionCachedWhileItWasQueued(){
  Long id=create();
  // Admitted and cached (QUEUED owns no motion); refused only because this test has no MQTT wire.
  var queued=Assertions.assertThrows(com.hsmibot.common.api.ApiException.class,()->teleop.dispatchTeleop(owner,house,
    new com.hsmibot.robot.api.TeleopRequest(0.15,0.0,robot,"web-runtime",1L)));
  assertThat(queued.code()).isEqualTo("TELEOP_UNAVAILABLE");
  execution.start(owner,id);
  var running=Assertions.assertThrows(com.hsmibot.common.api.ApiException.class,()->teleop.dispatchTeleop(owner,house,
    new com.hsmibot.robot.api.TeleopRequest(0.15,0.0,robot,"web-runtime",2L)));
  assertThat(running.code()).isEqualTo("ROBOT_BUSY");
 }
 @Test void aFinishedMissionStartsTheOldestQueuedOne(){
  Long first=create();Long second=create();
  execution.start(owner,first);var c=command(first);mqtt.prepare(first);
  mqtt.receive(contract.parse(result(c,"SUCCEEDED").getBytes(java.nio.charset.StandardCharsets.UTF_8),"STEP_RESULT"));
  assertThat(service.get(owner,first).status()).isEqualTo("COMPLETED");
  assertThat(service.get(owner,second).status()).isEqualTo("RUNNING");
 }
 @Test void missionSnapshotDoesNotChangeWhenTheWorkflowDefinitionIsEditedLater(){
  Long id=create();
  var before=execution.detail(owner,id);
  assertThat(((Map<?,?>)before.snapshot().get("workflow")).get("name")).isEqualTo("Wait");

  var definition=workflows.findById(workflow).orElseThrow();
  definition.setWorkflowName("Changed after mission creation");
  workflows.saveAndFlush(definition);

  var after=execution.detail(owner,id);
  assertThat(((Map<?,?>)after.snapshot().get("workflow")).get("name")).isEqualTo("Wait");
  assertThat(after.steps()).singleElement().extracting(com.hsmibot.mission.execution.MissionExecutionService.StepDetail::inputData)
      .asString().contains("Wait step");
 }
 @Test void idempotentCreationReturnsSameMission(){var first=service.create(owner,house,request(),"same-key");assertThat(service.create(owner,house,request(),"same-key").id()).isEqualTo(first.id());}
 @Test void genuineResultCompletesMissionAndDuplicateIsStable(){Long id=create();execution.start(owner,id);var c=command(id);var publication=mqtt.prepare(id);assertThat(publication.payload()).contains("\"type\":\"WORKFLOW\"","\"missionId\":"+id).doesNotContain("workflowRunId");var n=contract.parse(result(c,"SUCCEEDED").getBytes(java.nio.charset.StandardCharsets.UTF_8),"STEP_RESULT");String ack=mqtt.receive(n);assertThat(mqtt.receive(n)).isEqualTo(ack);assertThat(service.get(owner,id).status()).isEqualTo("COMPLETED");assertThat(commands.findById(c.getCommandId()).orElseThrow().getStatus()).isEqualTo("ACKED");}
 @Test void conflictingTerminalResultCannotOverwrite(){Long id=create();execution.start(owner,id);var c=command(id);mqtt.prepare(id);mqtt.receive(contract.parse(result(c,"SUCCEEDED").getBytes(),"STEP_RESULT"));assertThatThrownBy(()->mqtt.receive(contract.parse(result(c,"FAILED").getBytes(),"STEP_RESULT"))).hasMessageContaining("MQTT");assertThat(service.get(owner,id).status()).isEqualTo("COMPLETED");}
 @Test void cancelBeforePublishCompletesLocally(){Long id=create();execution.start(owner,id);execution.cancel(owner,id,"cancel");assertThat(service.get(owner,id).status()).isEqualTo("CANCELLED");assertThat(mqtt.prepare(id)).isNull();}
 @Test void cancelAfterPublishWaitsForRobotEvidence(){Long id=create();execution.start(owner,id);var c=command(id);mqtt.prepare(id);execution.cancel(owner,id,"cancel");assertThat(service.get(owner,id).status()).isEqualTo("CANCEL_REQUESTED");assertThat(mqtt.prepare(id)).isNull();Long queued=create();assertThat(service.get(owner,queued).status()).isEqualTo("QUEUED");mqtt.receive(contract.parse(result(c,"SUCCEEDED").getBytes(),"STEP_RESULT"));assertThat(service.get(owner,id).status()).isEqualTo("COMPLETED");assertThat(service.get(owner,queued).status()).isEqualTo("RUNNING");}
 @Test void expiredDispatchedCommandRetainsOccupancyAndLateEvidenceResolves(){Long id=create();execution.start(owner,id);var c=command(id);mqtt.prepare(id);new TransactionTemplate(manager).executeWithoutResult(tx->commands.findById(c.getCommandId()).orElseThrow().setExpiresAt(LocalDateTime.now(ZoneOffset.UTC).minusSeconds(1)));assertThat(mqtt.prepare(id)).isNull();assertThat(service.get(owner,id).status()).isEqualTo("RECONCILING");mqtt.receive(contract.parse(result(c,"SUCCEEDED").getBytes(),"STEP_RESULT"));assertThat(service.get(owner,id).status()).isEqualTo("COMPLETED");}
 @Test void httpRequiresJwtAndHouseMembership() throws Exception{
  mvc.perform(post("/api/houses/"+house+"/missions").contentType("application/json").content(json.writeValueAsString(request()))).andExpect(status().isUnauthorized());
  mvc.perform(post("/api/houses/"+house+"/missions").with(jwt().jwt(j->j.subject("999999"))).contentType("application/json").content(json.writeValueAsString(request()))).andExpect(status().isUnauthorized());
  mvc.perform(post("/api/houses/"+house+"/missions").with(jwt().jwt(j->j.subject(owner.toString()))).contentType("application/json").content(json.writeValueAsString(request()))).andExpect(status().isCreated()).andExpect(jsonPath("$.data.status").value("QUEUED"));
 }
 @Test void retiredRuntimeAndLibraryRoutesCannotCreateExecutions() throws Exception{
  mvc.perform(post("/api/workflows/"+workflow+"/runs").with(jwt().jwt(j->j.subject(owner.toString()))).contentType("application/json").content("{\"robotId\":"+robot+"}")).andExpect(status().isNotFound());
 }
 @Test void scheduledOccurrenceCreatesAndStartsOneMission(){
  var write=new ScheduleDtos.Write("Schedule",null,workflow,"FIXED",robot,"INTERVAL",null,3600,"Asia/Ho_Chi_Minh",null,null,true,"FIRE_NOW",0);
  var schedule=schedules.create(owner,house,write);
  new TransactionTemplate(manager).executeWithoutResult(tx->scheduleRepository.findById(schedule.scheduleId()).orElseThrow().setNextRunAt(LocalDateTime.now(ZoneOffset.UTC).minusSeconds(1)));
  schedules.processDue();schedules.processDue();
  var occurrences=scheduleExecutions.findTop100ByScheduleScheduleIdOrderByScheduledAtDesc(schedule.scheduleId());
  assertThat(occurrences).hasSize(1);assertThat(occurrences.getFirst().getStatus()).isEqualTo("TRIGGERED");
  assertThat(service.get(owner,occurrences.getFirst().getMissionId()).status()).isEqualTo("RUNNING");
 }
 @Test void offlineRobotSkipsTheSlotWithoutAMission(){
  new TransactionTemplate(manager).executeWithoutResult(tx->robots.findById(robot).orElseThrow().setStatus("OFFLINE"));
  var schedule=schedules.create(owner,house,new com.hsmibot.schedule.dto.ScheduleDtos.Write("Offline",null,workflow,"FIXED",robot,"INTERVAL",null,3600,"Asia/Ho_Chi_Minh",null,null,true,"FIRE_NOW",0));
  new TransactionTemplate(manager).executeWithoutResult(tx->scheduleRepository.findById(schedule.scheduleId()).orElseThrow().setNextRunAt(LocalDateTime.now(ZoneOffset.UTC).minusSeconds(30)));
  schedules.processDue();
  var rows=scheduleExecutions.findTop100ByScheduleScheduleIdOrderByScheduledAtDesc(schedule.scheduleId());
  assertThat(rows).hasSize(1);assertThat(rows.getFirst().getStatus()).isEqualTo("SKIPPED");assertThat(rows.getFirst().getErrorMessage()).isEqualTo("ROBOT_OFFLINE");assertThat(rows.getFirst().getMissionId()).isNull();
 }
 @Test void busyRobotSkipsTheSlotByDefaultWithoutQueuingAMission(){
  Long current=create();
  var schedule=schedules.create(owner,house,new com.hsmibot.schedule.dto.ScheduleDtos.Write("Busy",null,workflow,"FIXED",robot,"INTERVAL",null,3600,"Asia/Ho_Chi_Minh",null,null,true,"FIRE_NOW",0));
  new TransactionTemplate(manager).executeWithoutResult(tx->scheduleRepository.findById(schedule.scheduleId()).orElseThrow().setNextRunAt(LocalDateTime.now(ZoneOffset.UTC).minusMinutes(1)));
  schedules.processDue();
  var rows=scheduleExecutions.findTop100ByScheduleScheduleIdOrderByScheduledAtDesc(schedule.scheduleId());
  assertThat(rows).singleElement().satisfies(row -> {
   assertThat(row.getStatus()).isEqualTo("SKIPPED");
   assertThat(row.getErrorMessage()).isEqualTo("ROBOT_BUSY");
   assertThat(row.getMissionId()).isNull();
  });
  assertThat(service.get(owner,current).status()).isEqualTo("QUEUED");
 }

 @Test void optedInScheduleRunsItsOriginalOccurrenceOnceWhenRobotBecomesFree(){
  Long current=create();
  execution.start(owner,current);
  var schedule=schedules.create(owner,house,new ScheduleDtos.Write("Wait for Robot",null,workflow,"FIXED",robot,
      "INTERVAL",null,3600,"Asia/Ho_Chi_Minh",null,null,true,"FIRE_NOW",0,300));
  var due=LocalDateTime.now(ZoneOffset.UTC).minusMinutes(1).withNano(0);
  new TransactionTemplate(manager).executeWithoutResult(tx->scheduleRepository.findById(schedule.scheduleId()).orElseThrow().setNextRunAt(due));
  schedules.processDue();
  assertThat(schedules.get(owner,house,schedule.scheduleId()).lastError()).isEqualTo("ROBOT_BUSY_DEFERRED");
  assertThat(schedules.get(owner,house,schedule.scheduleId()).nextRunAt()).isEqualTo(due);
  assertThat(schedules.history(owner,house,schedule.scheduleId())).isEmpty();

  var command=command(current);mqtt.prepare(current);
  mqtt.receive(contract.parse(result(command,"SUCCEEDED").getBytes(java.nio.charset.StandardCharsets.UTF_8),"STEP_RESULT"));
  schedules.processDue();
  schedules.processDue();
  assertThat(schedules.history(owner,house,schedule.scheduleId())).singleElement().satisfies(row -> {
   assertThat(row.status()).isEqualTo("TRIGGERED");
   assertThat(row.scheduledAt()).isEqualTo(due);
   assertThat(service.get(owner,row.missionId()).status()).isEqualTo("RUNNING");
  });
 }

 @Test void persistedBusyWaitExpiresWithoutStartingEvenIfRobotIsFreeDuringTheNextPoll(){
  var schedule=schedules.create(owner,house,new ScheduleDtos.Write("Expired wait",null,workflow,"FIXED",robot,
      "INTERVAL",null,3600,"Asia/Ho_Chi_Minh",null,null,true,"FIRE_NOW",0,60));
  var due=LocalDateTime.now(ZoneOffset.UTC).minusSeconds(65).withNano(0);
  new TransactionTemplate(manager).executeWithoutResult(tx->{
   var waiting=scheduleRepository.findById(schedule.scheduleId()).orElseThrow();
   waiting.setLastError("ROBOT_BUSY_DEFERRED");waiting.setNextRunAt(due);
  });
  schedules.processDue();
  assertThat(schedules.history(owner,house,schedule.scheduleId())).singleElement().satisfies(row -> {
   assertThat(row.status()).isEqualTo("SKIPPED");
   assertThat(row.errorMessage()).isEqualTo("ROBOT_BUSY_DELAY_EXPIRED");
   assertThat(row.missionId()).isNull();
  });
  assertThat(schedules.get(owner,house,schedule.scheduleId()).nextRunAt()).isEqualTo(due.plusHours(1));
 }

 @Test void cronCollisionAllowsExactBoundaryAndRejectsAtomicEditWithoutPausingOldSchedule() throws Exception {
  var first=schedules.create(owner,house,cronSchedule("Morning","0 0 8 * * *",true));
  var previous=schedules.create(owner,house,cronSchedule("After","0 11 8 * * *",true));
  var paused=schedules.create(owner,house,cronSchedule("Paused","0 10 8 * * *",false));
  assertThatThrownBy(()->schedules.toggle(owner,house,paused.scheduleId(),true))
      .isInstanceOfSatisfying(com.hsmibot.common.api.ApiException.class,e->assertThat(e.code()).isEqualTo("SCHEDULE_CONFLICT"));
  assertThat(schedules.get(owner,house,paused.scheduleId()).enabled()).isFalse();
  mvc.perform(put("/api/houses/{houseId}/schedules/{scheduleId}",house,previous.scheduleId())
      .queryParam("applyWhileActive","true").with(jwt().jwt(j->j.subject(owner.toString())))
      .contentType("application/json").content(json.writeValueAsString(cronSchedule("After","0 10 8 * * *",true))))
      .andExpect(status().isConflict())
      .andExpect(jsonPath("$.code").value("SCHEDULE_CONFLICT"))
      .andExpect(jsonPath("$.fieldErrors.conflictingScheduleId").value(first.scheduleId().toString()))
      .andExpect(jsonPath("$.fieldErrors.minimumGapSeconds").value("660"));
  assertThat(schedules.get(owner,house,previous.scheduleId()).enabled()).isTrue();
  assertThat(schedules.get(owner,house,previous.scheduleId()).cronExpression()).isEqualTo("0 11 8 * * *");
 }

 @Test void estimatesUseOnlyValidCompletedMissionsAndRejectSelfOverlap() throws Exception {
  var started=LocalDateTime.now(ZoneOffset.UTC).minusDays(1).withNano(0);
  for(int i=1;i<=11;i++){
   Long id=create();final int sample=i;
   new TransactionTemplate(manager).executeWithoutResult(tx->{
    var m=missions.findById(id).orElseThrow();
    m.setStatus(sample==11?"FAILED":"COMPLETED");m.setStartedAt(started);m.setCompletedAt(started.plusSeconds(sample*10L));
   });
  }
  var estimate=schedules.durationEstimate(owner,house,workflow,robot);
  assertThat(estimate.sampleCount()).isEqualTo(10);
  assertThat(estimate.averageSeconds()).isEqualTo(55);
  assertThat(estimate.p90Seconds()).isEqualTo(90);
  assertThat(estimate.reservationSeconds()).isEqualTo(150);
  mvc.perform(get("/api/houses/{houseId}/schedules/duration-estimate",house)
      .queryParam("workflowId",workflow.toString()).queryParam("robotId",robot.toString())
      .with(jwt().jwt(j->j.subject(owner.toString()))))
      .andExpect(status().isOk()).andExpect(jsonPath("$.data.source").value("HISTORY"))
      .andExpect(jsonPath("$.data.reservationSeconds").value(150));
  assertThatThrownBy(()->schedules.create(owner,house,new ScheduleDtos.Write("Too frequent",null,workflow,"FIXED",robot,
      "INTERVAL",null,149,"Asia/Ho_Chi_Minh",null,null,true,"SKIP",0)))
      .isInstanceOfSatisfying(com.hsmibot.common.api.ApiException.class,e->{
       assertThat(e.code()).isEqualTo("SCHEDULE_CONFLICT");
       assertThat(e.fieldErrors()).containsEntry("sameSchedule","true");
      });
 }

 private ScheduleDtos.Write cronSchedule(String name,String cron,boolean enabled){
  return new ScheduleDtos.Write(name,null,workflow,"FIXED",robot,"CRON",cron,null,"Asia/Ho_Chi_Minh",
      LocalDate.now(ZoneOffset.UTC).plusDays(2).atStartOfDay(),null,enabled,"SKIP",0);
 }
 @Test void slotInsideFiveMinutesStillRuns(){
  var schedule=schedules.create(owner,house,new com.hsmibot.schedule.dto.ScheduleDtos.Write("Grace",null,workflow,"FIXED",robot,"INTERVAL",null,3600,"Asia/Ho_Chi_Minh",null,null,true,"FIRE_NOW",0));
  new TransactionTemplate(manager).executeWithoutResult(tx->scheduleRepository.findById(schedule.scheduleId()).orElseThrow().setNextRunAt(LocalDateTime.now(ZoneOffset.UTC).minusMinutes(4)));
  schedules.processDue();
  assertThat(scheduleExecutions.findTop100ByScheduleScheduleIdOrderByScheduledAtDesc(schedule.scheduleId())).singleElement().extracting(com.hsmibot.schedule.entity.ScheduleExecution::getStatus).isEqualTo("TRIGGERED");
 }
 @Test void slotOlderThanFiveMinutesIsSkipped(){
  var schedule=schedules.create(owner,house,new com.hsmibot.schedule.dto.ScheduleDtos.Write("Late",null,workflow,"FIXED",robot,"INTERVAL",null,3600,"Asia/Ho_Chi_Minh",null,null,true,"FIRE_NOW",0));
  new TransactionTemplate(manager).executeWithoutResult(tx->scheduleRepository.findById(schedule.scheduleId()).orElseThrow().setNextRunAt(LocalDateTime.now(ZoneOffset.UTC).minusMinutes(6)));
  schedules.processDue();
  var rows=scheduleExecutions.findTop100ByScheduleScheduleIdOrderByScheduledAtDesc(schedule.scheduleId());
  assertThat(rows).singleElement().extracting(com.hsmibot.schedule.entity.ScheduleExecution::getErrorMessage).isEqualTo("MISFIRE_WINDOW_EXPIRED");
  assertThat(scheduleRepository.findById(schedule.scheduleId()).orElseThrow().getNextRunAt()).isAfter(LocalDateTime.now(ZoneOffset.UTC));
  assertThat(rows.getFirst().getMissionId()).isNull();
 }
 @Test void missedIntervalDaysEachGetOneSkippedRow(){
  var schedule=schedules.create(owner,house,new com.hsmibot.schedule.dto.ScheduleDtos.Write("Backlog",null,workflow,"FIXED",robot,"INTERVAL",null,86400,"Asia/Ho_Chi_Minh",null,null,true,"FIRE_NOW",0));
  new TransactionTemplate(manager).executeWithoutResult(tx->scheduleRepository.findById(schedule.scheduleId()).orElseThrow().setNextRunAt(LocalDateTime.now(ZoneOffset.UTC).minusDays(3).minusMinutes(6)));
  schedules.processDue();
  var rows=scheduleExecutions.findTop100ByScheduleScheduleIdOrderByScheduledAtDesc(schedule.scheduleId());
  assertThat(rows).hasSize(4);assertThat(rows).allMatch(row->"SKIPPED".equals(row.getStatus())&&row.getMissionId()==null);
 }

 @Test void failedScheduledStartDoesNotLeaveRobotReserved(){
  settings.setEnabled(false);
  var write=new ScheduleDtos.Write("Schedule failure",null,workflow,"FIXED",robot,"INTERVAL",null,3600,"Asia/Ho_Chi_Minh",null,null,true,"SKIP",0);
  var schedule=schedules.create(owner,house,write);
  new TransactionTemplate(manager).executeWithoutResult(tx->scheduleRepository.findById(schedule.scheduleId()).orElseThrow().setNextRunAt(LocalDateTime.now(ZoneOffset.UTC).minusSeconds(1)));
  schedules.processDue();
  var occurrences=scheduleExecutions.findTop100ByScheduleScheduleIdOrderByScheduledAtDesc(schedule.scheduleId());
  assertThat(occurrences).hasSize(1);
  assertThat(occurrences.getFirst().getStatus()).isEqualTo("TRIGGERED");
  Long scheduledMission=occurrences.getFirst().getMissionId();
  assertThat(scheduledMission).isNotNull();
  assertThat(service.get(owner,scheduledMission).status()).isEqualTo("FAILED");
  assertThat(service.create(owner,house,request()).status()).isEqualTo("QUEUED");
 }

 @Test void scheduleListSupportsFilterSearchAndPagedHistory() throws Exception {
  var active=schedules.create(owner,house,new ScheduleDtos.Write("Patrol Morning","Morning sweep",workflow,"FIXED",robot,"INTERVAL",null,3600,"Asia/Ho_Chi_Minh",null,null,true,"SKIP",0));
  schedules.create(owner,house,new ScheduleDtos.Write("Patrol Night","Evening check",workflow,"FIXED",robot,"INTERVAL",null,3600,"Asia/Ho_Chi_Minh",null,null,false,"SKIP",0));
  var first=LocalDateTime.now(ZoneOffset.UTC).minusHours(25).withNano(0);
  var entity=scheduleRepository.findById(active.scheduleId()).orElseThrow();
  for(int i=0;i<15;i++){
   var exec=new com.hsmibot.schedule.entity.ScheduleExecution();
   exec.setSchedule(entity);exec.setScheduledAt(first.plusHours(i));exec.setCreatedAt(first.plusHours(i));
   exec.setIdempotencyKey("hist-"+i);exec.setStatus("SKIPPED");exec.setAttempt(1);
   scheduleExecutions.save(exec);
  }
  mvc.perform(get("/api/houses/{houseId}/schedules",house)
      .queryParam("status","PAUSED").queryParam("search","night").queryParam("size","9")
      .with(jwt().jwt(j->j.subject(owner.toString()))))
      .andExpect(status().isOk())
      .andExpect(jsonPath("$.data.totalElements").value(1))
      .andExpect(jsonPath("$.data.content[0].name").value("Patrol Night"));

  mvc.perform(get("/api/houses/{houseId}/schedules/{scheduleId}/history/page",house,active.scheduleId())
      .queryParam("page","0").queryParam("size","10")
      .with(jwt().jwt(j->j.subject(owner.toString()))))
      .andExpect(status().isOk())
      .andExpect(jsonPath("$.data.totalElements").value(15))
      .andExpect(jsonPath("$.data.totalPages").value(2))
      .andExpect(jsonPath("$.data.content.length()").value(10));

  mvc.perform(get("/api/houses/{houseId}/schedules/{scheduleId}/history/page",house,active.scheduleId())
      .queryParam("page","1").queryParam("size","10")
      .with(jwt().jwt(j->j.subject(owner.toString()))))
      .andExpect(status().isOk())
      .andExpect(jsonPath("$.data.content.length()").value(5));
 }

}
