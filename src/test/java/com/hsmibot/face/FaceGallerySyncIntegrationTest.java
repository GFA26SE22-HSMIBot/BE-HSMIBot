package com.hsmibot.face;

import com.hsmibot.account.entity.*;
import com.hsmibot.account.repository.AccountRepository;
import com.hsmibot.face.service.*;
import com.hsmibot.face.dto.FaceDtos.StatusWrite;
import com.hsmibot.face.repository.FaceImageRepository;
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

@SpringBootTest(properties="app.robot.gateway.shared-secret=gallery-test-key")
@AutoConfigureMockMvc @ActiveProfiles("test")
class FaceGallerySyncIntegrationTest {
    @Autowired HouseService houses;
    @Autowired AccountRepository accounts;
    @Autowired HouseRepository houseRepo;
    @Autowired RobotRepository robots;
    @Autowired MqttSettings gateway;
    @Autowired FaceService faces;
    @Autowired PrivateFaceStorage storage;
    @Autowired FaceImageRepository images;
    @Autowired FaceGallerySyncService gallery;
    @Autowired MockMvc mvc;
    @Autowired JsonMapper json;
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
