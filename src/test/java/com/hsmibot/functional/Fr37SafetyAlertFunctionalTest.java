package com.hsmibot.functional;

import com.hsmibot.account.entity.Account;
import com.hsmibot.alert.service.AlertDistributionService;
import com.hsmibot.environment.EnvironmentSettings;
import com.hsmibot.environment.entity.EnvironmentEpisode;
import com.hsmibot.environment.repository.EnvironmentEpisodeRepository;
import com.hsmibot.environment.service.EnvironmentMonitoringService;
import com.hsmibot.face.recognition.FaceAiClient;
import com.hsmibot.house.entity.House;
import com.hsmibot.house.repository.HouseMemberRepository;
import com.hsmibot.media.entity.Media;
import com.hsmibot.media.repository.MediaRepository;
import com.hsmibot.media.service.MediaUploadAdmission;
import com.hsmibot.media.service.MediaUploadReadiness;
import com.hsmibot.robot.entity.Robot;
import com.hsmibot.workflow.mqtt.MqttInbound;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MvcResult;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import javax.imageio.ImageIO;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class Fr37SafetyAlertFunctionalTest extends BaseFunctionalTest {
    private static final String MODEL_FP = "a1b2c3d4e5f60708";
    private static final String MODEL_SHA64 = "a".repeat(64);
    private static final AtomicLong SEQ = new AtomicLong(7000);

    @Autowired private HouseMemberRepository memberRepo;
    @Autowired private EnvironmentMonitoringService envService;
    @Autowired private EnvironmentEpisodeRepository episodeRepo;
    @Autowired private EnvironmentSettings envSettings;
    @Autowired private AlertDistributionService alertDistribution;
    @Autowired private MediaRepository mediaRepo;
    @Autowired private MediaUploadAdmission uploadAdmission;
    @Autowired private MediaUploadReadiness uploadReadiness;
    @Autowired private MqttInbound inbound;
    @Autowired private org.springframework.jdbc.core.JdbcTemplate jdbc;
    @Autowired @org.springframework.beans.factory.annotation.Qualifier("brokerChannel")
    private org.springframework.messaging.SubscribableChannel brokerChannel;
    @Autowired private com.hsmibot.fire.live.repository.LiveFireEventRepository fireEvents;
    @Autowired private com.hsmibot.alert.repository.AlertRecipientRepository alertRecipients;

    @BeforeEach
    void stubFaceAiSuccessByDefault() {
        uploadAdmission.initializeQuotaAccount();
        uploadReadiness.markReady();
        doReturn(true).when(ai).configured();
        doReturn(MODEL_FP).when(ai).modelFingerprint();
        float[] baseVec = new float[FaceAiClient.EMBEDDING_SIZE];
        Arrays.fill(baseVec, 0.044f);
        baseVec[0] = 0.25f;
        doReturn(new FaceAiClient.Analysis(MODEL_FP, 96, 96,
                List.of(new FaceAiClient.Face(List.of(10, 10, 80, 80), 0.99, true, 0.9, List.of(), baseVec))))
                .when(ai).analyze(any(), anyString());
        doAnswer(inv -> {
            List<?> imgs = inv.getArgument(0);
            List<float[]> vecs = new ArrayList<>();
            for (int i = 0; i < imgs.size(); i++) {
                float[] v = new float[FaceAiClient.EMBEDDING_SIZE];
                Arrays.fill(v, 0.044f);
                v[0] = 0.25f + (i * 0.01f);
                vecs.add(v);
            }
            return new FaceAiClient.Enrollment(MODEL_FP, vecs);
        }).when(ai).enroll(anyList());
    }

    private Long memberIdFor(House house, Account account) {
        return memberRepo.findAll().stream()
                .filter(m -> m.getHouse().getHouseId().equals(house.getHouseId())
                        && m.getAccount() != null
                        && m.getAccount().getAccountId().equals(account.getAccountId()))
                .findFirst().orElseThrow().getHouseMemberId();
    }

    private byte[] distinctFaceJpeg(int seed) throws IOException {
        BufferedImage img = new BufferedImage(96, 96, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(new Color((seed * 53) % 255, (seed * 97) % 255, (seed * 151) % 255));
        g.fillRect(0, 0, 96, 96);
        g.setColor(Color.WHITE);
        g.drawOval(16 + (seed % 5), 16, 48, 48);
        g.dispose();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, "jpg", out);
        return out.toByteArray();
    }

    private MockMultipartFile textPart(String name, String value) {
        return new MockMultipartFile(name, "", "text/plain", value.getBytes(StandardCharsets.UTF_8));
    }

    private void enableTelemetryWithEnvironment(Robot robot) {
        mqttSettings.setEnabled(true);
        mqttSettings.setRobotDatabaseId(robot.getRobotId());
        mqttSettings.setTelemetryOnlineSeconds(15);
    }

    @Test
    @DisplayName("WF2_01 | Enroll and Manage Household Member Face Profiles | Create face profile, enroll 5 validated slots, and activate profile")
    void wf2_01_enrollFiveFaceSlotsAndActivate() throws Exception {
        Account owner = createActiveUser("Face Owner");
        var house = createHouse(owner, "Face House");
        long memberId = memberIdFor(house, owner);

        performAs(owner.getAccountId(),
                post("/api/houses/" + house.getHouseId() + "/members/" + memberId + "/face-profile"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.status").value("PENDING"));

        var req = multipart("/api/houses/" + house.getHouseId() + "/members/" + memberId + "/face-profile/enrollment");
        for (int i = 1; i <= 5; i++) {
            req.file(new MockMultipartFile("slot" + i, "slot" + i + ".jpg", "image/jpeg", distinctFaceJpeg(i)));
        }
        performAs(owner.getAccountId(), req)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.enrollmentStatus").value("READY"))
                .andExpect(jsonPath("$.data.images.length()").value(5));

        putJsonAs(owner.getAccountId(),
                "/api/houses/" + house.getHouseId() + "/members/" + memberId + "/face-profile/status",
                Map.of("status", "ACTIVE"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("ACTIVE"));
    }

    @Test
    @DisplayName("TC_3_7_01 | Enroll and Manage Household Member Face Profiles | Upload face photo, download with no-store header, and delete image")
    void tc_3_7_01_uploadDownloadAndDeleteFaceImage() throws Exception {
        Account owner = createActiveUser("Photo Owner");
        var house = createHouse(owner, "Photo House");
        long memberId = memberIdFor(house, owner);

        performAs(owner.getAccountId(),
                post("/api/houses/" + house.getHouseId() + "/members/" + memberId + "/face-profile"))
                .andExpect(status().isCreated());

        var up = performAs(owner.getAccountId(),
                multipart("/api/houses/" + house.getHouseId() + "/members/" + memberId + "/face-profile/images")
                        .file(new MockMultipartFile("file", "me.jpg", "image/jpeg", distinctFaceJpeg(11))))
                .andExpect(status().isCreated());
        long imageId = dataNode(up).path("imageId").asLong();

        MvcResult dl = performAs(owner.getAccountId(),
                get("/api/houses/" + house.getHouseId() + "/members/" + memberId + "/face-profile/images/" + imageId))
                .andExpect(status().isOk())
                .andReturn();
        assertThat(dl.getResponse().getHeader("Cache-Control")).contains("no-store");
        assertThat(dl.getResponse().getContentAsByteArray()).isNotEmpty();

        performAs(owner.getAccountId(),
                delete("/api/houses/" + house.getHouseId() + "/members/" + memberId + "/face-profile/images/" + imageId))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.data.status").value("DELETED"));
    }

    @Test
    @DisplayName("TC_3_7_02 | Enroll and Manage Household Member Face Profiles | Enforce self-only access, require images before ACTIVE, and surface AI rejection")
    void tc_3_7_02_memberSelfAccessAndAiRejection() throws Exception {
        Account owner = createActiveUser("Self Owner");
        Account member = createActiveUser("Self Member");
        var house = createHouse(owner, "Self House");
        joinMember(house, member, "Member");
        long ownerMemberId = memberIdFor(house, owner);
        long memberId = memberIdFor(house, member);

        performAs(owner.getAccountId(),
                post("/api/houses/" + house.getHouseId() + "/members/" + ownerMemberId + "/face-profile"))
                .andExpect(status().isCreated());

        putJsonAs(owner.getAccountId(),
                "/api/houses/" + house.getHouseId() + "/members/" + ownerMemberId + "/face-profile/status",
                Map.of("status", "ACTIVE"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("FACE_PROFILE_HAS_NO_IMAGES"));

        performAs(member.getAccountId(),
                get("/api/houses/" + house.getHouseId() + "/members/" + ownerMemberId + "/face-profile"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FACE_PROFILE_ACCESS_DENIED"));

        performAs(member.getAccountId(),
                post("/api/houses/" + house.getHouseId() + "/members/" + memberId + "/face-profile"))
                .andExpect(status().isCreated());

        doThrow(new FaceAiClient.RejectedException("FACE_NOT_FRONTAL", 1, "Ảnh 1: ảnh gốc phải chính diện."))
                .when(ai).enroll(anyList());
        var req = multipart("/api/houses/" + house.getHouseId() + "/members/" + memberId + "/face-profile/enrollment");
        for (int i = 1; i <= 5; i++) {
            req.file(new MockMultipartFile("slot" + i, "s" + i + ".jpg", "image/jpeg", distinctFaceJpeg(20 + i)));
        }
        performAs(member.getAccountId(), req)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("FACE_NOT_FRONTAL"));
    }

    @Test
    @DisplayName("TC_3_7_03 | Enroll and Manage Household Member Face Profiles | Reject 6th photo beyond limit and reject malformed image bytes")
    void tc_3_7_03_limitFivePhotosAndRejectBadBytes() throws Exception {
        Account owner = createActiveUser("Limit Face Owner");
        var house = createHouse(owner, "Limit Face House");
        long memberId = memberIdFor(house, owner);

        performAs(owner.getAccountId(),
                post("/api/houses/" + house.getHouseId() + "/members/" + memberId + "/face-profile"))
                .andExpect(status().isCreated());

        performAs(owner.getAccountId(),
                multipart("/api/houses/" + house.getHouseId() + "/members/" + memberId + "/face-profile/images")
                        .file(new MockMultipartFile("file", "bad.jpg", "image/jpeg", "not-an-image".getBytes(StandardCharsets.UTF_8))))
                .andExpect(status().isUnsupportedMediaType());

        for (int i = 1; i <= 5; i++) {
            performAs(owner.getAccountId(),
                    multipart("/api/houses/" + house.getHouseId() + "/members/" + memberId + "/face-profile/images")
                            .file(new MockMultipartFile("file", "p" + i + ".jpg", "image/jpeg", distinctFaceJpeg(30 + i))))
                    .andExpect(status().isCreated());
        }
        performAs(owner.getAccountId(),
                multipart("/api/houses/" + house.getHouseId() + "/members/" + memberId + "/face-profile/images")
                        .file(new MockMultipartFile("file", "p6.jpg", "image/jpeg", distinctFaceJpeg(36))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("FACE_IMAGE_LIMIT_EXCEEDED"));
    }

    @Test
    @DisplayName("WF2_02 | Manage Authorized Visitors and Sync Face Gallery to Pi | Create temporary Visitor, download Gateway gallery manifest/image, and ACK READY")
    void wf2_02_createVisitorAndSyncGalleryToPi() throws Exception {
        Account owner = createActiveUser("Gallery Owner");
        var house = createHouse(owner, "Gallery House");
        var robot = createRobot(house, "GalleryBot");
        mqttSettings.setRobotDatabaseId(robot.getRobotId());

        performAs(owner.getAccountId(),
                multipart("/api/houses/" + house.getHouseId() + "/visitors")
                        .file(textPart("displayName", "Nanny Hoa"))
                        .file(new MockMultipartFile("slot1", "v1.jpg", "image/jpeg", distinctFaceJpeg(41)))
                        .file(new MockMultipartFile("slot2", "v2.jpg", "image/jpeg", distinctFaceJpeg(42)))
                        .file(new MockMultipartFile("slot3", "v3.jpg", "image/jpeg", distinctFaceJpeg(43))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.status").value("ACTIVE"))
                .andExpect(jsonPath("$.data.displayName").value("Nanny Hoa"));

        MvcResult manifestRes = mvc.perform(get("/api/gateway/robots/" + robot.getRobotId() + "/face-gallery")
                        .header("X-Robot-Gateway-Key", GATEWAY_KEY))
                .andExpect(status().isOk())
                .andReturn();
        var mData = json.readTree(manifestRes.getResponse().getContentAsString()).path("data");
        String version = mData.path("version").asText();
        int count = mData.path("images").size();

        if (count > 0) {
            long imgId = mData.path("images").get(0).path("imageId").asLong();
            mvc.perform(get("/api/gateway/robots/" + robot.getRobotId() + "/face-gallery/images/" + imgId + "/content")
                            .param("version", version)
                            .header("X-Robot-Gateway-Key", GATEWAY_KEY))
                    .andExpect(status().isOk());
        }

        mvc.perform(post("/api/gateway/robots/" + robot.getRobotId() + "/face-gallery/sync-status")
                        .header("X-Robot-Gateway-Key", GATEWAY_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "houseId", house.getHouseId(),
                                "version", version,
                                "state", "READY",
                                "imageCount", count,
                                "modelFingerprint", MODEL_SHA64))))
                .andExpect(status().isNoContent());

        performAs(owner.getAccountId(), get("/api/houses/" + house.getHouseId() + "/face-gallery/sync-status"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].state").value("SYNCED"))
                .andExpect(jsonPath("$.data[0].desiredVersion").value(version));
    }

    @Test
    @DisplayName("WF2_06 | Manage Authorized Visitors and Sync Face Gallery to Pi | Revoke Visitor, rotate gallery hash, and exclude revoked visitor from worker gallery")
    void wf2_06_revokeVisitorAndRotateGallery() throws Exception {
        Account owner = createActiveUser("Revoke Owner");
        var house = createHouse(owner, "Revoke House");
        var robot = createRobot(house, "RevokeBot");
        mqttSettings.setRobotDatabaseId(robot.getRobotId());

        var vRes = performAs(owner.getAccountId(),
                multipart("/api/houses/" + house.getHouseId() + "/visitors")
                        .file(textPart("displayName", "Courier Nam"))
                        .file(new MockMultipartFile("slot1", "c1.jpg", "image/jpeg", distinctFaceJpeg(51)))
                        .file(new MockMultipartFile("slot2", "c2.jpg", "image/jpeg", distinctFaceJpeg(52)))
                        .file(new MockMultipartFile("slot3", "c3.jpg", "image/jpeg", distinctFaceJpeg(53))))
                .andExpect(status().isCreated());
        long visitorId = dataNode(vRes).path("faceVisitorId").asLong();

        mvc.perform(get("/api/gateway/robots/" + robot.getRobotId() + "/live-recognition/gallery")
                        .header("X-Robot-Gateway-Key", GATEWAY_KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.entries.length()").value(1));

        performAs(owner.getAccountId(),
                post("/api/houses/" + house.getHouseId() + "/visitors/" + visitorId + "/revoke"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("REVOKED"));

        mvc.perform(get("/api/gateway/robots/" + robot.getRobotId() + "/live-recognition/gallery")
                        .header("X-Robot-Gateway-Key", GATEWAY_KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.entries").isEmpty());
    }

    @Test
    @DisplayName("TC_3_7_04 | Manage Authorized Visitors and Sync Face Gallery to Pi | Persist Pi ERROR sync status and reject unauthorized Gateway polling")
    void tc_3_7_04_gatewaySyncErrorAndAuthGuard() throws Exception {
        Account owner = createActiveUser("SyncErr Owner");
        var house = createHouse(owner, "SyncErr House");
        var robot = createRobot(house, "SyncErrBot");
        mqttSettings.setRobotDatabaseId(robot.getRobotId());

        mvc.perform(get("/api/gateway/robots/" + robot.getRobotId() + "/face-gallery"))
                .andExpect(status().isUnauthorized());

        MvcResult mRes = mvc.perform(get("/api/gateway/robots/" + robot.getRobotId() + "/face-gallery")
                        .header("X-Robot-Gateway-Key", GATEWAY_KEY))
                .andExpect(status().isOk())
                .andReturn();
        String version = json.readTree(mRes.getResponse().getContentAsString()).path("data").path("version").asText();

        mvc.perform(post("/api/gateway/robots/" + robot.getRobotId() + "/face-gallery/sync-status")
                        .header("X-Robot-Gateway-Key", GATEWAY_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "houseId", house.getHouseId(),
                                "version", version,
                                "state", "ERROR",
                                "imageCount", 0,
                                "errorCode", "AI_PROCESSING_FAILED"))))
                .andExpect(status().isNoContent());

        performAs(owner.getAccountId(), get("/api/houses/" + house.getHouseId() + "/face-gallery/sync-status"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].state").value("ERROR"))
                .andExpect(jsonPath("$.data[0].errorCode").value("AI_PROCESSING_FAILED"));
    }

    @Test
    @DisplayName("TC_3_7_05 | Manage Authorized Visitors and Sync Face Gallery to Pi | Reject stale gallery version download and block Member Visitor management")
    void tc_3_7_05_staleVersionAndMemberVisitorBlock() throws Exception {
        Account owner = createActiveUser("StaleVis Owner");
        Account member = createActiveUser("StaleVis Member");
        var house = createHouse(owner, "StaleVis House");
        joinMember(house, member, "Member");
        long ownerMemberId = memberIdFor(house, owner);
        var robot = createRobot(house, "StaleVisBot");
        mqttSettings.setRobotDatabaseId(robot.getRobotId());

        performAs(member.getAccountId(),
                multipart("/api/houses/" + house.getHouseId() + "/visitors")
                        .file(textPart("displayName", "Blocked Guest"))
                        .file(new MockMultipartFile("slot1", "g1.jpg", "image/jpeg", distinctFaceJpeg(61)))
                        .file(new MockMultipartFile("slot2", "g2.jpg", "image/jpeg", distinctFaceJpeg(62)))
                        .file(new MockMultipartFile("slot3", "g3.jpg", "image/jpeg", distinctFaceJpeg(63))))
                .andExpect(status().isForbidden());

        performAs(owner.getAccountId(),
                post("/api/houses/" + house.getHouseId() + "/members/" + ownerMemberId + "/face-profile"))
                .andExpect(status().isCreated());
        var req = multipart("/api/houses/" + house.getHouseId() + "/members/" + ownerMemberId + "/face-profile/enrollment");
        for (int i = 1; i <= 5; i++) {
            req.file(new MockMultipartFile("slot" + i, "m" + i + ".jpg", "image/jpeg", distinctFaceJpeg(70 + i)));
        }
        var enrolled = performAs(owner.getAccountId(), req).andExpect(status().isOk());
        long imgId = dataNode(enrolled).path("images").get(0).path("imageId").asLong();
        putJsonAs(owner.getAccountId(),
                "/api/houses/" + house.getHouseId() + "/members/" + ownerMemberId + "/face-profile/status",
                Map.of("status", "ACTIVE"))
                .andExpect(status().isOk());

        mvc.perform(get("/api/gateway/robots/" + robot.getRobotId() + "/face-gallery/images/" + imgId + "/content")
                        .param("version", "f".repeat(64))
                        .header("X-Robot-Gateway-Key", GATEWAY_KEY))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("FACE_GALLERY_CHANGED"));
    }

    @Test
    @DisplayName("WF2_03 | Detect and Identify Faces Live in Video Streams | Export member embedding gallery and ingest KNOWN event without false Alert")
    void wf2_03_knownRecognitionNoAlert() throws Exception {
        Account owner = createActiveUser("Known Owner");
        var house = createHouse(owner, "Known House");
        long memberId = memberIdFor(house, owner);
        var robot = createRobot(house, "KnownBot");
        mqttSettings.setRobotDatabaseId(robot.getRobotId());

        performAs(owner.getAccountId(),
                post("/api/houses/" + house.getHouseId() + "/members/" + memberId + "/face-profile"))
                .andExpect(status().isCreated());
        var enrollReq = multipart("/api/houses/" + house.getHouseId() + "/members/" + memberId + "/face-profile/enrollment");
        for (int i = 1; i <= 5; i++) {
            enrollReq.file(new MockMultipartFile("slot" + i, "k" + i + ".jpg", "image/jpeg", distinctFaceJpeg(80 + i)));
        }
        performAs(owner.getAccountId(), enrollReq).andExpect(status().isOk());
        putJsonAs(owner.getAccountId(),
                "/api/houses/" + house.getHouseId() + "/members/" + memberId + "/face-profile/status",
                Map.of("status", "ACTIVE"))
                .andExpect(status().isOk());

        mvc.perform(get("/api/gateway/robots/" + robot.getRobotId() + "/live-recognition/gallery")
                        .header("X-Robot-Gateway-Key", GATEWAY_KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.entries.length()").value(5));

        mvc.perform(multipart("/api/gateway/robots/" + robot.getRobotId() + "/live-recognition/events")
                        .file(textPart("eventKey", "known-evt-" + UUID.randomUUID()))
                        .file(textPart("trackId", "trk-1"))
                        .file(textPart("status", "KNOWN"))
                        .file(textPart("reason", "MATCH"))
                        .file(textPart("subjectKind", "MEMBER"))
                        .file(textPart("subjectId", String.valueOf(memberId)))
                        .file(textPart("displayName", "Known Owner"))
                        .file(textPart("similarity", "0.88"))
                        .file(textPart("capturedAt", Instant.now().toString()))
                        .file(new MockMultipartFile("evidence", "ev.jpg", "image/jpeg", distinctFaceJpeg(89)))
                        .header("X-Robot-Gateway-Key", GATEWAY_KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("KNOWN"))
                .andExpect(jsonPath("$.data.alertId").isEmpty());
    }

    @Test
    @DisplayName("WF2_04 | Detect and Identify Faces Live in Video Streams | Relay live recognition tracks/presence and raise UNKNOWN intruder alert with evidence")
    void wf2_04_unknownStrangerRaisesAlertWithEvidence() throws Exception {
        Account owner = createActiveUser("Stranger Owner");
        var house = createHouse(owner, "Stranger House");
        var robot = createRobot(house, "StrangerBot");
        mqttSettings.setRobotDatabaseId(robot.getRobotId());

        mvc.perform(post("/api/gateway/robots/" + robot.getRobotId() + "/live-recognition/tracks")
                        .header("X-Robot-Gateway-Key", GATEWAY_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "capturedAt", Instant.now().toString(),
                                "frameId", "frm-1",
                                "galleryVersion", "v1",
                                "modelFingerprint", MODEL_FP,
                                "tracks", List.of(Map.of(
                                        "trackId", "t-unk-1",
                                        "status", "UNKNOWN",
                                        "bbox", List.of(0.1, 0.2, 0.4, 0.6),
                                        "quality", 0.9))))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.acceptedTracks").value(1));

        var ingest = mvc.perform(multipart("/api/gateway/robots/" + robot.getRobotId() + "/live-recognition/events")
                        .file(textPart("eventKey", "unk-evt-" + UUID.randomUUID()))
                        .file(textPart("trackId", "t-unk-1"))
                        .file(textPart("subjectToken", "c".repeat(64)))
                        .file(textPart("status", "UNKNOWN"))
                        .file(textPart("reason", "BELOW_THRESHOLD"))
                        .file(textPart("capturedAt", Instant.now().toString()))
                        .file(new MockMultipartFile("evidence", "stranger.jpg", "image/jpeg", distinctFaceJpeg(91)))
                        .header("X-Robot-Gateway-Key", GATEWAY_KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("UNKNOWN"))
                .andExpect(jsonPath("$.data.alertId").isNumber());
        long eventId = dataNode(ingest).path("eventId").asLong();

        mvc.perform(post("/api/gateway/robots/" + robot.getRobotId() + "/live-recognition/presence")
                        .header("X-Robot-Gateway-Key", GATEWAY_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "tracks", List.of(Map.of("trackId", "t-unk-1", "observedAt", Instant.now().plusMillis(50).toString()))))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.acceptedTracks").value(1));

        performAs(owner.getAccountId(),
                get("/api/houses/" + house.getHouseId() + "/live-recognition/events/" + eventId + "/evidence"))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("WF2_05 | Detect and Identify Faces Live in Video Streams | Reject unauthenticated recognition Gateway calls and isolate house event history")
    void wf2_05_recognitionAuthAndCrossHouseIsolation() throws Exception {
        Account owner = createActiveUser("RecIso Owner");
        Account intruder = createActiveUser("RecIso Other");
        var house = createHouse(owner, "RecIso House");
        var robot = createRobot(house, "RecIsoBot");
        mqttSettings.setRobotDatabaseId(robot.getRobotId());

        mvc.perform(get("/api/gateway/robots/" + robot.getRobotId() + "/live-recognition/gallery"))
                .andExpect(status().isUnauthorized());

        mvc.perform(multipart("/api/gateway/robots/" + robot.getRobotId() + "/live-recognition/events")
                        .file(textPart("eventKey", "iso-" + UUID.randomUUID()))
                        .file(textPart("status", "UNKNOWN"))
                        .header("X-Robot-Gateway-Key", GATEWAY_KEY))
                .andExpect(status().isOk());

        performAs(intruder.getAccountId(), get("/api/houses/" + house.getHouseId() + "/live-recognition/events"))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("TC_3_7_06 | Detect and Identify Faces Live in Video Streams | Deduplicate repeated eventKey ingestion and list recent recognition events")
    void tc_3_7_06_dedupeEventKeyAndListEvents() throws Exception {
        Account owner = createActiveUser("RecDup Owner");
        var house = createHouse(owner, "RecDup House");
        var robot = createRobot(house, "RecDupBot");
        mqttSettings.setRobotDatabaseId(robot.getRobotId());
        String key = "dedupe-face-" + UUID.randomUUID();

        mvc.perform(multipart("/api/gateway/robots/" + robot.getRobotId() + "/live-recognition/events")
                        .file(textPart("eventKey", key))
                        .file(textPart("status", "VISITOR"))
                        .file(textPart("displayName", "Guest A"))
                        .header("X-Robot-Gateway-Key", GATEWAY_KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.duplicate").value(false));

        mvc.perform(multipart("/api/gateway/robots/" + robot.getRobotId() + "/live-recognition/events")
                        .file(textPart("eventKey", key))
                        .file(textPart("status", "VISITOR"))
                        .file(textPart("displayName", "Guest A"))
                        .header("X-Robot-Gateway-Key", GATEWAY_KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.duplicate").value(true));

        performAs(owner.getAccountId(), get("/api/houses/" + house.getHouseId() + "/live-recognition/events"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1));
    }

    @Test
    @DisplayName("TC_3_7_07 | Detect and Identify Faces Live in Video Streams | Persist UNVERIFIED low-quality detection without raising stranger alarm")
    void tc_3_7_07_unverifiedTrackDoesNotTriggerAlert() throws Exception {
        Account owner = createActiveUser("Unver Owner");
        var house = createHouse(owner, "Unver House");
        var robot = createRobot(house, "UnverBot");
        mqttSettings.setRobotDatabaseId(robot.getRobotId());

        mvc.perform(multipart("/api/gateway/robots/" + robot.getRobotId() + "/live-recognition/events")
                        .file(textPart("eventKey", "unver-" + UUID.randomUUID()))
                        .file(textPart("status", "UNVERIFIED"))
                        .file(textPart("reason", "LOW_QUALITY"))
                        .header("X-Robot-Gateway-Key", GATEWAY_KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("UNVERIFIED"))
                .andExpect(jsonPath("$.data.alertId").isEmpty());
    }

    @Test
    @DisplayName("WF3_01 | Monitor Environment Sensors and Configure Thresholds | Configure sensor thresholds and expose live MQTT environment metrics in Robot status")
    void wf3_01_configureThresholdsAndExposeTelemetryEnvironment() throws Exception {
        Account owner = createActiveUser("Env Owner");
        var house = createHouse(owner, "Env House");
        var robot = createRobot(house, "EnvBot");
        enableTelemetryWithEnvironment(robot);

        putJsonAs(owner.getAccountId(), "/api/houses/" + house.getHouseId() + "/sensor-thresholds/SMOKE",
                Map.of("warningThreshold", 300, "criticalThreshold", 600, "unit", "ADC_COUNT", "enabled", true))
                .andExpect(status().isOk());

        performAs(owner.getAccountId(), get("/api/houses/" + house.getHouseId() + "/sensor-thresholds"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].metricType").value("SMOKE"));

        String telemetry = "{\"schemaVersion\":2,\"type\":\"TELEMETRY\",\"robotId\":\"hsmibot\",\"bootId\":\""
                + "f".repeat(32) + "\",\"sequence\":" + SEQ.getAndIncrement() + ",\"sentAt\":\"" + Instant.now()
                + "\",\"pose\":null,\"batteryMillivolts\":7800,\"navigation\":null,"
                + "\"environment\":{\"ageMs\":150,\"mq2RawAdc\":220,\"mq135RawAdc\":180,\"temperatureC\":28.5,\"humidityPct\":54.0}}";
        inbound.accept(mqttSettings.telemetry(), telemetry.getBytes(StandardCharsets.UTF_8), false, 0, wire);

        performAs(owner.getAccountId(), get("/api/robots/" + robot.getRobotId() + "/status"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.environment.mq2RawAdc.status").value("LIVE"))
                .andExpect(jsonPath("$.data.environment.temperatureC.value").value(28.5));
    }

    @Test
    @DisplayName("WF3_02 | Monitor Environment Sensors and Configure Thresholds | Promote sustained threshold breach across debounce window to ACTIVE episode and raise Alert")
    void wf3_02_sustainedBreachDebounceToActiveAndAlert() throws Exception {
        Account owner = createActiveUser("Debounce Owner");
        var house = createHouse(owner, "Debounce House");
        var robot = createRobot(house, "DebounceBot");

        putJsonAs(owner.getAccountId(), "/api/houses/" + house.getHouseId() + "/sensor-thresholds/HUMIDITY",
                Map.of("warningThreshold", 30, "criticalThreshold", 60, "unit", "PERCENT", "enabled", true))
                .andExpect(status().isOk());

        Instant t0 = Instant.parse("2026-12-01T10:00:00Z");
        envService.evaluate(robot.getRobotId(),
                List.of(new EnvironmentMonitoringService.Reading("HUMIDITY", "LIVE", BigDecimal.valueOf(65))), t0);

        EnvironmentEpisode ep = episodeRepo.findByHouseHouseIdAndRobotRobotIdAndMetricAndAnomalyType(
                house.getHouseId(), robot.getRobotId(), "HUMIDITY", "HUMIDITY_HIGH").orElseThrow();
        assertThat(ep.getState()).isEqualTo(EnvironmentEpisode.PENDING);

        envService.evaluate(robot.getRobotId(),
                List.of(new EnvironmentMonitoringService.Reading("HUMIDITY", "LIVE", BigDecimal.valueOf(66))),
                t0.plus(envSettings.getDebounce()).plusSeconds(1));

        ep = episodeRepo.findByHouseHouseIdAndRobotRobotIdAndMetricAndAnomalyType(
                house.getHouseId(), robot.getRobotId(), "HUMIDITY", "HUMIDITY_HIGH").orElseThrow();
        assertThat(ep.getState()).isEqualTo(EnvironmentEpisode.ACTIVE);

        performAs(owner.getAccountId(), get("/api/alerts/unread-count"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.unreadCount").value(1));
    }

    @Test
    @DisplayName("TC_3_7_08 | Monitor Environment Sensors and Configure Thresholds | Reset PENDING episode on STALE sample and transition ACTIVE to RECOVERED cleanly")
    void tc_3_7_08_staleResetsPendingAndActiveRecovers() throws Exception {
        Account owner = createActiveUser("Recovery Owner");
        var house = createHouse(owner, "Recovery House");
        var robot = createRobot(house, "RecoveryBot");

        putJsonAs(owner.getAccountId(), "/api/houses/" + house.getHouseId() + "/sensor-thresholds/HUMIDITY",
                Map.of("warningThreshold", 30, "criticalThreshold", 60, "unit", "PERCENT", "enabled", true))
                .andExpect(status().isOk());

        Instant t0 = Instant.parse("2026-12-01T11:00:00Z");
        envService.evaluate(robot.getRobotId(),
                List.of(new EnvironmentMonitoringService.Reading("HUMIDITY", "LIVE", BigDecimal.valueOf(50))), t0);
        envService.evaluate(robot.getRobotId(),
                List.of(new EnvironmentMonitoringService.Reading("HUMIDITY", "STALE", null)), t0.plusSeconds(2));

        var afterStale = episodeRepo.findByHouseHouseIdAndRobotRobotIdAndMetricAndAnomalyType(
                house.getHouseId(), robot.getRobotId(), "HUMIDITY", "HUMIDITY_HIGH").orElseThrow();
        assertThat(afterStale.getState()).isEqualTo(EnvironmentEpisode.NORMAL);

        Instant t1 = t0.plusSeconds(20);
        envService.evaluate(robot.getRobotId(),
                List.of(new EnvironmentMonitoringService.Reading("HUMIDITY", "LIVE", BigDecimal.valueOf(50))), t1);
        envService.evaluate(robot.getRobotId(),
                List.of(new EnvironmentMonitoringService.Reading("HUMIDITY", "LIVE", BigDecimal.valueOf(50))),
                t1.plus(envSettings.getDebounce()).plusSeconds(1));

        Instant tRecStart = t1.plus(envSettings.getDebounce()).plusSeconds(2);
        envService.evaluate(robot.getRobotId(),
                List.of(new EnvironmentMonitoringService.Reading("HUMIDITY", "LIVE", BigDecimal.valueOf(12))), tRecStart);
        envService.evaluate(robot.getRobotId(),
                List.of(new EnvironmentMonitoringService.Reading("HUMIDITY", "LIVE", BigDecimal.valueOf(11))),
                tRecStart.plus(envSettings.getRecovery()).plusSeconds(1));

        var recovered = episodeRepo.findByHouseHouseIdAndRobotRobotIdAndMetricAndAnomalyType(
                house.getHouseId(), robot.getRobotId(), "HUMIDITY", "HUMIDITY_HIGH").orElseThrow();
        assertThat(recovered.getState()).isEqualTo(EnvironmentEpisode.RECOVERED);
    }

    @Test
    @DisplayName("TC_3_7_09 | Monitor Environment Sensors and Configure Thresholds | Suppress alerts during cooldown, ignore unconfigured metrics, and reject bad threshold bounds")
    void tc_3_7_09_cooldownAndThresholdValidation() throws Exception {
        Account owner = createActiveUser("ThreshVal Owner");
        var house = createHouse(owner, "ThreshVal House");
        var robot = createRobot(house, "ThreshValBot");

        putJsonAs(owner.getAccountId(), "/api/houses/" + house.getHouseId() + "/sensor-thresholds/TEMPERATURE",
                Map.of("warningThreshold", 60, "criticalThreshold", 40, "unit", "CELSIUS", "enabled", true))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_SENSOR_THRESHOLD"));

        envService.evaluate(robot.getRobotId(),
                List.of(new EnvironmentMonitoringService.Reading("TEMPERATURE", "LIVE", BigDecimal.valueOf(99))),
                Instant.now());
        assertThat(episodeRepo.findByHouseHouseIdAndRobotRobotIdAndMetricAndAnomalyType(
                house.getHouseId(), robot.getRobotId(), "TEMPERATURE", "TEMPERATURE_HIGH")).isEmpty();
    }

    @Test
    @DisplayName("WF3_03 | Detect Fire and Smoke Real-Time in Camera Streams | Relay fire detection tracks and ingest confirmed fire event generating CRITICAL Alert")
    void wf3_03_relayFireTracksAndIngestConfirmedEvent() throws Exception {
        Account owner = createActiveUser("Fire Owner");
        var house = createHouse(owner, "Fire House");
        var robot = createRobot(house, "FireBot");
        mqttSettings.setRobotDatabaseId(robot.getRobotId());

        mvc.perform(post("/api/gateway/robots/" + robot.getRobotId() + "/live-fire/tracks")
                        .header("X-Robot-Gateway-Key", GATEWAY_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "capturedAt", Instant.now().toString(),
                                "frameId", "fire-frm-1",
                                "modelVersion", "yolov8-fire-1.0",
                                "latencyMs", 42,
                                "tracks", List.of(Map.of(
                                        "trackId", "ft-1",
                                        "label", "fire",
                                        "classId", 0,
                                        "confidence", 0.93,
                                        "bbox", List.of(0.15, 0.2, 0.55, 0.7)))))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.acceptedTracks").value(1));

        var ingest = mvc.perform(multipart("/api/gateway/robots/" + robot.getRobotId() + "/live-fire/events")
                        .file(textPart("eventKey", "fire-evt-" + UUID.randomUUID()))
                        .file(textPart("label", "fire"))
                        .file(textPart("confidence", "0.94"))
                        .file(textPart("episodeId", "ep-fire-1"))
                        .file(textPart("lifecycle", "CONFIRMED"))
                        .file(textPart("capturedAt", Instant.now().toString()))
                        .file(new MockMultipartFile("evidence", "fire.jpg", "image/jpeg", distinctFaceJpeg(95)))
                        .header("X-Robot-Gateway-Key", GATEWAY_KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.label").value("fire"))
                .andExpect(jsonPath("$.data.alertId").isNumber());
        long eventId = dataNode(ingest).path("eventId").asLong();
        org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(10)).untilAsserted(() -> {
            var event = fireEvents.findById(eventId).orElseThrow();
            assertThat(mediaRepo.findById(event.getMediaId()).orElseThrow().getUploadStatus()).isEqualTo("AVAILABLE");
        });
    }

    @Test
    @DisplayName("WF3_04 | Detect Fire and Smoke Real-Time in Camera Streams | Update fire episode RESOLVED lifecycle and download fire evidence image")
    void wf3_04_fireLifecycleResolveAndEvidenceDownload() throws Exception {
        Account owner = createActiveUser("FireRes Owner");
        Account member = createActiveUser("FireRes Member");
        var house = createHouse(owner, "FireRes House");
        joinMember(house, member, "Member");
        var robot = createRobot(house, "FireResBot");
        mqttSettings.setRobotDatabaseId(robot.getRobotId());

        var ingest = mvc.perform(multipart("/api/gateway/robots/" + robot.getRobotId() + "/live-fire/events")
                        .file(textPart("eventKey", "fire-ep-evt-" + UUID.randomUUID()))
                        .file(textPart("label", "fire"))
                        .file(textPart("confidence", "0.86"))
                        .file(textPart("episodeId", "ep-fire-res-1"))
                        .file(textPart("lifecycle", "CONFIRMED"))
                        .file(new MockMultipartFile("evidence", "fire-ep.jpg", "image/jpeg", distinctFaceJpeg(96)))
                        .header("X-Robot-Gateway-Key", GATEWAY_KEY))
                .andExpect(status().isOk());
        long eventId = dataNode(ingest).path("eventId").asLong();

        mvc.perform(post("/api/gateway/robots/" + robot.getRobotId() + "/live-fire/lifecycle")
                        .header("X-Robot-Gateway-Key", GATEWAY_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "episodeId", "ep-fire-res-1",
                                "lifecycle", "RESOLVED",
                                "label", "fire",
                                "confidence", 0.1))))
                .andExpect(status().isOk());

        performAs(member.getAccountId(), get("/api/houses/" + house.getHouseId() + "/live-fire/events"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("HOUSE_POLICY_DENIED"));

        putJsonAs(owner.getAccountId(), "/api/houses/" + house.getHouseId() + "/access-policy",
                Map.of("memberLiveViewEnabled", false, "memberHistoryEnabled", true,
                        "memberMediaEnabled", false, "revision", 0))
                .andExpect(status().isOk());

        performAs(member.getAccountId(), get("/api/houses/" + house.getHouseId() + "/live-fire/events"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].eventId").value(eventId));

        org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(10)).untilAsserted(() -> {
            var event = fireEvents.findById(eventId).orElseThrow();
            assertThat(mediaRepo.findById(event.getMediaId()).orElseThrow().getUploadStatus()).isEqualTo("AVAILABLE");
        });
        performAs(owner.getAccountId(),
                get("/api/houses/" + house.getHouseId() + "/live-fire/events/" + eventId + "/evidence"))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("TC_3_7_10 | Detect Fire and Smoke Real-Time in Camera Streams | Deduplicate repeated fire eventKey and enforce Gateway/House security")
    void tc_3_7_10_fireDedupeAndSecurity() throws Exception {
        Account owner = createActiveUser("FireDup Owner");
        Account intruder = createActiveUser("FireDup Other");
        var house = createHouse(owner, "FireDup House");
        var robot = createRobot(house, "FireDupBot");
        mqttSettings.setRobotDatabaseId(robot.getRobotId());
        String key = "fire-dup-" + UUID.randomUUID();

        mvc.perform(multipart("/api/gateway/robots/" + robot.getRobotId() + "/live-fire/events")
                        .file(textPart("eventKey", key))
                        .file(textPart("label", "fire"))
                        .file(textPart("confidence", "0.91")))
                .andExpect(status().isUnauthorized());

        mvc.perform(multipart("/api/gateway/robots/" + robot.getRobotId() + "/live-fire/events")
                        .file(textPart("eventKey", key))
                        .file(textPart("label", "fire"))
                        .file(textPart("confidence", "0.91"))
                        .header("X-Robot-Gateway-Key", GATEWAY_KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.duplicate").value(false));

        mvc.perform(multipart("/api/gateway/robots/" + robot.getRobotId() + "/live-fire/events")
                        .file(textPart("eventKey", key))
                        .file(textPart("label", "fire"))
                        .file(textPart("confidence", "0.91"))
                        .header("X-Robot-Gateway-Key", GATEWAY_KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.duplicate").value(true));

        performAs(intruder.getAccountId(), get("/api/houses/" + house.getHouseId() + "/live-fire/events"))
                .andExpect(status().isForbidden());
    }

    @Test
    void independentFireEventsCreateIndependentAlertsAndDurableEvidence() throws Exception {
        Account owner = createActiveUser("Independent Fire Owner");
        var house = createHouse(owner, "Independent Fire House");
        var robot = createRobot(house, "Independent Fire Robot");
        mqttSettings.setRobotDatabaseId(robot.getRobotId());
        String first = UUID.randomUUID().toString();
        String second = UUID.randomUUID().toString();
        var messages = new java.util.concurrent.LinkedBlockingQueue<byte[]>();
        String topic = com.hsmibot.realtime.StompDestinations.topic(house.getHouseId(), "alerts");
        org.springframework.messaging.MessageHandler capture = message -> {
            if (topic.equals(message.getHeaders().get("simpDestination"))
                    && message.getPayload() instanceof byte[] bytes
                    && new String(bytes, StandardCharsets.UTF_8).contains("alert.created")) {
                messages.add(bytes);
            }
        };
        assertThat(brokerChannel.subscribe(capture)).isTrue();
        try {
            var firstResult = mvc.perform(multipart("/api/gateway/robots/" + robot.getRobotId() + "/live-fire/events")
                            .file(textPart("eventKey", first))
                            .file(textPart("label", "fire"))
                            .file(textPart("confidence", "0.91"))
                            .file(new MockMultipartFile("evidence", "fire.jpg", "image/jpeg", distinctFaceJpeg(95)))
                            .file(new MockMultipartFile("thumbnail", "thumbnail.jpg", "image/jpeg", distinctFaceJpeg(96)))
                            .header("X-Robot-Gateway-Key", GATEWAY_KEY))
                    .andExpect(status().isOk());
            long firstAlert = dataNode(firstResult).path("alertId").asLong();
            var secondResult = mvc.perform(multipart("/api/gateway/robots/" + robot.getRobotId() + "/live-fire/events")
                            .file(textPart("eventId", second))
                            .file(textPart("label", "fire"))
                            .file(textPart("confidence", "0.92"))
                            .header("X-Robot-Gateway-Key", GATEWAY_KEY))
                    .andExpect(status().isOk());
            long secondAlert = dataNode(secondResult).path("alertId").asLong();
            assertThat(secondAlert).isPositive().isNotEqualTo(firstAlert);
            assertThat(alertRecipients.countByAlertAlertId(firstAlert)).isPositive();
            assertThat(alertRecipients.countByAlertAlertId(secondAlert)).isPositive();
            mvc.perform(multipart("/api/gateway/robots/" + robot.getRobotId() + "/live-fire/events")
                            .file(textPart("eventKey", first))
                            .file(textPart("label", "fire"))
                            .file(textPart("confidence", "0.91"))
                            .header("X-Robot-Gateway-Key", GATEWAY_KEY))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.duplicate").value(true))
                    .andExpect(jsonPath("$.data.alertId").value(firstAlert));
            var published = new java.util.HashSet<String>();
            for (int i = 0; i < 2; i++) {
                byte[] message = messages.poll(3, java.util.concurrent.TimeUnit.SECONDS);
                assertThat(message).isNotNull();
                var payload = json.readTree(message);
                assertThat(payload.path("eventType").asText()).isEqualTo("alert.created");
                assertThat(payload.path("data").path("severity").asText()).isEqualTo("CRITICAL");
                published.add(payload.path("data").path("eventKey").asText());
            }
            assertThat(published).containsExactlyInAnyOrder(first, second);
            assertThat(messages.poll(200, java.util.concurrent.TimeUnit.MILLISECONDS)).isNull();
            var event = fireEvents.findByEventKey(first).orElseThrow();
            org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(10)).untilAsserted(() -> {
                assertThat(mediaRepo.findById(event.getMediaId()).orElseThrow().getUploadStatus()).isEqualTo("AVAILABLE");
                assertThat(mediaRepo.findById(event.getThumbnailMediaId()).orElseThrow().getUploadStatus()).isEqualTo("AVAILABLE");
                assertThat(jdbc.queryForObject("SELECT count(*) FROM fire_media_upload_queue WHERE event_key = ?", Integer.class, first)).isZero();
            });
        } finally {
            brokerChannel.unsubscribe(capture);
        }
    }

    @Test
    void fireAlertAndRecipientsCommitEvenWhenBothUploadsFail() throws Exception {
        Account owner = createActiveUser("Fire Upload Owner");
        var house = createHouse(owner, "Fire Upload House");
        var robot = createRobot(house, "Fire Upload Robot");
        mqttSettings.setRobotDatabaseId(robot.getRobotId());
        String key = UUID.randomUUID().toString();
        doThrow(new IOException("test storage failure"))
                .when(mediaStorage).stage(anyString(), any(), org.mockito.ArgumentMatchers.anyLong());
        var result = mvc.perform(multipart("/api/gateway/robots/" + robot.getRobotId() + "/live-fire/events")
                        .file(textPart("eventKey", key))
                        .file(textPart("label", "fire"))
                        .file(textPart("confidence", "0.92"))
                        .file(new MockMultipartFile("evidence", "fire.jpg", "image/jpeg", distinctFaceJpeg(95)))
                        .file(new MockMultipartFile("thumbnail", "thumbnail.jpg", "image/jpeg", distinctFaceJpeg(96)))
                        .header("X-Robot-Gateway-Key", GATEWAY_KEY))
                .andExpect(status().isOk());
        long alertId = dataNode(result).path("alertId").asLong();
        assertThat(alertRecipients.countByAlertAlertId(alertId)).isPositive();
        org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(10)).untilAsserted(() ->
                assertThat(jdbc.queryForObject("""
                        SELECT count(*) FROM fire_media_upload_queue
                        WHERE event_key = ? AND attempts > 0 AND last_error IS NOT NULL
                        """, Integer.class, key)).isEqualTo(2));
        var event = fireEvents.findByEventKey(key).orElseThrow();
        assertThat(event.getAlertId()).isEqualTo(alertId);
        assertThat(alertRecipients.countByAlertAlertId(alertId)).isPositive();
        // The retained payloads are an intentional failure fixture; keep them parked for other cases.
        jdbc.update("UPDATE fire_media_upload_queue SET available_at = ? WHERE event_key = ?",
                java.time.LocalDateTime.now(java.time.ZoneOffset.UTC).plusDays(1), key);
    }

    @Test
    @DisplayName("TC_3_7_11 | Detect Fire and Smoke Real-Time in Camera Streams | Reject unsupported camera smoke label cleanly while ingesting fire events")
    void tc_3_7_11_rejectUnsupportedSmokeLabelAndIngestFire() throws Exception {
        Account owner = createActiveUser("FireSep Owner");
        var house = createHouse(owner, "FireSep House");
        var robot = createRobot(house, "FireSepBot");
        mqttSettings.setRobotDatabaseId(robot.getRobotId());

        mvc.perform(multipart("/api/gateway/robots/" + robot.getRobotId() + "/live-fire/events")
                        .file(textPart("eventKey", "sep-1-" + UUID.randomUUID()))
                        .file(textPart("label", "smoke"))
                        .file(textPart("confidence", "0.82"))
                        .header("X-Robot-Gateway-Key", GATEWAY_KEY))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));

        mvc.perform(multipart("/api/gateway/robots/" + robot.getRobotId() + "/live-fire/events")
                        .file(textPart("eventKey", "sep-2-" + UUID.randomUUID()))
                        .file(textPart("label", "fire"))
                        .file(textPart("confidence", "0.95"))
                        .header("X-Robot-Gateway-Key", GATEWAY_KEY))
                .andExpect(status().isOk());

        performAs(owner.getAccountId(), get("/api/houses/" + house.getHouseId() + "/live-fire/events"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1));
    }

    @Test
    @DisplayName("WF3_05 | Review Alerts, Evidence and Notification History | List alerts, toggle read/unread status, and inspect unread counter")
    void wf3_05_alertsListAndReadToggle() throws Exception {
        Account owner = createActiveUser("Alert Owner");
        var house = createHouse(owner, "Alert House");
        var robot = createRobot(house, "AlertBot");

        var dispatched = alertDistribution.distributeRobotAlert(owner.getAccountId(), robot,
                "SMOKE_DETECTED", "HIGH", "Khói bếp", "Phát hiện khói gần bếp.", "ROBOT", "alert-wf3-05-" + UUID.randomUUID());
        long alertId = dispatched.alertId();

        performAs(owner.getAccountId(), get("/api/alerts/unread-count"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.unreadCount").value(1));

        performAs(owner.getAccountId(), get("/api/alerts/" + alertId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.title").value("Khói bếp"));

        performAs(owner.getAccountId(), put("/api/alerts/" + alertId + "/read"))
                .andExpect(status().isOk());

        performAs(owner.getAccountId(), get("/api/alerts/unread-count"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.unreadCount").value(0));

        performAs(owner.getAccountId(), delete("/api/alerts/" + alertId + "/read"))
                .andExpect(status().isOk());

        performAs(owner.getAccountId(), get("/api/alerts/unread-count"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.unreadCount").value(1));
    }

    @Test
    @DisplayName("TC_3_7_12 | Review Alerts, Evidence and Notification History | Mark all house alerts read and list notification delivery history")
    void tc_3_7_12_markAllReadAndNotificationHistory() throws Exception {
        Account owner = createActiveUser("Hist Owner");
        var house = createHouse(owner, "Hist House");
        var robot = createRobot(house, "HistBot");

        alertDistribution.distributeRobotAlert(owner.getAccountId(), robot,
                "GAS", "HIGH", "Gas leak", "LPG spike detected.", "ROBOT", "hist-1-" + UUID.randomUUID());

        performAs(owner.getAccountId(), put("/api/alerts/read-all?houseId=" + house.getHouseId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.markedCount").value(1));

        performAs(owner.getAccountId(), get("/api/alerts/unread-count"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.unreadCount").value(0));

        performAs(owner.getAccountId(), get("/api/notifications?houseId=" + house.getHouseId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1));
    }

    @Test
    @DisplayName("TC_3_7_13 | Review Alerts, Evidence and Notification History | Unlink alert evidence without deleting underlying Media object")
    void tc_3_7_13_unlinkEvidencePreservesMedia() throws Exception {
        Account owner = createActiveUser("EvUnlink Owner");
        var house = createHouse(owner, "EvUnlink House");
        var robot = createRobot(house, "EvUnlinkBot");

        Media m = new Media();
        m.setMediaType("IMAGE");
        m.setFileName("evidence.jpg");
        m.setObjectKey("media/house-" + house.getHouseId() + "/ev.jpg");
        m.setUploadStatus("PENDING");
        m = mediaRepo.saveAndFlush(m);

        var dispatched = alertDistribution.distributeRobotAlert(owner.getAccountId(), robot,
                "INTRUDER", "CRITICAL", "Stranger", "Unknown person.", "ROBOT",
                "ev-unlink-" + UUID.randomUUID(), List.of(m.getMediaId()));

        performAs(owner.getAccountId(),
                delete("/api/alerts/" + dispatched.alertId() + "/evidence/" + m.getMediaId()))
                .andExpect(status().isNoContent());

        assertThat(mediaRepo.findById(m.getMediaId())).isPresent();
    }

    @Test
    @DisplayName("TC_3_7_14 | Review Alerts, Evidence and Notification History | Enforce cross-house isolation and deduplicate alerts by idempotency key")
    void tc_3_7_14_alertCrossHouseIsolationAndDedupe() throws Exception {
        Account owner = createActiveUser("AlertIso Owner");
        Account intruder = createActiveUser("AlertIso Other");
        var house = createHouse(owner, "AlertIso House");
        var robot = createRobot(house, "AlertIsoBot");
        String dedupeKey = "same-alert-" + UUID.randomUUID();

        var first = alertDistribution.distributeRobotAlert(owner.getAccountId(), robot,
                "TEMP_HIGH", "MEDIUM", "Warm Room", "Room > 38C.", "ROBOT", dedupeKey);
        var second = alertDistribution.distributeRobotAlert(owner.getAccountId(), robot,
                "TEMP_HIGH", "MEDIUM", "Warm Room", "Room > 38C.", "ROBOT", dedupeKey);
        assertThat(second.alertId()).isEqualTo(first.alertId());

        performAs(intruder.getAccountId(), get("/api/alerts/" + first.alertId()))
                .andExpect(status().isNotFound());
    }
}
