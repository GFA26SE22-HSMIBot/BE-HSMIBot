package com.hsmibot.media;

import com.hsmibot.media.api.CaptureDtos.*;
import com.hsmibot.media.service.CaptureRequestService;
import com.hsmibot.media.repository.CaptureRequestRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Real H2/HTTP admission and ledger, storage double; no Step or MQTT dispatch is needed for new captures. */
class IndependentCaptureIntegrationTest extends MediaRetentionIntegrationTest {
    @Autowired CaptureRequestService captures;
    @Autowired CaptureRequestRepository captureRows;
    @Autowired com.hsmibot.mission.repository.MissionRepository missionRows;
    @Autowired com.hsmibot.workflow.service.CapabilityRegistry capabilities;
    @Autowired com.hsmibot.workflow.service.StepTypeCatalogService catalog;
    @Autowired com.hsmibot.workflow.service.WorkflowService workflowService;
    @Autowired com.hsmibot.workflow.repository.WorkflowTaskRepository workflowTasks;

    private Create snapshot(UUID id){return new Create(id,"SNAPSHOT",null);}
    private Result ready(UUID token,byte[] bytes){return new Result(token,"LOCAL_READY","image/jpeg",(long)bytes.length,sha256(bytes),null,null);}
    private long quota(String name){return jdbc.queryForObject("select "+name+" from media_quota_account where account_id='vps'",Long.class);}
    private void localReady(View job,byte[] bytes) {
        View claimed=captures.claim(robot,job.requestId());captures.result(robot,job.requestId(),ready(claimed.claimToken(),bytes));
    }
    @Test void independentCaptureLifecycleHasNoMissionOrEventAndChargesOnlyOnce() throws Exception {
        long missionsBefore=missionRows.count(),eventsBefore=events.count();
        UUID request=UUID.randomUUID();byte[] bytes=new byte[3000];
        long published=quota("published_bytes"),reserved=quota("reserved_bytes");
        String body=json.writeValueAsString(snapshot(request));
        var response=mvc.perform(post("/api/houses/{house}/robots/{robot}/captures",house,robot)
            .with(jwt().jwt(j->j.subject(owner.toString()))).contentType("application/json").content(body))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.captureStatus").value("QUEUED"))
            .andExpect(jsonPath("$.data.media.uploadStatus").value("PENDING")).andReturn();
        long id=json.readTree(response.getResponse().getContentAsString()).path("data").path("media").path("id").asLong();
        View replay=captures.create(owner,house,robot,snapshot(request));assertThat(replay.media().id()).isEqualTo(id);
        assertThat(captures.pending(robot)).anyMatch(v->v.requestId().equals(request));
        View claimed=captures.claim(robot,request);assertThat(captures.claim(robot,request).claimToken()).isEqualTo(claimed.claimToken());
        View local=captures.result(robot,request,ready(claimed.claimToken(),bytes));
        assertThat(local.media().uploadStatus()).isEqualTo("PENDING");assertThat(local.media().missionEventId()).isNull();
        assertThat(captures.result(robot,request,ready(claimed.claimToken(),bytes)).captureStatus()).isEqualTo("LOCAL_READY");
        assertThat(captures.get(owner,house,robot,request).claimToken()).isNull();
        upload(id,bytes.length);upload(id,bytes.length);
        assertThat(captures.get(owner,house,robot,request).media().uploadStatus()).isEqualTo("AVAILABLE");
        assertThat(captures.pending(robot)).noneMatch(v->v.requestId().equals(request));
        assertThat(captures.list(owner,house,robot,0,20).items()).anyMatch(v->v.requestId().equals(request));
        assertThat(mediaService.pin(owner,id,true).pinned()).isTrue();mediaService.pin(owner,id,false);
        assertThatThrownBy(()->mediaService.uploadStatus(owner,id,new com.hsmibot.media.api.MediaUploadStatusRequest("PENDING",null)))
            .hasMessageContaining("capture result");
        assertThat(quota("published_bytes")).isEqualTo(published+bytes.length);assertThat(quota("reserved_bytes")).isEqualTo(reserved);
        var stream=mvc.perform(get("/api/media/{id}/content",id).with(jwt().jwt(j->j.subject(owner.toString()))))
            .andExpect(request().asyncStarted()).andReturn();
        assertThat(mvc.perform(asyncDispatch(stream)).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray()).containsExactly(bytes);
        mediaService.delete(owner,id);mediaService.delete(owner,id);
        assertThat(row(id).getUploadStatus()).isEqualTo("DELETED");
        assertThat(quota("published_bytes")).isEqualTo(published);assertThat(quota("reserved_bytes")).isEqualTo(reserved);
        assertThat(missionRows.count()).isEqualTo(missionsBefore);assertThat(events.count()).isEqualTo(eventsBefore);
        assertThat(captures.get(owner,house,robot,request).captureStatus()).isEqualTo("LOCAL_READY"); // VPS deletion makes no claim about the Pi copy.
    }
    @Test void gatewayUsesCredentialsAndConfiguredRobotAndRecoversStableClaim() throws Exception {
        UUID id=UUID.randomUUID();String body=json.writeValueAsString(snapshot(id));
        mvc.perform(post("/api/gateway/robots/{robot}/captures",robot).contentType("application/json").content(body)).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/gateway/robots/{robot}/captures",robot+1000).header("X-Robot-Gateway-Key","retention-test-key")
            .contentType("application/json").content(body)).andExpect(status().isForbidden());
        mvc.perform(post("/api/gateway/robots/{robot}/captures",robot).header("X-Robot-Gateway-Key","retention-test-key")
            .contentType("application/json").content(body)).andExpect(status().isOk()).andExpect(jsonPath("$.data.origin").value("ROBOT"));
        mvc.perform(get("/api/gateway/robots/{robot}/captures/pending",robot).header("X-Robot-Gateway-Key","retention-test-key"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data[0].requestId").value(id.toString()));
        var claim=mvc.perform(post("/api/gateway/robots/{robot}/captures/{id}/claim",robot,id).header("X-Robot-Gateway-Key","retention-test-key"))
            .andExpect(status().isOk()).andReturn();
        UUID token=UUID.fromString(json.readTree(claim.getResponse().getContentAsString()).path("data").path("claimToken").asText());
        assertThat(captures.claim(robot,id).claimToken()).isEqualTo(token);
        mvc.perform(post("/api/gateway/robots/{robot}/captures/{id}/result",robot,id).header("X-Robot-Gateway-Key","retention-test-key")
            .contentType("application/json").content(json.writeValueAsString(ready(token,new byte[8]))))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.captureStatus").value("LOCAL_READY"));
    }
    @Test void requestParametersTokenAndManifestCannotBeReplaced() {
        UUID id=UUID.randomUUID();View created=captures.create(owner,house,robot,snapshot(id));
        assertThatThrownBy(()->captures.create(owner,house,robot,new Create(id,"VIDEO",5))).hasMessageContaining("requestId");
        UUID token=captures.claim(robot,id).claimToken();
        assertThatThrownBy(()->captures.result(robot,id,ready(UUID.randomUUID(),new byte[8]))).hasMessageContaining("token");
        captures.result(robot,id,ready(token,new byte[8]));
        assertThatThrownBy(()->captures.result(robot,id,ready(token,new byte[9]))).hasMessageContaining("immutable");
        assertThat(captures.get(owner,house,robot,id).media().id()).isEqualTo(created.media().id());
    }
    @Test void wrongBytesNeverPublishOrLeakQuotaAndCorrectRetrySucceeds() throws Exception {
        View job=captures.create(owner,house,robot,snapshot(UUID.randomUUID()));long id=job.media().id();
        byte[] bytes=new byte[8];localReady(job,bytes);
        long published=quota("published_bytes"),reserved=quota("reserved_bytes");
        mvc.perform(multipart("/api/gateway/robots/{robot}/media/{id}/upload",robot,id)
            .file(new MockMultipartFile("file","capture.jpg","image/jpeg",new byte[9])).header("X-Robot-Gateway-Key","retention-test-key"))
            .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("CAPTURE_CONTENT_MISMATCH"));
        assertThat(row(id).getUploadStatus()).isNotEqualTo("AVAILABLE");assertThat(mediaBytes).isEmpty();assertThat(stagedBytes).isEmpty();
        assertThat(quota("published_bytes")).isEqualTo(published);assertThat(quota("reserved_bytes")).isEqualTo(reserved);
        upload(id,bytes.length);assertThat(row(id).getUploadStatus()).isEqualTo("AVAILABLE");
    }
    @Test void onlyOwnerCanCreateOrCancelAndHouseMediaPolicyApplies() throws Exception {
        mvc.perform(post("/api/houses/{house}/robots/{robot}/captures",house,robot).with(jwt().jwt(j->j.subject(memberAccount.toString())))
            .contentType("application/json").content(json.writeValueAsString(snapshot(UUID.randomUUID())))).andExpect(status().isForbidden());
        View job=captures.create(owner,house,robot,snapshot(UUID.randomUUID()));localReady(job,new byte[8]);upload(job.media().id(),8);
        mvc.perform(get("/api/media/{id}/content",job.media().id()).with(jwt().jwt(j->j.subject(memberAccount.toString())))).andExpect(status().isForbidden());
        assertThatThrownBy(()->captures.get(owner,house+1000,robot,job.requestId())).isInstanceOf(com.hsmibot.common.api.ApiException.class);
        assertThatThrownBy(()->captures.cancel(owner,house,robot,job.requestId())).hasMessageContaining("claimed");
    }
    @Test void queuedAndFailedCapturesDoNotAcceptUploads() throws Exception {
        View job=captures.create(owner,house,robot,snapshot(UUID.randomUUID()));
        mvc.perform(multipart("/api/gateway/robots/{robot}/media/{id}/upload",robot,job.media().id())
            .file(new MockMultipartFile("file","capture.jpg","image/jpeg",new byte[8])).header("X-Robot-Gateway-Key","retention-test-key"))
            .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("CAPTURE_NOT_LOCAL_READY"));
        UUID token=captures.claim(robot,job.requestId()).claimToken();
        Result failed=new Result(token,"FAILED",null,null,null,null,"CAMERA_UNAVAILABLE");
        captures.result(robot,job.requestId(),failed);captures.result(robot,job.requestId(),failed);
        assertThat(captures.create(owner,house,robot,snapshot(job.requestId())).captureStatus()).isEqualTo("FAILED");
        assertThatThrownBy(()->captures.claim(robot,job.requestId())).hasMessageContaining("terminal");
        View canceled=captures.create(owner,house,robot,snapshot(UUID.randomUUID()));
        assertThat(captures.cancel(owner,house,robot,canceled.requestId()).captureStatus()).isEqualTo("CANCELED");
        assertThatThrownBy(()->captures.claim(robot,canceled.requestId())).hasMessageContaining("terminal");
    }
    @Test void videoManifestRequiresActualDurationAndMatchesUploadedMime() throws Exception {
        View job=captures.create(owner,house,robot,new Create(UUID.randomUUID(),"VIDEO",null));
        assertThat(job.durationSeconds()).isEqualTo(5);UUID token=captures.claim(robot,job.requestId()).claimToken();
        assertThatThrownBy(()->captures.result(robot,job.requestId(),ready(token,new byte[8]))).isInstanceOf(com.hsmibot.common.api.ApiException.class);
        captures.result(robot,job.requestId(),new Result(token,"LOCAL_READY","video/webm",8L,sha256(new byte[8]),5.02,null));
        mvc.perform(multipart("/api/gateway/robots/{robot}/media/{id}/upload",robot,job.media().id())
            .file(new MockMultipartFile("file","capture.webm","video/webm",new byte[8])).header("X-Robot-Gateway-Key","retention-test-key"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.duration").value(5));
    }
    @Test void retiredCaptureIsAbsentFromCatalogAndCannotCreateNewMissionsOrActivate() {
        assertThat(capabilities.supports("EXECUTE_ACTION","CAPTURE_MEDIA")).isFalse();
        assertThat(catalog.get("EXECUTE_ACTION").actions()).noneMatch(a->a.action().equals("CAPTURE_MEDIA"));
        long old=mission("EXECUTE_ACTION","CAPTURE_MEDIA",Map.of("schemaVersion",1,"mode","SNAPSHOT"));
        Long workflow=new TransactionTemplate(manager).execute(tx->missionRows.findById(old).orElseThrow().getWorkflow().getWorkflowId());
        assertThatThrownBy(()->service.create(owner,house,new com.hsmibot.mission.api.MissionDtos.Create(robot,"New","MANUAL",null,null,workflow)))
            .hasMessageContaining("CAPTURE_MEDIA");
        assertThat(workflowService.validate(owner,house,workflow).issues()).anyMatch(i->i.code().equals("WORKFLOW_ACTION_RETIRED"));
        execution.cancel(owner,old,null);
        new TransactionTemplate(manager).executeWithoutResult(tx->workflows.findById(workflow).orElseThrow().setStatus(com.hsmibot.workflow.entity.WorkflowStatus.DRAFT));
        assertThatThrownBy(()->workflowService.activate(owner,house,workflow)).hasMessageContaining("independent capture");
        Long task=workflowTasks.findByWorkflowWorkflowIdOrderBySequenceNo(workflow).getFirst().getWorkflowTaskId();
        var step=new com.hsmibot.workflow.dto.WorkflowDtos.StepWrite("Capture","EXECUTE_ACTION","CAPTURE_MEDIA",null,
            15,0,0,com.hsmibot.workflow.entity.DefinitionStatus.ENABLED,Map.of("mode","SNAPSHOT"),Map.of(),Map.of());
        assertThatThrownBy(()->workflowService.addStep(owner,house,workflow,task,step)).hasMessageContaining("independent capture");
    }
    @Test void concurrentCreateAndClaimKeepOneMediaAndOneStableToken() throws Exception {
        UUID id=UUID.randomUUID();var pool=java.util.concurrent.Executors.newFixedThreadPool(2);
        var start=new java.util.concurrent.CountDownLatch(1);
        try {
            java.util.concurrent.Callable<View> create=()->{start.await();return captures.create(owner,house,robot,snapshot(id));};
            var first=pool.submit(create);var second=pool.submit(create);start.countDown();
            View a=first.get(15,java.util.concurrent.TimeUnit.SECONDS),b=second.get(15,java.util.concurrent.TimeUnit.SECONDS);
            assertThat(a.media().id()).isEqualTo(b.media().id());
            var c=pool.submit(()->captures.claim(robot,id));var d=pool.submit(()->captures.claim(robot,id));
            assertThat(c.get(15,java.util.concurrent.TimeUnit.SECONDS).claimToken()).isEqualTo(d.get(15,java.util.concurrent.TimeUnit.SECONDS).claimToken());
            assertThat(jdbc.queryForObject("select count(*) from media where capture_request_id=?",Long.class,id)).isEqualTo(1);
        } finally {start.countDown();pool.shutdownNow();}
    }
    @Test void movingRobotDoesNotMoveExistingCaptureOwnership() {
        View job=captures.create(owner,house,robot,snapshot(UUID.randomUUID()));
        Long otherHouse=new TransactionTemplate(manager).execute(tx->{
            var h=new com.hsmibot.house.entity.House();h.setOwnerAccount(accounts.findById(owner).orElseThrow());
            h.setHouseName("Other House");h.setStatus("ACTIVE");houses.saveAndFlush(h);
            var member=new com.hsmibot.house.entity.HouseMember();member.setHouse(h);member.setAccount(h.getOwnerAccount());
            member.setRole(com.hsmibot.house.entity.MemberRole.OWNER);member.setStatus(com.hsmibot.house.entity.MemberStatus.ACTIVE);
            member.setDisplayName("Owner");members.saveAndFlush(member);return h.getHouseId();
        });
        jdbc.update("update robot set house_id=? where robot_id=?",otherHouse,robot);
        assertThat(captures.get(owner,house,robot,job.requestId()).houseId()).isEqualTo(house);
        assertThat(captures.pending(robot)).noneMatch(v->v.requestId().equals(job.requestId()));
        assertThatThrownBy(()->captures.claim(robot,job.requestId())).hasMessageContaining("not found");
        assertThat(captures.list(owner,house,robot,0,20).items()).anyMatch(v->v.requestId().equals(job.requestId()));
    }
}
