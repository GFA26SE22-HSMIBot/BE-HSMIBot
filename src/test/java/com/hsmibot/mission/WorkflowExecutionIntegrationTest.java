package com.hsmibot.mission;

import com.hsmibot.account.entity.SystemRole;
import com.hsmibot.common.api.ApiException;
import com.hsmibot.mapping.entity.*;
import com.hsmibot.mapping.repository.*;
import com.hsmibot.mission.api.MissionDtos;
import com.hsmibot.mission.entity.*;
import com.hsmibot.mission.execution.*;
import com.hsmibot.mission.repository.*;
import com.hsmibot.mission.service.MissionService;
import com.hsmibot.workflow.dto.WorkflowDtos.*;
import com.hsmibot.workflow.entity.DefinitionStatus;
import com.hsmibot.workflow.library.*;
import com.hsmibot.workflow.library.LibraryDtos.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** All robot behavior is a test-only port mock; never hardware E2E. */
class WorkflowExecutionIntegrationTest extends MissionIntegrationTest {
    @MockitoBean RobotExecutionPort port;
    @Autowired MissionService service;
    @Autowired MissionExecutionService execution;
    @Autowired WorkflowExecutor executor;
    @Autowired MissionRepository missionRepository;
    @Autowired RobotReservationRepository reservations;
    @Autowired MissionStepRepository stepRepository;
    @Autowired StepDispatchRepository dispatches;
    @Autowired ExecutionHistoryRepository journal;
    @Autowired MapRepository maps;
    @Autowired EndpointRepository endpoints;
    @Autowired WorkflowLibraryService library;
    Long admin,bindingId;
    RobotExecutionPort.Command sent;
    @BeforeEach void executionSetup(){
        when(port.available(anyLong())).thenReturn(true);
        doAnswer(inv->{assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();sent=inv.getArgument(0);return null;}).when(port).dispatch(any());
        admin=account();var a=accounts.findById(admin).orElseThrow();a.setSystemRole(SystemRole.ADMIN);accounts.saveAndFlush(a);
        var map=new RobotMap();map.setHouse(houseRepository.findById(houseId).orElseThrow());map.setMapName("Execution");map.setStatus("READY");map.setRobotMapKey("map_"+houseId);map.setFrameId("map");map.setOriginYaw(BigDecimal.ZERO);map.setBundleKey(UUID.randomUUID().toString());map.setResolution(BigDecimal.ONE);map.setOriginX(BigDecimal.ZERO);map.setOriginY(BigDecimal.ZERO);map.setWidth(10);map.setHeight(10);map.setCreatedAt(LocalDateTime.now(ZoneOffset.UTC));map=maps.saveAndFlush(map);
        var e=new Endpoint();e.setMap(map);e.setEndpointKey("EP_START");e.setEndpointName("Start");e.setFrameId("map");e.setStatus("ACTIVE");e.setPositionX(BigDecimal.ONE);e.setPositionY(BigDecimal.ONE);e.setOrientation(BigDecimal.ZERO);e.setCreatedAt(LocalDateTime.now(ZoneOffset.UTC));endpoints.saveAndFlush(e);
        bindingId=binding("MOVE_TO_POINT",1);
    }
    Long binding(String action,int count){
        var steps=new ArrayList<StepWrite>();
        for(int i=0;i<count;i++)steps.add(new StepWrite("Move "+i,"NAVIGATE",action,null,30,0,0,DefinitionStatus.ENABLED,Map.of("schemaVersion",1,"DOCK".equals(action)?"dockEndpointKey":"endpointKey",Map.of("$parameter","target"),"maxSpeed",0.15),Map.of(),Map.of()));
        var blueprint=new Blueprint(new WorkflowWrite("Execution",null,"NAVIGATE",true,Map.of()),List.of(new Task(new TaskWrite("Move","NAVIGATE",null,true,DefinitionStatus.ENABLED),steps)),Map.of("target",ParameterType.ENDPOINT_KEY));
        var d=library.create(admin,new DefinitionWrite("exec-"+UUID.randomUUID(),"Execution"));var v=library.version(admin,d.getDefinitionId(),blueprint);library.publish(admin,d.getDefinitionId(),v.getVersionId());
        return library.bind(owner,houseId,null,new BindingWrite(v.getVersionId(),Map.of("target","EP_START"),true,true,0)).getBindingId();
    }
    MissionDtos.Create request(Long binding){return new MissionDtos.Create(robotId,"Run","NAVIGATE",0,"MANUAL",null,null,binding);}
    Long run(){return service.create(owner,houseId,request(bindingId)).id();}
    RobotExecutionPort.Result result(String status){return new RobotExecutionPort.Result(sent.dispatchId(),sent.robotId(),sent.request().workflow_id(),sent.request().step_id(),status,Map.of("navigation","done"),"FAILED".equals(status)?"Nav2 rejected":null);}
    void fails(Runnable action,String code){assertThatThrownBy(action::run).isInstanceOfSatisfying(ApiException.class,e->assertThat(e.code()).isEqualTo(code));}
    @Test void successPersistsStepSnapshotAndReleasesRobot() throws Exception {
        Long id=run();assertThat(reservations.existsById(robotId)).isTrue();
        service.transition(owner,id,MissionStatus.RUNNING,null);
        assertThat(sent.request().params()).containsEntry("endpoint_id","EP_START").containsEntry("max_speed",0.15);
        assertThat(sent.request().params()).doesNotContainKey("endpointKey");
        executor.accept(result("SUCCEEDED"));
        assertThat(missionRepository.findById(id).orElseThrow().getStatus()).isEqualTo("COMPLETED");
        assertThat(stepRepository.ordered(id)).singleElement().satisfies(s->{assertThat(s.getStatus()).isEqualTo("COMPLETED");assertThat(s.getOutputData()).contains("navigation");});
        assertThat(reservations.existsById(robotId)).isFalse();
        mvc.perform(get("/api/missions/{id}/execution",id).header("Authorization","Bearer "+jwt.issue(owner))).andExpect(status().isOk()).andExpect(jsonPath("$.data.steps[0].status").value("COMPLETED"));
        mvc.perform(get("/api/missions/{id}/execution/history",id).header("Authorization","Bearer "+jwt.issue(owner))).andExpect(status().isOk());
    }
    @Test void unavailableAdapterAndUnsupportedActionCreateNoExecution(){
        when(port.available(robotId)).thenReturn(false);fails(()->run(),"ROBOT_EXECUTION_UNAVAILABLE");assertThat(reservations.existsById(robotId)).isFalse();
        when(port.available(robotId)).thenReturn(true);var unsupported=binding("DOCK",1);
        fails(()->service.create(owner,houseId,request(unsupported)),"WORKFLOW_ACTION_NOT_EXECUTABLE");verify(port,never()).dispatch(any());
    }
    @Test void idempotencyReturnsSameMissionAndRejectsDifferentPayload(){
        var first=service.create(owner,houseId,request(bindingId),"same-run");
        assertThat(service.create(owner,houseId,request(bindingId),"same-run").id()).isEqualTo(first.id());
        fails(()->service.create(owner,houseId,new MissionDtos.Create(robotId,"Different","NAVIGATE",0,null,null,null,bindingId),"same-run"),"MISSION_REQUEST_KEY_CONFLICT");
        fails(()->run(),"ROBOT_BUSY");
    }
    @Test void simultaneousRequestsOnlyReserveOneMission() throws Exception {
        var pool=Executors.newFixedThreadPool(2);var gate=new CountDownLatch(1);
        try{
            var futures=new ArrayList<Future<String>>();for(int i=0;i<2;i++)futures.add(pool.submit(()->{gate.await();try{run();return "CREATED";}catch(ApiException e){return e.code();}}));
            gate.countDown();assertThat(List.of(futures.get(0).get(15,TimeUnit.SECONDS),futures.get(1).get(15,TimeUnit.SECONDS))).containsExactlyInAnyOrder("CREATED","ROBOT_BUSY");
        }finally{pool.shutdownNow();}
    }
    @Test void failureIsTerminalAndPendingStepsDoNotRun(){
        bindingId=binding("MOVE_TO_POINT",2);Long id=run();executor.start(owner,id);executor.accept(result("FAILED"));
        assertThat(execution.detail(owner,id).status()).isEqualTo("FAILED");assertThat(execution.detail(owner,id).steps()).extracting(MissionExecutionService.StepDetail::status).containsExactly("FAILED","SKIPPED");
        verify(port,times(1)).dispatch(any());assertThat(reservations.existsById(robotId)).isFalse();
    }
    @Test void successfulStepsExecuteSequentially(){
        bindingId=binding("MOVE_TO_POINT",2);Long id=run();executor.start(owner,id);var first=result("SUCCEEDED");executor.accept(first);
        verify(port,times(2)).dispatch(any());executor.accept(first);verify(port,times(2)).dispatch(any());
        executor.accept(result("SUCCEEDED"));assertThat(execution.detail(owner,id).status()).isEqualTo("COMPLETED");
    }
    @Test void restartReconcilesWithoutReplayAndLateResultCanReleaseRobot(){
        Long id=run();executor.start(owner,id);execution.recover(sent.dispatchId(),true);
        assertThat(execution.detail(owner,id).status()).isEqualTo("RECONCILING");fails(()->run(),"ROBOT_RECONCILIATION_REQUIRED");
        verify(port,times(1)).dispatch(any());executor.accept(result("SUCCEEDED"));assertThat(execution.detail(owner,id).status()).isEqualTo("COMPLETED");assertThat(reservations.existsById(robotId)).isFalse();
    }
    @Test void timeoutIsUnknownNotFailedAndDoesNotRelease(){
        Long id=run();executor.start(owner,id);var d=dispatches.findById(sent.dispatchId()).orElseThrow();d.setDeadline(LocalDateTime.now(ZoneOffset.UTC).minusSeconds(1));dispatches.saveAndFlush(d);execution.recover(d.getDispatchId(),false);
        assertThat(execution.detail(owner,id).status()).isEqualTo("RECONCILING");assertThat(reservations.existsById(robotId)).isTrue();verify(port,times(1)).dispatch(any());
    }
    @Test void cancelWaitsForTerminalAndSuccessCanWinRace(){
        Long id=run();executor.start(owner,id);executor.cancel(owner,id,"Stop");
        assertThat(execution.detail(owner,id).status()).isEqualTo("CANCEL_REQUESTED");assertThat(reservations.existsById(robotId)).isTrue();
        executor.accept(result("SUCCEEDED"));assertThat(execution.detail(owner,id).status()).isEqualTo("COMPLETED");
    }
    @Test void cancelTerminalAndPreDispatchCancellationAreSafe(){
        Long queued=run();executor.cancel(owner,queued,null);verify(port,never()).cancel(any());assertThat(reservations.existsById(robotId)).isFalse();
        Long active=run();executor.start(owner,active);executor.cancel(owner,active,null);executor.accept(result("CANCELED"));
        assertThat(execution.detail(owner,active).status()).isEqualTo("CANCELLED");assertThat(reservations.existsById(robotId)).isFalse();
    }
    @Test void cancelledMultiStepDoesNotDispatchNextEvenAfterRestart(){
        bindingId=binding("MOVE_TO_POINT",2);Long id=run();executor.start(owner,id);executor.cancel(owner,id,null);execution.recover(sent.dispatchId(),true);executor.accept(result("SUCCEEDED"));
        assertThat(execution.detail(owner,id).status()).isEqualTo("CANCELLED");verify(port,times(1)).dispatch(any());
    }
    @Test void ambiguousDispatchAndCancelFailuresRetainReservation(){
        doThrow(new IllegalStateException("Connection lost")).when(port).dispatch(any());Long id=run();executor.start(owner,id);
        assertThat(execution.detail(owner,id).status()).isEqualTo("RECONCILING");assertThat(reservations.existsById(robotId)).isTrue();
        doThrow(new IllegalStateException("Connection lost")).when(port).cancel(any());executor.cancel(owner,id,null);
        assertThat(execution.detail(owner,id).status()).isEqualTo("RECONCILING");
    }
    @Test void duplicateConflictAndWrongCorrelationCannotOverwriteOutcome(){
        Long id=run();executor.start(owner,id);var correct=result("SUCCEEDED");
        executor.accept(new RobotExecutionPort.Result(sent.dispatchId(),sent.robotId(),"wrong-run",sent.request().step_id(),"SUCCEEDED",Map.of(),null));
        assertThat(execution.detail(owner,id).status()).isEqualTo("RUNNING");executor.accept(correct);executor.accept(correct);executor.accept(result("FAILED"));
        assertThat(execution.detail(owner,id).status()).isEqualTo("COMPLETED");assertThat(journal.findByMissionIdOrderByIdAsc(id,org.springframework.data.domain.Pageable.unpaged())).extracting(ExecutionHistory::getKind).contains("RESULT_CORRELATION_REJECTED","RESULT_DUPLICATE","RESULT_CONFLICT");
    }
    @Test void permissionsAreAppliedToExecutionAndCurrentBinding(){
        Long id=service.create(member,houseId,request(bindingId)).id();
        fails(()->executor.start(outsider,id),"HOUSE_ACCESS_DENIED");
        fails(()->execution.detail(member,id),"HOUSE_POLICY_DENIED");
        executor.start(member,id);executor.cancel(member,id,null);executor.accept(result("CANCELED"));
    }
    @Test void httpAdmissionReplayStartAndCancelExposeRealState() throws Exception {
        String body=json.writeValueAsString(request(bindingId));
        Long id=null;
        for(int i=0;i<2;i++){
            var response=mvc.perform(post("/api/houses/{id}/missions",houseId).header("Authorization","Bearer "+jwt.issue(owner)).header("Idempotency-Key","http-run").contentType(org.springframework.http.MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated()).andReturn();
            long returned=json.readTree(response.getResponse().getContentAsString()).path("data").path("id").asLong();
            if(id!=null)assertThat(returned).isEqualTo(id);id=returned;
        }
        mvc.perform(post("/api/missions/{id}/start",id).header("Authorization","Bearer "+jwt.issue(owner)))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("RUNNING"));
        mvc.perform(post("/api/missions/{id}/start",id).header("Authorization","Bearer "+jwt.issue(owner)))
            .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MISSION_INVALID_TRANSITION"));
        mvc.perform(post("/api/missions/{id}/cancel",id).header("Authorization","Bearer "+jwt.issue(owner)))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("CANCEL_REQUESTED"));
        verify(port,times(1)).dispatch(any());executor.accept(result("CANCELED"));
        mvc.perform(get("/api/missions/{id}/execution",id).header("Authorization","Bearer "+jwt.issue(outsider)))
            .andExpect(status().isForbidden());
        mvc.perform(get("/api/missions/{id}/execution",id)).andExpect(status().isUnauthorized());
    }
    @Test void bindingUpdateCannotChangeFrozenExecutionAndContextRestoresOutputs(){
        Long id=run();var snapshot=missionRepository.findById(id).orElseThrow().getExecutionSnapshot();
        var binding=library.bindings(owner,houseId,0,100).getContent().stream().filter(b->b.getBindingId().equals(bindingId)).findFirst().orElseThrow();
        library.bind(owner,houseId,bindingId,new BindingWrite(binding.getVersionId(),Map.of("target","EP_START"),false,false,binding.getRevision()));
        executor.start(owner,id);executor.accept(result("SUCCEEDED"));
        var detail=execution.detail(owner,id);
        assertThat(detail.snapshot()).isEqualTo(snapshot);
        assertThat(detail.context().stepOutputs()).containsKey(sent.request().step_id());
        assertThat(detail.tasks()).singleElement().satisfies(t->assertThat(t.outputData()).contains("navigation"));
    }
    @Test void cancelIntentBeforePhysicalSendStillCannotReleaseReservation(){
        Long id=run();var command=execution.start(owner,id); // Crash window: intent is committed but port not called.
        executor.cancel(owner,id,null);execution.recover(command.dispatchId(),true);
        assertThat(execution.detail(owner,id).status()).isEqualTo("RECONCILING");assertThat(reservations.existsById(robotId)).isTrue();
        verify(port,never()).dispatch(any());
    }
    @Test void admissionRejectsStaleResourcesAndRuntimeUnsupportedConfiguration(){
        var endpoint=endpoints.findByMapMapIdAndEndpointKey(maps.findByHouseHouseId(houseId).orElseThrow().getMapId(),"EP_START").orElseThrow();endpoint.setStatus("INACTIVE");endpoints.saveAndFlush(endpoint);
        fails(()->run(),"WORKFLOW_VALIDATION_FAILED");assertThat(reservations.existsById(robotId)).isFalse();
    }

    @Test void terminalReplayCannotReleaseNewMissionsReservation(){
        Long previous=run();executor.start(owner,previous);var oldResult=result("SUCCEEDED");executor.accept(oldResult);
        Long current=run();executor.start(owner,current);executor.accept(oldResult);
        assertThat(reservations.findById(robotId).orElseThrow().getMissionId()).isEqualTo(current);
        assertThat(execution.detail(owner,current).status()).isEqualTo("RUNNING");
        verify(port,times(2)).dispatch(any());
    }

}
