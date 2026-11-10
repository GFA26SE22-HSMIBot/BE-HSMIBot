package com.hsmibot.media;

import com.hsmibot.media.api.CaptureDtos.*;
import com.hsmibot.media.service.CaptureRequestService;
import com.hsmibot.media.repository.CaptureRequestRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.support.TransactionTemplate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.context.annotation.Import;
import java.time.*;
import java.nio.file.*;
import java.net.*;
import java.net.http.*;
import java.io.*;
import static org.mockito.Mockito.*;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Real H2/HTTP admission and ledger, storage double; no Step or MQTT dispatch is needed for new captures. */
@Import(IndependentCaptureIntegrationTest.TimeConfig.class)
class IndependentCaptureIntegrationTest extends MediaRetentionIntegrationTest {
    @TestConfiguration static class TimeConfig {
        @Bean @Primary MutableCaptureClock captureClock(){return new MutableCaptureClock();}
    }
    static class MutableCaptureClock extends Clock {
        private volatile Instant instant=Instant.now();
        public ZoneId getZone(){return ZoneOffset.UTC;}
        public Clock withZone(ZoneId zone){return Clock.fixed(instant,zone);}
        public Instant instant(){return instant;}
        void advance(Duration duration){instant=instant.plus(duration);}
        void reset(){instant=Instant.now();}
    }
    @Autowired MutableCaptureClock captureClock;
    @Autowired com.hsmibot.media.service.CaptureQueueExpiry queueExpiry;
    @BeforeEach void resetCaptureClock(){captureClock.reset();}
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

    @Test void listFiltersByModeAndStatusAndSearch() {
        View snap = captures.create(owner, house, robot, snapshot(UUID.randomUUID()));
        View vid = captures.create(owner, house, robot, new Create(UUID.randomUUID(), "VIDEO", 5));
        var snapList = captures.list(owner, house, robot, "SNAPSHOT", null, null, null, null, 0, 20);
        assertThat(snapList.items()).anyMatch(v -> v.requestId().equals(snap.requestId()));
        assertThat(snapList.items()).noneMatch(v -> v.requestId().equals(vid.requestId()));

        var vidList = captures.list(owner, house, robot, "VIDEO", null, null, null, null, 0, 20);
        assertThat(vidList.items()).anyMatch(v -> v.requestId().equals(vid.requestId()));
        assertThat(vidList.items()).noneMatch(v -> v.requestId().equals(snap.requestId()));

        var searchSnap = captures.list(owner, house, robot, null, null, null, null, snap.requestId().toString().substring(0, 8), 0, 20);
        assertThat(searchSnap.items()).anyMatch(v -> v.requestId().equals(snap.requestId()));
        assertThat(searchSnap.items()).noneMatch(v -> v.requestId().equals(vid.requestId()));
    }

    @Test void listSurvivesCaptureRequestWithoutMediaRow() {
        View snap = captures.create(owner, house, robot, snapshot(UUID.randomUUID()));
        media.deleteAll(media.findByCaptureRequestRequestId(snap.requestId()).stream().toList());
        var page = captures.list(owner, house, robot, 0, 20);
        assertThat(page.items()).anyMatch(v -> v.requestId().equals(snap.requestId()) && v.media() == null);
    }

