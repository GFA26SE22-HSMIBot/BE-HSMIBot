package com.hsmibot.face;

import com.hsmibot.account.entity.*;
import com.hsmibot.account.repository.AccountRepository;
import com.hsmibot.face.service.*;
import com.hsmibot.face.recognition.FaceAiClient;
import com.hsmibot.face.entity.FaceImage;
import com.hsmibot.face.dto.FaceDtos.StatusWrite;
import com.hsmibot.face.repository.FaceImageRepository;
import com.hsmibot.face.repository.FaceGallerySyncAckRepository;
import com.hsmibot.face.repository.FaceEnrollmentAttemptRepository;
import com.hsmibot.face.dto.FaceGalleryDtos.SyncReport;
import com.hsmibot.auth.service.JwtService;
import com.hsmibot.house.dto.HouseDtos.*;
import com.hsmibot.house.repository.HouseRepository;
import com.hsmibot.house.service.HouseService;
import com.hsmibot.robot.entity.Robot;
import com.hsmibot.robot.repository.RobotRepository;
import com.hsmibot.workflow.mqtt.MqttSettings;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.*;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.mock.web.MockMultipartFile;
import tools.jackson.databind.json.JsonMapper;
import java.awt.image.BufferedImage;
import javax.imageio.ImageIO;
import java.io.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.time.*;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.any;

@SpringBootTest(properties="app.robot.gateway.shared-secret=gallery-test-key")
@AutoConfigureMockMvc @ActiveProfiles("test")
class FaceGallerySyncIntegrationTest {
    @Autowired HouseService houses;
    @Autowired AccountRepository accounts;
    @Autowired HouseRepository houseRepo;
    @Autowired RobotRepository robots;
    @Autowired MqttSettings gateway;
    @Autowired FaceService faces;
    @MockitoSpyBean PrivateFaceStorage storage;
    @MockitoSpyBean FaceImageRepository images;
    @MockitoSpyBean FaceAiClient ai;
    @Autowired FaceGallerySyncService gallery;
    @Autowired MockMvc mvc;
    @Autowired JsonMapper json;
    @Autowired FaceGallerySyncAckRepository acknowledgements;
    @Autowired FaceEnrollmentAttemptRepository enrollmentAttempts;
    @Autowired JwtService jwt;
    static final Path ROOT=temp();
    static Path temp(){try{return Files.createTempDirectory("face-gallery-test-").toRealPath();}catch(IOException e){throw new UncheckedIOException(e);}}
    @DynamicPropertySource static void properties(DynamicPropertyRegistry p){p.add("app.face.storage-root",()->ROOT.toString());}
    Long owner,house,member,robot;
    @BeforeEach void setup(){
        var account=new Account();account.setEmail(UUID.randomUUID()+"@example.com");account.setFullName("Fixture");
        account.setStatus(AccountStatus.ACTIVE);account.setEmailVerifiedAt(Instant.now());account.setPasswordHash("fixture");
        account.setCreatedAt(LocalDateTime.now());account.setUpdatedAt(account.getCreatedAt());owner=accounts.saveAndFlush(account).getAccountId();
        house=houses.create(owner,new HouseWrite("Gallery fixture",null,null)).house().houseId();
        member=houses.add(owner,house,new MemberWrite("Fixture member")).houseMemberId();
        var r=new Robot();r.setHouse(houseRepo.findById(house).orElseThrow());r.setRobotName("Fixture");r.setSerialNumber(UUID.randomUUID().toString());r.setStatus("OFFLINE");
        r.setCreatedAt(LocalDateTime.now());r.setUpdatedAt(r.getCreatedAt());robot=robots.saveAndFlush(r).getRobotId();gateway.setRobotDatabaseId(robot);
        faces.create(owner,house,member);
    }
    MockMultipartFile png() throws IOException {
        var out=new ByteArrayOutputStream();ImageIO.write(new BufferedImage(4,4,BufferedImage.TYPE_INT_RGB),"png",out);
        return new MockMultipartFile("file","../../person name.exe","text/plain",out.toByteArray());
    }
    Long activeImage() throws IOException {
        Long id=faces.upload(owner,house,member,png()).imageId();faces.status(owner,house,member,new StatusWrite("ACTIVE"));return id;
    }
    String url(){return "/api/gateway/robots/"+robot+"/face-gallery";}
    SyncReport ready(){var m=gallery.manifest(robot);return new SyncReport(house,m.version(),"READY",m.images().size(),"a".repeat(64),null);}
    String syncState(){return gallery.status(owner,house).getFirst().state();}
    List<MockMultipartFile> enrollmentFiles(int seed) throws IOException {
        var result=new ArrayList<MockMultipartFile>();
        for(int slot=1;slot<=5;slot++) {
            var image=new BufferedImage(100,100,BufferedImage.TYPE_INT_RGB);
            image.setRGB(10,10,seed+slot);var out=new ByteArrayOutputStream();ImageIO.write(image,"png",out);
            result.add(new MockMultipartFile("slot"+slot,"untrusted-name.png","image/png",out.toByteArray()));
        }
        return result;
    }
    void acceptEnrollment() {
        float[] vector=new float[512];vector[0]=1;
        doReturn(new FaceAiClient.Enrollment("a".repeat(64),List.of(vector,vector,vector,vector,vector)))
            .when(ai).enroll(anyList());
    }
    String profileUrl(){return "/api/houses/"+house+"/members/"+member+"/face-profile";}
    @Test void existingFrontendEnrollmentSlotsAutoActivateAndProduceVersionedGallery() throws Exception {
        acceptEnrollment();var request=multipart(profileUrl()+"/enrollment");
        for(var file:enrollmentFiles(100))request.file(file);
        // A validated complete set becomes ACTIVE atomically.
        mvc.perform(request.header("Authorization","Bearer "+jwt.issue(owner)))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("ACTIVE"))
            .andExpect(jsonPath("$.data.images.length()").value(5));
        var manifest=gallery.manifest(robot);assertThat(manifest.images()).hasSize(5);
        for(var image:manifest.images()) {
            var bytes=gallery.download(robot,image.imageId(),manifest.version()).bytes();
            assertThat(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))).isEqualTo(image.sha256());
        }
        gallery.report(robot,new SyncReport(house,manifest.version(),"READY",5,"a".repeat(64),null));
        assertThat(syncState()).isEqualTo("SYNCED");
    }
    @Test void replacingEnrollmentRejectsOldPiAckAndRetiresOnlyOldOriginals() throws Exception {
        acceptEnrollment();faces.enroll(owner,house,member,new ArrayList<>(enrollmentFiles(100)));
        faces.status(owner,house,member,new StatusWrite("ACTIVE"));var old=ready();gallery.report(robot,old);
        var oldImages=gallery.manifest(robot).images();var oldKeys=oldImages.stream().map(i->images.findById(i.imageId()).orElseThrow().getStorageKey()).toList();
        faces.enroll(owner,house,member,new ArrayList<>(enrollmentFiles(200)));
        assertThat(syncState()).isEqualTo("PENDING");
        assertThat(gallery.manifest(robot).images()).hasSize(5).noneMatch(i->oldImages.stream().anyMatch(o->o.imageId().equals(i.imageId())));
        assertThatThrownBy(()->gallery.report(robot,old)).hasMessageContaining("Gallery changed");
        assertThat(oldKeys).allMatch(k->!Files.exists(ROOT.resolve(k)));
        gallery.report(robot,ready());assertThat(syncState()).isEqualTo("SYNCED");
    }
    @Test void rejectedOrUnavailableEnrollmentPreservesCurrentGallery() throws Exception {
        acceptEnrollment();faces.enroll(owner,house,member,new ArrayList<>(enrollmentFiles(100)));
        var old=gallery.manifest(robot);
        Set<Path> before;try(var stream=Files.list(ROOT)){before=stream.collect(java.util.stream.Collectors.toSet());}
        doThrow(new FaceAiClient.RejectedException("FACE_NOT_FRONTAL",1,"Ảnh 1: ảnh gốc phải chính diện."))
            .when(ai).enroll(anyList());
        var request=multipart(profileUrl()+"/enrollment");for(var f:enrollmentFiles(200))request.file(f);
        mvc.perform(request.header("Authorization","Bearer "+jwt.issue(owner)))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("FACE_NOT_FRONTAL"));
        assertThat(gallery.manifest(robot)).isEqualTo(old);
        doThrow(new FaceAiClient.UnavailableException("AI_UNAVAILABLE")).when(ai).enroll(anyList());
        assertThatThrownBy(()->faces.enroll(owner,house,member,new ArrayList<>(enrollmentFiles(300))))
            .hasMessageContaining("đã được lưu an toàn");
        assertThat(gallery.manifest(robot)).isEqualTo(old);
        try(var stream=Files.list(ROOT)){
            var after=stream.collect(java.util.stream.Collectors.toSet());
            assertThat(after).containsAll(before).hasSize(before.size()+5);
        }
        assertThat(enrollmentAttempts.findByProfileFaceProfileIdAndStatus(
                images.findById(old.images().getFirst().imageId()).orElseThrow().getProfile().getFaceProfileId(), "PENDING"))
                .hasSize(1);
    }
    @Test void incompleteOrMissingAiVectorsNeverReplaceCurrentGallery() throws Exception {
        acceptEnrollment();faces.enroll(owner,house,member,new ArrayList<>(enrollmentFiles(100)));
        var old=gallery.manifest(robot);
        assertThatThrownBy(()->faces.enroll(owner,house,member,new ArrayList<>(enrollmentFiles(200).subList(0,4))))
            .hasMessageContaining("đúng 5 ảnh");
        doReturn(new FaceAiClient.Enrollment("a".repeat(64), java.util.Arrays.asList(null,null,null,null,null)))
            .when(ai).enroll(anyList());
        assertThatThrownBy(()->faces.enroll(owner,house,member,new ArrayList<>(enrollmentFiles(300))))
            .hasMessageContaining("đủ 5 embedding");
        assertThat(gallery.manifest(robot)).isEqualTo(old);
    }
    @Test void enrollmentRollbackRetainsOldGalleryAndRemovesUncommittedFiles() throws Exception {
        acceptEnrollment();faces.enroll(owner,house,member,new ArrayList<>(enrollmentFiles(100)));
        faces.status(owner,house,member,new StatusWrite("ACTIVE"));var old=gallery.manifest(robot);
        Set<Path> before;try(var stream=Files.list(ROOT)){before=stream.collect(java.util.stream.Collectors.toSet());}
        doThrow(new IllegalStateException("enrollment commit fixture")).when(images).save(any(FaceImage.class));
        assertThatThrownBy(()->faces.enroll(owner,house,member,new ArrayList<>(enrollmentFiles(200))))
            .hasMessageContaining("enrollment commit fixture");
        assertThat(gallery.manifest(robot)).isEqualTo(old);
        try(var stream=Files.list(ROOT)){assertThat(stream.collect(java.util.stream.Collectors.toSet())).isEqualTo(before);}
    }
    @Test void retiredFileCleanupFailureNeverDeletesNewlyCommittedGallery() throws Exception {
        acceptEnrollment();faces.enroll(owner,house,member,new ArrayList<>(enrollmentFiles(100)));
        faces.status(owner,house,member,new StatusWrite("ACTIVE"));var before=gallery.manifest(robot);
        for(var image:before.images()) {
            String key=images.findById(image.imageId()).orElseThrow().getStorageKey();
            doThrow(new IllegalStateException("retired storage cleanup failure")).when(storage).delete(key);
        }
        faces.enroll(owner,house,member,new ArrayList<>(enrollmentFiles(200)));
        var after=gallery.manifest(robot);
        assertThat(after.images()).hasSize(5);assertThat(after.version()).isNotEqualTo(before.version());
        for(var image:after.images())assertThat(gallery.download(robot,image.imageId(),after.version()).bytes()).isNotEmpty();
    }
    @Test void acknowledgementIsDurableIdempotentAndSeparatesImagesFromAi() throws Exception {
        activeImage();assertThat(syncState()).isEqualTo("PENDING");var r=ready();
        gallery.report(robot,new SyncReport(house,r.version(),"IMAGES_READY",r.imageCount(),null,null));
        assertThat(syncState()).isEqualTo("IMAGES_READY");
        mvc.perform(post(url()+"/sync-status").header("X-Robot-Gateway-Key","gallery-test-key")
            .contentType("application/json").content(json.writeValueAsString(r))).andExpect(status().isNoContent());
        gallery.report(robot,r);assertThat(syncState()).isEqualTo("SYNCED");
        assertThat(acknowledgements.findById(robot)).isPresent();
        var rows=gallery.status(owner,house);assertThat(rows.getFirst().modelFingerprint()).isEqualTo("a".repeat(64));
    }
    @Test void addingAndDeletingImagesImmediatelyInvalidateOldAcknowledgement() throws Exception {
        Long first=activeImage();var old=ready();gallery.report(robot,old);
        faces.upload(owner,house,member,png());assertThat(syncState()).isEqualTo("PENDING");
        mvc.perform(post(url()+"/sync-status").header("X-Robot-Gateway-Key","gallery-test-key")
            .contentType("application/json").content(json.writeValueAsString(old)))
            .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("FACE_GALLERY_CHANGED"));
        gallery.report(robot,ready());assertThat(syncState()).isEqualTo("SYNCED");
        faces.delete(owner,house,member,first);assertThat(syncState()).isEqualTo("PENDING");
    }
    @Test void disablingMemberRequiresAcknowledgedEmptyGallery() throws Exception {
        activeImage();gallery.report(robot,ready());houses.remove(owner,house,member);
        assertThat(syncState()).isEqualTo("PENDING");gallery.report(robot,ready());
        assertThat(syncState()).isEqualTo("SYNCED");assertThat(gallery.status(owner,house).getFirst().imageCount()).isZero();
    }
    @Test void houseTransferHidesOldAckAndRejectsOldHouseReport() throws Exception {
        activeImage();var old=ready();gallery.report(robot,old);
        Long other=houses.create(owner,new HouseWrite("Other gallery",null,null)).house().houseId();
        var r=robots.findById(robot).orElseThrow();r.setHouse(houseRepo.findById(other).orElseThrow());robots.saveAndFlush(r);
        assertThat(gallery.status(owner,house)).isEmpty();
        var view=gallery.status(owner,other).getFirst();assertThat(view.state()).isEqualTo("PENDING");
        assertThat(view.appliedVersion()).isNull();assertThat(view.modelFingerprint()).isNull();
        mvc.perform(post(url()+"/sync-status").header("X-Robot-Gateway-Key","gallery-test-key")
            .contentType("application/json").content(json.writeValueAsString(old))).andExpect(status().isConflict());
        var m=gallery.manifest(robot);gallery.report(robot,new SyncReport(other,m.version(),"READY",0,"b".repeat(64),null));
        assertThat(gallery.status(owner,other).getFirst().state()).isEqualTo("SYNCED");
    }
    @Test void staleAndErrorCannotAppearAsSynced() throws Exception {
        activeImage();var r=ready();gallery.report(robot,r);
        var ack=acknowledgements.findById(robot).orElseThrow();ack.setReportedAt(Instant.now().minusSeconds(120));acknowledgements.saveAndFlush(ack);
        assertThat(syncState()).isEqualTo("STALE");
        gallery.report(robot,new SyncReport(house,r.version(),"ERROR",r.imageCount(),null,"AI_PROCESSING_FAILED"));
        assertThat(syncState()).isEqualTo("ERROR");gallery.report(robot,r);assertThat(syncState()).isEqualTo("SYNCED");
    }
    @Test void reportRequiresCredentialsAndValidReadyEvidence() throws Exception {
        var r=ready();mvc.perform(post(url()+"/sync-status").contentType("application/json").content(json.writeValueAsString(r)))
            .andExpect(status().isUnauthorized());
        mvc.perform(post(url()+"/sync-status").header("X-Robot-Gateway-Key","gallery-test-key").contentType("application/json")
            .content(json.writeValueAsString(new SyncReport(house,r.version(),"READY",0,null,null))))
            .andExpect(status().isBadRequest());
        assertThat(syncState()).isEqualTo("PENDING");
    }
    @Test void frontendStatusIsHouseAuthorizedAndDocumented() throws Exception {
        String endpoint="/api/houses/"+house+"/face-gallery/sync-status";
        mvc.perform(get(endpoint)).andExpect(status().isUnauthorized());
        mvc.perform(get(endpoint).header("Authorization","Bearer "+jwt.issue(owner)))
            .andExpect(status().isOk()).andExpect(header().string("Cache-Control","no-store"))
            .andExpect(jsonPath("$.data[0].state").value("PENDING"));
        var outsider=new Account();outsider.setEmail(UUID.randomUUID()+"@example.com");outsider.setFullName("Other");
        outsider.setStatus(AccountStatus.ACTIVE);outsider.setEmailVerifiedAt(Instant.now());outsider.setCreatedAt(LocalDateTime.now());outsider.setUpdatedAt(outsider.getCreatedAt());
        Long other=accounts.saveAndFlush(outsider).getAccountId();
        mvc.perform(get(endpoint).header("Authorization","Bearer "+jwt.issue(other))).andExpect(status().isForbidden());
        var paths=json.readTree(mvc.perform(get("/v3/api-docs")).andReturn().getResponse().getContentAsString()).path("paths");
        assertThat(paths.path("/api/houses/{houseId}/face-gallery/sync-status").path("get").path("operationId").asString())
            .isEqualTo("getHouseFaceGallerySyncStatus");
        assertThat(paths.path("/api/gateway/robots/{robotId}/face-gallery/sync-status").path("post").path("responses").has("204")).isTrue();
    }
    @Test void normalizedNamingManifestAndAuthenticatedBytesMatch() throws Exception {
        Long id=activeImage();var m=gallery.manifest(robot);assertThat(m.images()).hasSize(1);
        var item=m.images().getFirst();String key=images.findById(id).orElseThrow().getStorageKey();
        assertThat(key).startsWith("house-"+house+"_member-"+member+"_profile-").endsWith(".png").doesNotContain("person");
        var bytes=storage.read(key);assertThat(item.sha256()).isEqualTo(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)));
        // Cross-language probe consumes the actual Java-generated manifest, not a hand-maintained example.
        Path contract=Path.of("target","face-gallery-contract");Files.createDirectories(contract);
        Files.writeString(contract.resolve("manifest.json"),json.writeValueAsString(m));Files.write(contract.resolve("image.png"),bytes);
        assertThat(item.fileName()).contains("_image-"+id+"_"+item.sha256()).endsWith(".png");
        mvc.perform(get(url()).header("X-Robot-Gateway-Key","gallery-test-key"))
            .andExpect(status().isOk()).andExpect(header().string("Cache-Control","no-store"))
            .andExpect(jsonPath("$.data.version").value(m.version()));
        mvc.perform(get(url()+"/images/"+id+"/content").param("version",m.version()).header("X-Robot-Gateway-Key","gallery-test-key"))
            .andExpect(status().isOk()).andExpect(content().contentType("image/png")).andExpect(content().bytes(bytes))
            .andExpect(header().string("ETag","\""+item.sha256()+"\""));
        assertThat(gallery.manifest(robot).version()).isEqualTo(m.version());
    }
    @Test void pendingInactiveAndRemovedMembersAreNotExported() throws Exception {
        faces.upload(owner,house,member,png());assertThat(gallery.manifest(robot).images()).isEmpty();
        faces.status(owner,house,member,new StatusWrite("ACTIVE"));var active=gallery.manifest(robot);assertThat(active.images()).hasSize(1);
        houses.remove(owner,house,member);var removed=gallery.manifest(robot);assertThat(removed.images()).isEmpty();assertThat(removed.version()).isNotEqualTo(active.version());
    }
    @Test void deletedOrDeactivatedImagesCannotBeDownloadedWithOldVersion() throws Exception {
        Long id=activeImage();var m=gallery.manifest(robot);faces.status(owner,house,member,new StatusWrite("INACTIVE"));
        mvc.perform(get(url()+"/images/"+id+"/content").param("version",m.version()).header("X-Robot-Gateway-Key","gallery-test-key"))
            .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("FACE_GALLERY_CHANGED"));
        faces.status(owner,house,member,new StatusWrite("ACTIVE"));faces.delete(owner,house,member,id);
        assertThat(gallery.manifest(robot).images()).isEmpty();
    }
    @Test void missingWrongCredentialsAndWrongRobotAreRejected() throws Exception {
        mvc.perform(get(url())).andExpect(status().isUnauthorized());
        mvc.perform(get(url()).header("X-Robot-Gateway-Key","wrong")).andExpect(status().isUnauthorized());
        mvc.perform(get(url()+"/images/1/content").param("version","a".repeat(64))).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/gateway/robots/"+(robot+9999)+"/face-gallery").header("X-Robot-Gateway-Key","gallery-test-key"))
            .andExpect(status().isForbidden());
    }
    @Test void reassignmentChangesScopeAndDoesNotExposePreviousHouse() throws Exception {
        Long id=activeImage();var old=gallery.manifest(robot);
        Long other=houses.create(owner,new HouseWrite("Other House",null,null)).house().houseId();
        var r=robots.findById(robot).orElseThrow();r.setHouse(houseRepo.findById(other).orElseThrow());robots.saveAndFlush(r);
        var current=gallery.manifest(robot);assertThat(current.houseId()).isEqualTo(other);assertThat(current.images()).isEmpty();assertThat(current.version()).isNotEqualTo(old.version());
        mvc.perform(get(url()+"/images/"+id+"/content").param("version",current.version()).header("X-Robot-Gateway-Key","gallery-test-key"))
            .andExpect(status().isNotFound());
    }
    @Test void legacyUuidFilesAndCleanupDiscoveryRemainCompatible() throws Exception {
        var prepared=storage.prepare(png());String legacy=storage.write(prepared);assertThat(legacy).matches("[a-f0-9-]{36}\\.png");
        assertThat(storage.read(legacy)).isEqualTo(prepared.bytes());
        Long id=activeImage();String named=images.findById(id).orElseThrow().getStorageKey();
        assertThat(storage.oldFiles(Instant.now().plusSeconds(60))).contains(legacy,named);
        storage.delete(legacy);assertThat(Files.exists(ROOT.resolve(legacy))).isFalse();
    }
    @Test void invalidVersionAndMissingCanonicalFileFailClosed() throws Exception {
        Long id=activeImage();
        mvc.perform(get(url()+"/images/"+id+"/content").param("version","invalid").header("X-Robot-Gateway-Key","gallery-test-key"))
            .andExpect(status().isBadRequest());
        Files.delete(ROOT.resolve(images.findById(id).orElseThrow().getStorageKey()));
        mvc.perform(get(url()).header("X-Robot-Gateway-Key","gallery-test-key"))
            .andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.code").value("FACE_STORAGE_UNAVAILABLE"));
    }
    @Test void openApiDescribesGatewayAuthAndManifestContract() throws Exception {
        var response=mvc.perform(get("/v3/api-docs")).andExpect(status().isOk()).andReturn();
        var paths=json.readTree(response.getResponse().getContentAsString()).path("paths");
        var op=paths.path("/api/gateway/robots/{robotId}/face-gallery").path("get");
        assertThat(op.path("operationId").asString()).isEqualTo("getRobotFaceGalleryManifest");
        assertThat(op.path("responses").has("401")).isTrue();assertThat(op.path("responses").has("409")).isTrue();
        mvc.perform(get("/v3/api-docs.yaml")).andExpect(status().isOk());
    }
}