    @Test void queuedDeadlineIsFixedAndLateClaimCommitsCancellationWithoutQuotaChanges() throws Exception {
        View job=captures.create(owner,house,robot,snapshot(UUID.randomUUID()));
        assertThat(job.queueExpiresAt()).isEqualTo(job.createdAt().plusHours(24));
        long published=quota("published_bytes"),reserved=quota("reserved_bytes");
        captureClock.advance(Duration.ofDays(2));
        View replay=captures.create(owner,house,robot,snapshot(job.requestId()));
        assertThat(replay.media().id()).isEqualTo(job.media().id());
        assertThat(replay.queueExpiresAt()).isEqualTo(job.queueExpiresAt());
        assertThat(replay.captureStatus()).isEqualTo("CANCELED");
        assertThat(replay.cancellationReason()).isEqualTo("QUEUE_EXPIRED");
        assertThat(captures.pending(robot)).noneMatch(v->v.requestId().equals(job.requestId()));
        mvc.perform(post("/api/gateway/robots/{robot}/captures/{id}/claim",robot,job.requestId())
                .header("X-Robot-Gateway-Key","retention-test-key"))
            .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("CAPTURE_EXPIRED"));
        // A fresh DB read proves expiry was committed despite the 409 response.
        assertThat(captureRows.findById(job.requestId()).orElseThrow().getStatus()).isEqualTo("CANCELED");
        assertThat(captures.cancel(owner,house,robot,job.requestId()).cancellationReason()).isEqualTo("QUEUE_EXPIRED");
        assertThat(row(job.media().id()).getUploadStatus()).isEqualTo("PENDING");
        assertThat(quota("published_bytes")).isEqualTo(published);
        assertThat(quota("reserved_bytes")).isEqualTo(reserved);
        assertThat(mediaBytes).isEmpty();assertThat(stagedBytes).isEmpty();
    }

    @Test void queueSweepIsIdempotentAndDoesNotTimeoutClaimedOrLocalReadyJobs() {
        View queued=captures.create(owner,house,robot,snapshot(UUID.randomUUID()));
        View claimed=captures.create(owner,house,robot,snapshot(UUID.randomUUID()));
        UUID token=captures.claim(robot,claimed.requestId()).claimToken();
        captureClock.advance(Duration.ofDays(2));
        queueExpiry.runOnce();
        assertThat(captureRows.findById(queued.requestId()).orElseThrow().getStatus()).isEqualTo("CANCELED");
        assertThat(captures.claim(robot,claimed.requestId()).claimToken()).isEqualTo(token);
        captures.result(robot,claimed.requestId(),ready(token,new byte[8]));
        queueExpiry.runOnce();queueExpiry.runOnce();
        assertThat(captures.get(owner,house,robot,claimed.requestId()).captureStatus()).isEqualTo("LOCAL_READY");
        assertThat(captures.create(owner,house,robot,snapshot(queued.requestId())).media().id()).isEqualTo(queued.media().id());
    }

    @Test void ownerCancellationIsExplicitAndCannotBeReplacedByQueueExpiry() {
        View job=captures.create(owner,house,robot,snapshot(UUID.randomUUID()));
        assertThat(captures.cancel(owner,house,robot,job.requestId()).cancellationReason()).isEqualTo("USER_CANCELED");
        captureClock.advance(Duration.ofDays(2));queueExpiry.runOnce();
        assertThat(captures.cancel(owner,house,robot,job.requestId()).cancellationReason()).isEqualTo("USER_CANCELED");
    }

    @Test void openApiPublishesQueueDeadlineAndExpiryConflict() throws Exception {
        var response=mvc.perform(get("/v3/api-docs")).andExpect(status().isOk()).andReturn();
        var document=json.readTree(response.getResponse().getContentAsString());
        var view=document.path("components").path("schemas").path("IndependentCaptureView").path("properties");
        assertThat(view.has("queueExpiresAt")).isTrue();assertThat(view.has("updatedAt")).isTrue();
        assertThat(view.has("cancellationReason")).isTrue();
        var claim=document.path("paths").path("/api/gateway/robots/{robotId}/captures/{requestId}/claim").path("post");
        assertThat(claim.path("operationId").asText()).isEqualTo("claimRobotCapture");
        assertThat(claim.path("responses").path("409").path("description").asText()).contains("CAPTURE_EXPIRED");
    }

    @Test void robotHttpSimulatorUsesRealJpegAndFilesystemWithLostResponseRetry(@TempDir Path temp) throws Exception {
        var local=useFilesystem(temp);
        try {
            byte[] jpeg=jpeg();long published=quota("published_bytes"),reserved=quota("reserved_bytes");
            var client=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
            String userPath="/api/houses/"+house+"/robots/"+robot+"/captures";
            String gatewayPath="/api/gateway/robots/"+robot+"/captures";
            UUID request=UUID.randomUUID();String create=json.writeValueAsString(snapshot(request));
            var created=sendJson(client,"POST",userPath,create,true,200).path("data");
            long id=created.path("media").path("id").asLong();
            assertThat(sendJson(client,"POST",userPath,create,true,200).path("data").path("media").path("id").asLong()).isEqualTo(id);
            assertThat(created.path("claimToken").isNull()).isTrue();
            var claim=sendJson(client,"POST",gatewayPath+"/"+request+"/claim","{}",false,200).path("data");
            UUID token=UUID.fromString(claim.path("claimToken").asText());
            assertThat(sendJson(client,"POST",gatewayPath+"/"+request+"/claim","{}",false,200)
                    .path("data").path("claimToken").asText()).isEqualTo(token.toString());
            sendJson(client,"POST",gatewayPath+"/"+request+"/result",json.writeValueAsString(ready(token,jpeg)),false,200);
            assertThat(row(id).getUploadStatus()).isEqualTo("PENDING");
            var before=client.send(http("GET","/api/media/"+id+"/content",true).build(),HttpResponse.BodyHandlers.discarding());
            assertThat(before.statusCode()).isEqualTo(404);
            assertThat(quota("published_bytes")).isEqualTo(published);assertThat(quota("reserved_bytes")).isEqualTo(reserved);
            // Complete admission/storage/finalization, then deliberately lose the response body.
            var lost=client.send(uploadRequest(id,jpeg,"image/jpeg"),HttpResponse.BodyHandlers.ofInputStream());
            try(var ignored=lost.body()) {
                assertThat(lost.statusCode()).isEqualTo(200);
                assertThat(row(id).getUploadStatus()).isEqualTo("AVAILABLE");
            }
            var restarted=HttpClient.newHttpClient();
            var uploaded=restarted.send(uploadRequest(id,jpeg,"image/jpeg"),HttpResponse.BodyHandlers.ofByteArray());
            assertThat(uploaded.statusCode()).isEqualTo(200);
            var metadata=json.readTree(uploaded.body()).path("data");
            assertThat(metadata.path("id").asLong()).isEqualTo(id);
            assertThat(metadata.path("mimeType").asText()).isEqualTo("image/jpeg");
            assertThat(metadata.path("fileSize").asLong()).isEqualTo(jpeg.length);
            assertThat(metadata.path("sha256").asText()).isEqualTo(sha256(jpeg));
            assertThat(metadata.path("uploadStatus").asText()).isEqualTo("AVAILABLE");
            String key=metadata.path("objectKey").asText();
            assertThat(Files.readAllBytes(temp.resolve("objects").resolve(key))).containsExactly(jpeg);
            var download=restarted.send(http("GET","/api/media/"+id+"/content",true).build(),HttpResponse.BodyHandlers.ofByteArray());
            assertThat(download.statusCode()).isEqualTo(200);assertThat(download.body()).containsExactly(jpeg);
            var range=restarted.send(http("GET","/api/media/"+id+"/content",true).header("Range","bytes=0-15").build(),HttpResponse.BodyHandlers.ofByteArray());
            assertThat(range.statusCode()).isEqualTo(206);assertThat(range.body()).containsExactly(Arrays.copyOf(jpeg,16));
            var blocked=restarted.send(http("GET","/api/media/"+id+"/content",false).build(),HttpResponse.BodyHandlers.discarding());
            assertThat(blocked.statusCode()).isEqualTo(401);
            assertThat(quota("published_bytes")).isEqualTo(published+jpeg.length);assertThat(quota("reserved_bytes")).isEqualTo(reserved);
            for(int attempt=0;attempt<2;attempt++) {
                var deleted=restarted.send(http("DELETE","/api/media/"+id,true).build(),HttpResponse.BodyHandlers.discarding());
                assertThat(deleted.statusCode()).isEqualTo(204);
            }
            assertThat(local.exists(key)).isFalse();
            assertThat(quota("published_bytes")).isEqualTo(published);assertThat(quota("reserved_bytes")).isEqualTo(reserved);
            assertThat(sendJson(restarted,"GET",userPath+"/"+request,null,true,200).path("data").path("captureStatus").asText()).isEqualTo("LOCAL_READY");
        } finally {org.springframework.test.util.ReflectionTestUtils.invokeMethod(local,"releaseInstanceLock");}
    }

    @Test void robotHttpSimulatorNetworkFailureAndWrongChecksumKeepSameReservation(@TempDir Path temp) throws Exception {
        var local=useFilesystem(temp);
        try {
            byte[] jpeg=jpeg();View job=captures.create(owner,house,robot,snapshot(UUID.randomUUID()));localReady(job,jpeg);
            long id=job.media().id(),published=quota("published_bytes"),reserved=quota("reserved_bytes");
            int closedPort;try(var socket=new ServerSocket(0)){closedPort=socket.getLocalPort();}
            var offline=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).build();
            var lost=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+closedPort+"/api/gateway/robots/"+robot+"/media/"+id+"/upload")).timeout(Duration.ofSeconds(2)).POST(HttpRequest.BodyPublishers.ofByteArray(jpeg)).build();
            assertThatThrownBy(()->offline.send(lost,HttpResponse.BodyHandlers.discarding())).isInstanceOf(IOException.class);
            assertThat(row(id).getUploadStatus()).isEqualTo("PENDING");assertThat(quota("reserved_bytes")).isEqualTo(reserved);
            byte[] wrong=jpeg.clone();wrong[wrong.length/2]^=1;
            var mismatch=offline.send(uploadRequest(id,wrong,"image/jpeg"),HttpResponse.BodyHandlers.ofByteArray());
            assertThat(mismatch.statusCode()).isEqualTo(409);
            assertThat(json.readTree(mismatch.body()).path("code").asText()).isEqualTo("CAPTURE_CONTENT_MISMATCH");
            assertThat(quota("published_bytes")).isEqualTo(published);assertThat(quota("reserved_bytes")).isEqualTo(reserved);
            try(var stages=Files.list(temp.resolve(".staging"))){assertThat(stages.count()).isZero();}
            var retry=HttpClient.newHttpClient().send(uploadRequest(id,jpeg,"image/jpeg"),HttpResponse.BodyHandlers.ofByteArray());
            assertThat(retry.statusCode()).isEqualTo(200);assertThat(json.readTree(retry.body()).path("data").path("id").asLong()).isEqualTo(id);
            var changed=offline.send(uploadRequest(id,wrong,"image/jpeg"),HttpResponse.BodyHandlers.ofByteArray());
            assertThat(changed.statusCode()).isEqualTo(409);
            assertThat(quota("published_bytes")).isEqualTo(published+jpeg.length);assertThat(quota("reserved_bytes")).isEqualTo(reserved);
            mediaService.delete(owner,id);
            assertThat(quota("published_bytes")).isEqualTo(published);
        } finally {org.springframework.test.util.ReflectionTestUtils.invokeMethod(local,"releaseInstanceLock");}
    }

    private HttpRequest.Builder http(String method,String path,boolean user) {
        var builder=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+serverPort+path)).timeout(Duration.ofSeconds(15));
        if(user)builder.header("Authorization","Bearer "+accessToken(owner));
        else if(path.startsWith("/api/gateway/"))builder.header("X-Robot-Gateway-Key","retention-test-key");
        return builder.method(method,HttpRequest.BodyPublishers.noBody());
    }
    private tools.jackson.databind.JsonNode sendJson(HttpClient client,String method,String path,String body,boolean user,int expected) throws Exception {
        var builder=http(method,path,user);
        if(body!=null)builder.header("Content-Type","application/json").method(method,HttpRequest.BodyPublishers.ofString(body));
        var response=client.send(builder.build(),HttpResponse.BodyHandlers.ofByteArray());
        assertThat(response.statusCode()).as("%s %s",method,path).isEqualTo(expected);
        return json.readTree(response.body());
    }
    private HttpRequest uploadRequest(long id,byte[] bytes,String mime) throws IOException {
        String boundary="capture-"+UUID.randomUUID();var body=new ByteArrayOutputStream();
        body.write(("--"+boundary+"\r\nContent-Disposition: form-data; name=\"file\"; filename=\"capture.jpg\"\r\nContent-Type: "+mime+"\r\n\r\n").getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        body.write(bytes);body.write(("\r\n--"+boundary+"--\r\n").getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        return http("POST","/api/gateway/robots/"+robot+"/media/"+id+"/upload",false)
                .header("Content-Type","multipart/form-data; boundary="+boundary).POST(HttpRequest.BodyPublishers.ofByteArray(body.toByteArray())).build();
    }
    private byte[] jpeg() throws IOException {
        var image=new java.awt.image.BufferedImage(8,8,java.awt.image.BufferedImage.TYPE_INT_RGB);
        image.setRGB(2,2,0x5ca6ff);var output=new ByteArrayOutputStream();
        assertThat(javax.imageio.ImageIO.write(image,"jpeg",output)).isTrue();return output.toByteArray();
    }
    private com.hsmibot.media.service.LocalMediaStorage useFilesystem(Path root) throws Exception {
        var local=new com.hsmibot.media.service.LocalMediaStorage(root.toString(),"",26214400,5368709120L,0,false,3,"LOCAL_VPS");
        org.springframework.test.util.ReflectionTestUtils.invokeMethod(local,"initialize");
        reset(storage);
        when(storage.stage(anyString(),any(),anyLong())).thenAnswer(c->local.stage(c.getArgument(0),c.getArgument(1),c.getArgument(2)));
        when(storage.inspectStaging(anyString())).thenAnswer(c->local.inspectStaging(c.getArgument(0)));
        when(storage.publish(anyString(),anyString(),any())).thenAnswer(c->local.publish(c.getArgument(0),c.getArgument(1),c.getArgument(2)));
        when(storage.inspect(anyString(),anyString())).thenAnswer(c->local.inspect(c.getArgument(0),c.getArgument(1)));
        when(storage.inspectForDelete(anyString(),anyString())).thenAnswer(c->local.inspectForDelete(c.getArgument(0),c.getArgument(1)));
        when(storage.open(anyString())).thenAnswer(c->local.open(c.getArgument(0)));
        when(storage.exists(anyString())).thenAnswer(c->local.exists(c.getArgument(0)));
        doAnswer(c->{local.cleanup(c.getArgument(0));return null;}).when(storage).cleanup(anyString());
        doAnswer(c->{local.delete(c.getArgument(0));return null;}).when(storage).delete(anyString());
        return local;
    }
}

