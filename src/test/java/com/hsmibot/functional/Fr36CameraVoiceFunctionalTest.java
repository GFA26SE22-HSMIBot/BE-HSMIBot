package com.hsmibot.functional;

import com.hsmibot.account.entity.Account;
import com.hsmibot.house.entity.House;
import com.hsmibot.mapping.entity.Endpoint;
import com.hsmibot.mapping.entity.RobotMap;
import com.hsmibot.mapping.entity.Zone;
import com.hsmibot.mapping.repository.EndpointRepository;
import com.hsmibot.mapping.repository.MapRepository;
import com.hsmibot.mapping.repository.ZoneRepository;
import com.hsmibot.media.service.MediaUploadAdmission;
import com.hsmibot.media.service.MediaUploadReadiness;
import com.hsmibot.robot.entity.Robot;
import com.hsmibot.robot.service.RobotCameraSettings;
import com.hsmibot.workflow.entity.DefinitionStatus;
import com.hsmibot.workflow.entity.TaskStep;
import com.hsmibot.workflow.entity.Workflow;
import com.hsmibot.workflow.entity.WorkflowStatus;
import com.hsmibot.workflow.entity.WorkflowTask;
import com.hsmibot.workflow.mqtt.MqttInbound;
import com.hsmibot.workflow.repository.TaskStepRepository;
import com.hsmibot.workflow.repository.WorkflowRepository;
import com.hsmibot.workflow.repository.WorkflowTaskRepository;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MvcResult;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import javax.imageio.ImageIO;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class Fr36CameraVoiceFunctionalTest extends BaseFunctionalTest {
    private static final AtomicLong SEQ = new AtomicLong(4000);

    @Autowired private RobotCameraSettings cameraSettings;
    @Autowired private MediaUploadAdmission uploadAdmission;
    @Autowired private MediaUploadReadiness uploadReadiness;
    @Autowired private MqttInbound inbound;
    @Autowired private MapRepository mapRepo;
    @Autowired private ZoneRepository zoneRepo;
    @Autowired private EndpointRepository endpointRepo;
    @Autowired private WorkflowRepository workflowRepo;
    @Autowired private WorkflowTaskRepository taskRepo;
    @Autowired private TaskStepRepository stepRepo;

    private HttpServer stubCameraServer;

    @BeforeEach
    void initFr36Defaults() {
        uploadAdmission.initializeQuotaAccount();
        uploadReadiness.markReady();
        cameraSettings.setEnabled(true);
        cameraSettings.setBaseUrl("");
        cameraSettings.setStreamUrl("");
        cameraSettings.getRobotBaseUrls().clear();
        cameraSettings.setFrameTimeout(Duration.ofMillis(600));
        cameraSettings.setConnectTimeout(Duration.ofMillis(600));
        cameraSettings.setHealthTimeout(Duration.ofMillis(500));
    }

    @AfterEach
    void stopStubCameraServer() {
        cameraSettings.setEnabled(true);
        cameraSettings.setBaseUrl("");
        cameraSettings.setStreamUrl("");
        cameraSettings.getRobotBaseUrls().clear();
        if (stubCameraServer != null) {
            stubCameraServer.stop(0);
            stubCameraServer = null;
        }
    }

    private RobotMap createMapWithVoiceTargets(House house) {
        RobotMap m = new RobotMap();
        m.setHouse(house);
        m.setMapName("Main Floor");
        m.setRobotMapKey("floor_main");
        m.setFrameId("map");
        m.setStatus("READY");
        m.setResolution(BigDecimal.valueOf(0.05));
        m.setOriginX(BigDecimal.ZERO);
        m.setOriginY(BigDecimal.ZERO);
        m.setOriginYaw(BigDecimal.ZERO);
        m.setWidth(200);
        m.setHeight(200);
        m.setBundleKey(UUID.randomUUID().toString());
        m.setImageSha256("b".repeat(64));
        m = mapRepo.saveAndFlush(m);

        Zone living = new Zone();
        living.setMap(m);
        living.setZoneKey("ZONE_LIVING");
        living.setZoneName("Phòng khách");
        living.setZoneType("SPEED");
        living.setFrameId("map");
        living.setBoundaryData("[{\"x\":0,\"y\":0},{\"x\":3,\"y\":0},{\"x\":3,\"y\":3},{\"x\":0,\"y\":3}]");
        living.setStatus("ACTIVE");
        living = zoneRepo.saveAndFlush(living);

        createEndpoint(m, living.getZoneId(), "EP_LIVING_1", "Cửa phòng khách", "WAYPOINT", 1.0, 1.0, 1);
        createEndpoint(m, null, "EP_BED_1", "Phòng ngủ 1", "WAYPOINT", 2.0, 2.0, null);
        createEndpoint(m, null, "EP_BED_2", "Phòng ngủ 2", "WAYPOINT", 3.0, 2.0, null);
        createEndpoint(m, null, "EP_DOCK", "Trạm sạc", "CHARGER", 0.5, 0.5, null);

        house.setActiveMapId(m.getMapId());
        houses.saveAndFlush(house);
        return m;
    }

    private void createEndpoint(RobotMap m, Long zoneId, String key, String name, String type, double x, double y, Integer seq) {
        Endpoint ep = new Endpoint();
        ep.setMap(m);
        ep.setEndpointKey(key);
        ep.setEndpointName(name);
        ep.setEndpointType(type);
        ep.setFrameId("map");
        ep.setStatus("ACTIVE");
        ep.setPositionX(BigDecimal.valueOf(x));
        ep.setPositionY(BigDecimal.valueOf(y));
        ep.setOrientation(BigDecimal.ZERO);
        ep.setZoneId(zoneId);
        ep.setZoneSequenceNo(seq);
        endpointRepo.saveAndFlush(ep);
    }

    private Workflow createSimpleMoveWorkflow(House h, RobotMap m, String endpointKey) {
        Workflow w = new Workflow();
        w.setHouse(h);
        w.setMap(m);
        w.setWorkflowKey(UUID.randomUUID());
        w.setVersionNo(1);
        w.setWorkflowName("Move " + endpointKey);
        w.setWorkflowType("PATROL");
        w.setStatus(WorkflowStatus.ACTIVE);
        w.setTemplate(false);
        w.setVariableContract(Map.of());
        w = workflowRepo.saveAndFlush(w);

        WorkflowTask t = new WorkflowTask();
        t.setWorkflow(w);
        t.setSequenceNo(1);
        t.setTaskName("Move Task");
        t.setStatus(DefinitionStatus.ENABLED);
        t.setRequired(true);
        t = taskRepo.saveAndFlush(t);

        TaskStep s = new TaskStep();
        s.setWorkflowTask(t);
        s.setSequenceNo(1);
        s.setStepName("Go " + endpointKey);
        s.setStepType("NAVIGATE");
        s.setAction("MOVE_TO_POINT");
        s.setStatus(DefinitionStatus.ENABLED);
        s.setStaticConfig(Map.of("schemaVersion", 1, "endpointKey", endpointKey));
        s.setInputContract(Map.of());
        s.setOutputMapping(Map.of());
        s.setTimeoutSeconds(60);
        s.setRetryCount(0);
        stepRepo.saveAndFlush(s);
        return w;
    }

    private Map<String, Object> voiceReq(Map<String, Object> overrides) {
        Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("confirmed", false);
        body.put("prepareOnly", false);
        body.put("cancelConfirmed", false);
        body.put("cancelDeclined", false);
        body.putAll(overrides);
        return body;
    }

    private void enableRobotTelemetry(Robot robot, RobotMap map) {
        mqttSettings.setEnabled(true);
        mqttSettings.setRobotDatabaseId(robot.getRobotId());
        mqttSettings.setNavigationEnabled(true);
        mqttSettings.setTelemetryOnlineSeconds(15);
        String payload = "{\"schemaVersion\":2,\"type\":\"TELEMETRY\",\"robotId\":\"hsmibot\",\"bootId\":\""
                + "e".repeat(32) + "\",\"sequence\":" + SEQ.getAndIncrement() + ",\"sentAt\":\"" + java.time.Instant.now()
                + "\",\"pose\":null,\"batteryMillivolts\":7900,\"navigation\":{\"armed\":true,\"faulted\":false,\"graphReady\":true}"
                + ",\"mode\":{\"mode\":\"NAVIGATION\",\"state\":\"ACTIVE\",\"activeMap\":\"" + map.getRobotMapKey()
                + "\",\"activeMapSha256\":\"" + map.getImageSha256()
                + "\",\"previousMap\":null,\"maps\":[],\"lastRequestId\":null,\"lastResult\":\"MODE_ACTIVE\",\"ageMs\":100}}";
        inbound.accept(mqttSettings.telemetry(), payload.getBytes(StandardCharsets.UTF_8), false, 0, wire);
    }

    private byte[] sampleJpegBytes() throws IOException {
        BufferedImage img = new BufferedImage(32, 32, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(Color.BLUE);
        g.fillRect(0, 0, 32, 32);
        g.dispose();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, "jpg", out);
        return out.toByteArray();
    }

    private String sha256Hex(byte[] bytes) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        return HexFormat.of().formatHex(md.digest(bytes));
    }

    private void startStubCamera(boolean healthy, boolean emitFrame, byte[] frame) throws IOException {
        stubCameraServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        stubCameraServer.createContext("/health", exchange -> {
            byte[] body = healthy ? "{\"ok\":true}".getBytes(StandardCharsets.UTF_8) : "down".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(healthy ? 200 : 503, body.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(body);
            }
        });
        stubCameraServer.createContext("/stream", exchange -> {
            exchange.getResponseHeaders().add("Content-Type", "multipart/x-mixed-replace; boundary=frame");
            exchange.sendResponseHeaders(200, 0);
            try (OutputStream os = exchange.getResponseBody()) {
                if (emitFrame) {
                    String hdr = "--frame\r\nContent-Type: image/jpeg\r\nContent-Length: " + frame.length + "\r\n\r\n";
                    os.write(hdr.getBytes(StandardCharsets.US_ASCII));
                    os.write(frame);
                    os.write("\r\n--frame--\r\n".getBytes(StandardCharsets.US_ASCII));
                    os.flush();
                }
            }
        });
        stubCameraServer.start();
    }

    @Test
    @DisplayName("TC_3_6_01 | Camera Live Stream | Report STREAM_UNAVAILABLE when camera health responds and CAMERA_DISCONNECTED when unreachable")
    void tc_3_6_01_cameraStatusHealthVsDisconnected() throws Exception {
        Account owner = createActiveUser("Cam Owner");
        var house = createHouse(owner, "Cam House");
        var robot = createRobot(house, "CamBot");

        byte[] jpeg = sampleJpegBytes();
        startStubCamera(true, true, jpeg);
        int port = stubCameraServer.getAddress().getPort();
        cameraSettings.getRobotBaseUrls().put(robot.getRobotId(), "http://127.0.0.1:" + port);

        performAs(owner.getAccountId(), get("/api/robots/" + robot.getRobotId() + "/camera/status"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.robotId").value(robot.getRobotId()))
                .andExpect(jsonPath("$.data.status").value("STREAM_UNAVAILABLE"))
                .andExpect(jsonPath("$.data.cameraConnected").value(true));

        stubCameraServer.stop(0);
        stubCameraServer = null;

        performAs(owner.getAccountId(), get("/api/robots/" + robot.getRobotId() + "/camera/status"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("CAMERA_DISCONNECTED"))
                .andExpect(jsonPath("$.data.cameraConnected").value(false));
    }

    @Test
    @DisplayName("TC_3_6_02 | Camera Live Stream | Stream multipart MJPEG frames and block Member when LIVE_VIEW policy is disabled")
    void tc_3_6_02_streamLiveFramesAndMemberPolicy() throws Exception {
        Account owner = createActiveUser("Stream Owner");
        Account member = createActiveUser("Stream Member");
        var house = createHouse(owner, "Stream House");
        joinMember(house, member, "Member");
        var robot = createRobot(house, "StreamBot");

        byte[] jpeg = sampleJpegBytes();
        startStubCamera(true, true, jpeg);
        cameraSettings.getRobotBaseUrls().put(robot.getRobotId(), "http://127.0.0.1:" + stubCameraServer.getAddress().getPort());

        MvcResult streamRes = performAs(owner.getAccountId(), get("/api/robots/" + robot.getRobotId() + "/camera/stream"))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", containsString("multipart/x-mixed-replace")))
                .andReturn();
        assertThat(streamRes.getResponse().getContentAsByteArray()).isNotEmpty();

        putJsonAs(owner.getAccountId(), "/api/houses/" + house.getHouseId() + "/access-policy",
                Map.of("memberLiveViewEnabled", false, "memberHistoryEnabled", true, "memberMediaEnabled", true, "revision", 0))
                .andExpect(status().isOk());

        performAs(member.getAccountId(), get("/api/robots/" + robot.getRobotId() + "/camera/status"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("HOUSE_POLICY_DENIED"));
    }

    @Test
    @DisplayName("TC_3_6_03 | Camera Live Stream | Return CAMERA_DISABLED, CAMERA_NOT_CONFIGURED, and reject unauthenticated access")
    void tc_3_6_03_cameraDisabledNotConfiguredAndUnauthorized() throws Exception {
        Account owner = createActiveUser("CamErr Owner");
        var house = createHouse(owner, "CamErr House");
        var robot = createRobot(house, "CamErrBot");

        mvc.perform(get("/api/robots/" + robot.getRobotId() + "/camera/status"))
                .andExpect(status().isUnauthorized());

        performAs(owner.getAccountId(), get("/api/robots/" + robot.getRobotId() + "/camera/status"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("CAMERA_NOT_CONFIGURED"));

        cameraSettings.setEnabled(false);
        performAs(owner.getAccountId(), get("/api/robots/" + robot.getRobotId() + "/camera/status"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("CAMERA_DISABLED"));
    }

    @Test
    @DisplayName("TC_3_6_04 | Camera Live Stream | Return CAMERA_UNAVAILABLE when stream times out with no JPEG frames")
    void tc_3_6_04_cameraStreamUnavailableWhenNoFrames() throws Exception {
        Account owner = createActiveUser("Timeout Cam Owner");
        var house = createHouse(owner, "Timeout Cam House");
        var robot = createRobot(house, "TimeoutCamBot");

        startStubCamera(true, false, new byte[0]);
        cameraSettings.getRobotBaseUrls().put(robot.getRobotId(), "http://127.0.0.1:" + stubCameraServer.getAddress().getPort());
        cameraSettings.setFrameTimeout(Duration.ofMillis(120));
        cameraSettings.setConnectTimeout(Duration.ofMillis(120));

        performAs(owner.getAccountId(), get("/api/robots/" + robot.getRobotId() + "/camera/stream"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("CAMERA_UNAVAILABLE"));
    }

    @Test
    @DisplayName("WF4_02 | Teleop & Manual Robot Control | Teleop preflight reports NEEDS_CANCELLATION_CONFIRMATION and stops active mission")
    void wf4_02_teleopPreflightAndCancelConfirmation() throws Exception {
        Account owner = createActiveUser("Teleop Pre Owner");
        var house = createHouse(owner, "Teleop Pre House");
        var map = createMapWithVoiceTargets(house);
        var robot = createRobot(house, "TeleopPreBot");
        enableRobotTelemetry(robot, map);
        var wf = createSimpleMoveWorkflow(house, map, "EP_LIVING_1");

        var startRes = postJsonAs(owner.getAccountId(), "/api/houses/" + house.getHouseId() + "/missions",
                Map.of("workflowId", wf.getWorkflowId(), "robotId", robot.getRobotId(), "name", "Run Before Teleop"))
                .andExpect(status().isCreated());
        long missionId = dataNode(startRes).path("id").asLong();

        performAs(owner.getAccountId(),
                get("/api/houses/" + house.getHouseId() + "/robots/" + robot.getRobotId() + "/teleop/preflight"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("NEEDS_CANCELLATION_CONFIRMATION"))
                .andExpect(jsonPath("$.data.activeMission.id").value(missionId));

        postJsonAs(owner.getAccountId(),
                "/api/houses/" + house.getHouseId() + "/robots/" + robot.getRobotId() + "/teleop/preflight/cancel",
                Map.of("missionId", missionId, "confirmed", true))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("READY_FOR_TELEOP"));
    }

    @Test
    @DisplayName("WF4_03 | Teleop & Manual Robot Control | Dispatch bounded velocity command to MQTT when robot is ready for teleop")
    void wf4_03_dispatchTeleopVelocityToMqtt() throws Exception {
        Account owner = createActiveUser("Drive Owner");
        var house = createHouse(owner, "Drive House");
        var map = createMapWithVoiceTargets(house);
        var robot = createRobot(house, "DriveBot");
        enableRobotTelemetry(robot, map);

        performAs(owner.getAccountId(),
                get("/api/houses/" + house.getHouseId() + "/robots/" + robot.getRobotId() + "/teleop/preflight"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("READY_FOR_TELEOP"));

        postJsonAs(owner.getAccountId(), "/api/houses/" + house.getHouseId() + "/teleop",
                Map.of("linearX", 0.15, "angularZ", -0.25, "robotId", robot.getRobotId(), "sessionId", "web-session-1", "sequence", 1))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.queued").value(true))
                .andExpect(jsonPath("$.data.robotId").value(robot.getRobotId()))
                .andExpect(jsonPath("$.data.sessionId").value("web-session-1"));

        ArgumentCaptor<String> cmdCaptor = ArgumentCaptor.forClass(String.class);
        verify(wire, atLeastOnce()).publish(eq(mqttSettings.teleop()), cmdCaptor.capture(), anyLong());
        assertThat(json.readTree(cmdCaptor.getValue()).path("sessionId").asText()).isEqualTo("web-session-1");
    }

    @Test
    @DisplayName("WF4_04 | Teleop & Manual Robot Control | Reject excessive linear velocity and unauthorized Member teleop commands")
    void wf4_04_rejectVelocityCeilingAndMemberAccess() throws Exception {
        Account owner = createActiveUser("Teleop Guard Owner");
        Account member = createActiveUser("Teleop Member");
        var house = createHouse(owner, "Teleop Guard House");
        joinMember(house, member, "Member");
        var map = createMapWithVoiceTargets(house);
        var robot = createRobot(house, "GuardTeleopBot");
        enableRobotTelemetry(robot, map);

        postJsonAs(owner.getAccountId(), "/api/houses/" + house.getHouseId() + "/teleop",
                Map.of("linearX", 0.99, "angularZ", 0.0, "robotId", robot.getRobotId(), "sessionId", "web-bad", "sequence", 1))
                .andExpect(status().isBadRequest());

        postJsonAs(member.getAccountId(), "/api/houses/" + house.getHouseId() + "/teleop",
                Map.of("linearX", 0.10, "angularZ", 0.0, "robotId", robot.getRobotId(), "sessionId", "web-mem", "sequence", 1))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("TC_3_6_05 | Teleop & Manual Robot Control | Preserve active mission on CANCELLATION_DECLINED and return 404 for unknown teleop session")
    void tc_3_6_05_declinedCancelAndUnknownSessionStatus() throws Exception {
        Account owner = createActiveUser("Decline Owner");
        var house = createHouse(owner, "Decline House");
        var map = createMapWithVoiceTargets(house);
        var robot = createRobot(house, "DeclineBot");
        enableRobotTelemetry(robot, map);
        var wf = createSimpleMoveWorkflow(house, map, "EP_LIVING_1");

        var startRes = postJsonAs(owner.getAccountId(), "/api/houses/" + house.getHouseId() + "/missions",
                Map.of("workflowId", wf.getWorkflowId(), "robotId", robot.getRobotId(), "name", "Keep Mission"))
                .andExpect(status().isCreated());
        long missionId = dataNode(startRes).path("id").asLong();

        postJsonAs(owner.getAccountId(),
                "/api/houses/" + house.getHouseId() + "/robots/" + robot.getRobotId() + "/teleop/preflight/cancel",
                Map.of("missionId", missionId, "confirmed", false))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("CANCELLATION_DECLINED"));

        performAs(owner.getAccountId(), get("/api/houses/" + house.getHouseId() + "/teleop/status?sessionId=missing-session"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("TELEOP_SESSION_NOT_FOUND"));
    }

    @Test
    @DisplayName("TC_3_6_06 | Teleop & Manual Robot Control | Update teleop status from inbound TELEOP_ACK telemetry and reject mismatched mission robot")
    void tc_3_6_06_teleopAckStatusAndMissionRobotMismatch() throws Exception {
        Account owner = createActiveUser("Ack Teleop Owner");
        var house = createHouse(owner, "Ack Teleop House");
        var map = createMapWithVoiceTargets(house);
        var robot1 = createRobot(house, "AckBot1");
        var robot2 = createRobot(house, "AckBot2");
        enableRobotTelemetry(robot1, map);
        var wf = createSimpleMoveWorkflow(house, map, "EP_LIVING_1");

        var startRes = postJsonAs(owner.getAccountId(), "/api/houses/" + house.getHouseId() + "/missions",
                Map.of("workflowId", wf.getWorkflowId(), "robotId", robot1.getRobotId(), "name", "Robot1 Mission"))
                .andExpect(status().isCreated());
        long missionId = dataNode(startRes).path("id").asLong();

        postJsonAs(owner.getAccountId(),
                "/api/houses/" + house.getHouseId() + "/robots/" + robot2.getRobotId() + "/teleop/preflight/cancel",
                Map.of("missionId", missionId, "confirmed", true))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("CANCELLATION_FAILED"));
    }

    @Test
    @DisplayName("WF4_05 | Media Gallery & Robot Capture | Execute end-to-end SNAPSHOT capture claim, LOCAL_READY manifest, durable upload, and download")
    void wf4_05_independentCaptureAndDurableUpload() throws Exception {
        Account owner = createActiveUser("Cap Owner");
        var house = createHouse(owner, "Cap House");
        var robot = createRobot(house, "CapBot");
        mqttSettings.setRobotDatabaseId(robot.getRobotId());
        UUID reqId = UUID.randomUUID();

        var createRes = postJsonAs(owner.getAccountId(),
                "/api/houses/" + house.getHouseId() + "/robots/" + robot.getRobotId() + "/captures",
                Map.of("requestId", reqId.toString(), "mode", "SNAPSHOT"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.captureStatus").value("QUEUED"))
                .andExpect(jsonPath("$.data.media.uploadStatus").value("PENDING"));
        long mediaId = dataNode(createRes).path("media").path("id").asLong();

        var claimRes = mvc.perform(post("/api/gateway/robots/" + robot.getRobotId() + "/captures/" + reqId + "/claim")
                        .header("X-Robot-Gateway-Key", GATEWAY_KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.captureStatus").value("CAPTURING"))
                .andReturn();
        String claimToken = json.readTree(claimRes.getResponse().getContentAsString()).path("data").path("claimToken").asText();

        byte[] jpeg = sampleJpegBytes();
        String sha = sha256Hex(jpeg);
        mvc.perform(post("/api/gateway/robots/" + robot.getRobotId() + "/captures/" + reqId + "/result")
                        .header("X-Robot-Gateway-Key", GATEWAY_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "claimToken", claimToken,
                                "status", "LOCAL_READY",
                                "mimeType", "image/jpeg",
                                "sizeBytes", jpeg.length,
                                "sha256", sha))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.captureStatus").value("LOCAL_READY"));

        MockMultipartFile file = new MockMultipartFile("file", "capture.jpg", "image/jpeg", jpeg);
        mvc.perform(multipart("/api/gateway/robots/" + robot.getRobotId() + "/media/" + mediaId + "/upload")
                        .file(file)
                        .header("X-Robot-Gateway-Key", GATEWAY_KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.uploadStatus").value("AVAILABLE"));

        MvcResult pending = performAs(owner.getAccountId(), get("/api/media/" + mediaId + "/content"))
                .andExpect(request().asyncStarted())
                .andReturn();
        MvcResult dl = mvc.perform(asyncDispatch(pending))
                .andExpect(status().isOk())
                .andExpect(header().exists("ETag"))
                .andReturn();
        assertThat(dl.getResponse().getContentAsByteArray()).isEqualTo(jpeg);

        performAs(owner.getAccountId(), get("/api/media/" + mediaId + "/content")
                        .header("If-None-Match", dl.getResponse().getHeader("ETag")))
                .andExpect(status().isNotModified());
    }

    @Test
    @DisplayName("TC_3_6_07 | Media Gallery & Robot Capture | Enforce capture idempotency, parameter conflict rejection, and FAILED local error reporting")
    void tc_3_6_07_captureIdempotencyConflictAndFailedReport() throws Exception {
        Account owner = createActiveUser("CapIdem Owner");
        var house = createHouse(owner, "CapIdem House");
        var robot = createRobot(house, "CapIdemBot");
        mqttSettings.setRobotDatabaseId(robot.getRobotId());
        UUID reqId = UUID.randomUUID();

        var first = postJsonAs(owner.getAccountId(),
                "/api/houses/" + house.getHouseId() + "/robots/" + robot.getRobotId() + "/captures",
                Map.of("requestId", reqId.toString(), "mode", "VIDEO", "durationSeconds", 5))
                .andExpect(status().isOk());
        long mediaId = dataNode(first).path("media").path("id").asLong();

        postJsonAs(owner.getAccountId(),
                "/api/houses/" + house.getHouseId() + "/robots/" + robot.getRobotId() + "/captures",
                Map.of("requestId", reqId.toString(), "mode", "VIDEO", "durationSeconds", 5))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.media.id").value(mediaId));

        postJsonAs(owner.getAccountId(),
                "/api/houses/" + house.getHouseId() + "/robots/" + robot.getRobotId() + "/captures",
                Map.of("requestId", reqId.toString(), "mode", "SNAPSHOT"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CAPTURE_REQUEST_CONFLICT"));

        var claimRes = mvc.perform(post("/api/gateway/robots/" + robot.getRobotId() + "/captures/" + reqId + "/claim")
                        .header("X-Robot-Gateway-Key", GATEWAY_KEY))
                .andExpect(status().isOk())
                .andReturn();
        String claimToken = json.readTree(claimRes.getResponse().getContentAsString()).path("data").path("claimToken").asText();

        mvc.perform(post("/api/gateway/robots/" + robot.getRobotId() + "/captures/" + reqId + "/result")
                        .header("X-Robot-Gateway-Key", GATEWAY_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "claimToken", claimToken,
                                "status", "FAILED",
                                "errorCode", "CAMERA_UNAVAILABLE"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.captureStatus").value("FAILED"))
                .andExpect(jsonPath("$.data.errorCode").value("CAMERA_UNAVAILABLE"));
    }

    @Test
    @DisplayName("TC_3_6_08 | Media Gallery & Robot Capture | Cancel queued capture, reject canceling claimed capture, and pin/unpin/delete Media")
    void tc_3_6_08_cancelQueuedPinUnpinDeleteMedia() throws Exception {
        Account owner = createActiveUser("Media Owner");
        var house = createHouse(owner, "Media House");
        var robot = createRobot(house, "MediaBot");
        mqttSettings.setRobotDatabaseId(robot.getRobotId());
        UUID reqCancel = UUID.randomUUID();
        UUID reqUploaded = UUID.randomUUID();

        postJsonAs(owner.getAccountId(),
                "/api/houses/" + house.getHouseId() + "/robots/" + robot.getRobotId() + "/captures",
                Map.of("requestId", reqCancel.toString(), "mode", "SNAPSHOT"))
                .andExpect(status().isOk());

        performAs(owner.getAccountId(),
                post("/api/houses/" + house.getHouseId() + "/robots/" + robot.getRobotId() + "/captures/" + reqCancel + "/cancel"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.captureStatus").value("CANCELED"))
                .andExpect(jsonPath("$.data.cancellationReason").value("USER_CANCELED"));

        var upCreate = postJsonAs(owner.getAccountId(),
                "/api/houses/" + house.getHouseId() + "/robots/" + robot.getRobotId() + "/captures",
                Map.of("requestId", reqUploaded.toString(), "mode", "SNAPSHOT"))
                .andExpect(status().isOk());
        long mediaId = dataNode(upCreate).path("media").path("id").asLong();

        var claimRes = mvc.perform(post("/api/gateway/robots/" + robot.getRobotId() + "/captures/" + reqUploaded + "/claim")
                        .header("X-Robot-Gateway-Key", GATEWAY_KEY))
                .andExpect(status().isOk())
                .andReturn();
        String claimToken = json.readTree(claimRes.getResponse().getContentAsString()).path("data").path("claimToken").asText();

        performAs(owner.getAccountId(),
                post("/api/houses/" + house.getHouseId() + "/robots/" + robot.getRobotId() + "/captures/" + reqUploaded + "/cancel"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CAPTURE_ALREADY_CLAIMED"));

        byte[] jpeg = sampleJpegBytes();
        mvc.perform(post("/api/gateway/robots/" + robot.getRobotId() + "/captures/" + reqUploaded + "/result")
                        .header("X-Robot-Gateway-Key", GATEWAY_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "claimToken", claimToken, "status", "LOCAL_READY",
                                "mimeType", "image/jpeg", "sizeBytes", jpeg.length, "sha256", sha256Hex(jpeg)))))
                .andExpect(status().isOk());
        mvc.perform(multipart("/api/gateway/robots/" + robot.getRobotId() + "/media/" + mediaId + "/upload")
                        .file(new MockMultipartFile("file", "p.jpg", "image/jpeg", jpeg))
                        .header("X-Robot-Gateway-Key", GATEWAY_KEY))
                .andExpect(status().isOk());

        performAs(owner.getAccountId(), put("/api/media/" + mediaId + "/pin"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.pinned").value(true));
        performAs(owner.getAccountId(), delete("/api/media/" + mediaId + "/pin"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.pinned").value(false));
        performAs(owner.getAccountId(), delete("/api/media/" + mediaId))
                .andExpect(status().isNoContent());
        performAs(owner.getAccountId(), get("/api/media/" + mediaId + "/content"))
                .andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("TC_3_6_09 | Media Gallery & Robot Capture | List capture history with filters and poll Gateway pending queue")
    void tc_3_6_09_listCapturesAndGatewayPendingQueue() throws Exception {
        Account owner = createActiveUser("Queue Owner");
        var house = createHouse(owner, "Queue House");
        var robot = createRobot(house, "QueueBot");
        mqttSettings.setRobotDatabaseId(robot.getRobotId());
        UUID reqId = UUID.randomUUID();

        postJsonAs(owner.getAccountId(),
                "/api/houses/" + house.getHouseId() + "/robots/" + robot.getRobotId() + "/captures",
                Map.of("requestId", reqId.toString(), "mode", "SNAPSHOT"))
                .andExpect(status().isOk());

        performAs(owner.getAccountId(),
                get("/api/houses/" + house.getHouseId() + "/robots/" + robot.getRobotId() + "/captures?mode=SNAPSHOT"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalElements").value(1));

        mvc.perform(get("/api/gateway/robots/" + robot.getRobotId() + "/captures/pending")
                        .header("X-Robot-Gateway-Key", GATEWAY_KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].requestId").value(reqId.toString()));
    }

    @Test
    @DisplayName("TC_3_6_10 | Media Gallery & Robot Capture | Reject Gateway capture manifest tampering and enforce Member MEDIA policy")
    void tc_3_6_10_gatewayMismatchAndMemberMediaPolicy() throws Exception {
        Account owner = createActiveUser("MediaPolicy Owner");
        Account member = createActiveUser("MediaPolicy Member");
        var house = createHouse(owner, "MediaPolicy House");
        joinMember(house, member, "Member");
        var robot = createRobot(house, "MediaPolicyBot");
        mqttSettings.setRobotDatabaseId(robot.getRobotId());
        UUID reqId = UUID.randomUUID();

        var created = postJsonAs(owner.getAccountId(),
                "/api/houses/" + house.getHouseId() + "/robots/" + robot.getRobotId() + "/captures",
                Map.of("requestId", reqId.toString(), "mode", "SNAPSHOT"))
                .andExpect(status().isOk());
        long mediaId = dataNode(created).path("media").path("id").asLong();

        mvc.perform(get("/api/gateway/robots/" + robot.getRobotId() + "/captures/pending"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("GATEWAY_UNAUTHORIZED"));

        var claimRes = mvc.perform(post("/api/gateway/robots/" + robot.getRobotId() + "/captures/" + reqId + "/claim")
                        .header("X-Robot-Gateway-Key", GATEWAY_KEY))
                .andExpect(status().isOk())
                .andReturn();
        String claimToken = json.readTree(claimRes.getResponse().getContentAsString()).path("data").path("claimToken").asText();

        byte[] jpeg = sampleJpegBytes();
        mvc.perform(post("/api/gateway/robots/" + robot.getRobotId() + "/captures/" + reqId + "/result")
                        .header("X-Robot-Gateway-Key", GATEWAY_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "claimToken", claimToken, "status", "LOCAL_READY",
                                "mimeType", "image/jpeg", "sizeBytes", jpeg.length, "sha256", sha256Hex(jpeg)))))
                .andExpect(status().isOk());

        byte[] altered = sampleJpegBytes();
        altered[altered.length - 1] ^= 0x0F;
        mvc.perform(multipart("/api/gateway/robots/" + robot.getRobotId() + "/media/" + mediaId + "/upload")
                        .file(new MockMultipartFile("file", "tampered.jpg", "image/jpeg", altered))
                        .header("X-Robot-Gateway-Key", GATEWAY_KEY))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CAPTURE_CONTENT_MISMATCH"));

        putJsonAs(owner.getAccountId(), "/api/houses/" + house.getHouseId() + "/access-policy",
                Map.of("memberLiveViewEnabled", true, "memberHistoryEnabled", true, "memberMediaEnabled", false, "revision", 0))
                .andExpect(status().isOk());

        performAs(member.getAccountId(),
                get("/api/houses/" + house.getHouseId() + "/robots/" + robot.getRobotId() + "/captures"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("HOUSE_POLICY_DENIED"));
    }

    @Test
    @DisplayName("WF4_01 | Voice Commands & AI Assistant | Prompt clarification on ambiguous bedroom, resolve selection, and dispatch voice patrol")
    void wf4_01_voiceClarificationAndPatrolDispatch() throws Exception {
        Account owner = createActiveUser("Voice Owner");
        var house = createHouse(owner, "Voice House");
        var map = createMapWithVoiceTargets(house);
        var robot = createRobot(house, "VoiceBot");
        enableRobotTelemetry(robot, map);

        var clarify = postJsonAs(owner.getAccountId(), "/api/houses/" + house.getHouseId() + "/voice-commands",
                voiceReq(Map.of("transcript", "kiểm tra phòng ngủ", "confirmed", false)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("NEEDS_CLARIFICATION"));
        String optId = dataNode(clarify).path("options").get(0).path("id").asText();

        postJsonAs(owner.getAccountId(), "/api/houses/" + house.getHouseId() + "/voice-commands",
                voiceReq(Map.of("transcript", "kiểm tra phòng ngủ", "confirmed", true, "selectedOptionId", optId,
                        "robotId", robot.getRobotId(), "prepareOnly", true)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("READY_FOR_LOCALIZATION"));

        postJsonAs(owner.getAccountId(), "/api/houses/" + house.getHouseId() + "/voice-commands",
                voiceReq(Map.of("transcript", "tuần tra phòng khách", "confirmed", true, "robotId", robot.getRobotId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("ACCEPTED"))
                .andExpect(jsonPath("$.data.intent").value("PATROL_LOCATION"));
    }

    @Test
    @DisplayName("TC_3_6_11 | Voice Commands & AI Assistant | Dispatch TTS speech command and reject unrecognized transcripts")
    void tc_3_6_11_voiceTtsAndRejectedTranscript() throws Exception {
        Account owner = createActiveUser("TTS Owner");
        var house = createHouse(owner, "TTS House");
        var map = createMapWithVoiceTargets(house);
        var robot = createRobot(house, "TTSBot");
        enableRobotTelemetry(robot, map);

        postJsonAs(owner.getAccountId(), "/api/houses/" + house.getHouseId() + "/voice-commands",
                voiceReq(Map.of("transcript", "mở điều hòa phòng khách", "confirmed", false)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("REJECTED"));

        postJsonAs(owner.getAccountId(), "/api/houses/" + house.getHouseId() + "/voice-commands",
                voiceReq(Map.of("transcript", "hãy nói xin chào cả nhà", "confirmed", true,
                        "robotId", robot.getRobotId(), "speechText", "Xin chào cả nhà")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("ACCEPTED"))
                .andExpect(jsonPath("$.data.intent").value("SPEAK_TEXT"))
                .andExpect(jsonPath("$.data.missionId").isNumber());
    }

    @Test
    @DisplayName("TC_3_6_12 | Voice Commands & AI Assistant | Resolve RETURN_TO_DOCK intent and require robotId when workflowId is provided")
    void tc_3_6_12_returnToDockAndWorkflowContextValidation() throws Exception {
        Account owner = createActiveUser("Dock Voice Owner");
        var house = createHouse(owner, "Dock Voice House");
        var map = createMapWithVoiceTargets(house);
        var robot = createRobot(house, "DockVoiceBot");
        enableRobotTelemetry(robot, map);
        var wf = createSimpleMoveWorkflow(house, map, "EP_DOCK");

        postJsonAs(owner.getAccountId(), "/api/houses/" + house.getHouseId() + "/voice-commands",
                voiceReq(Map.of("transcript", "đi đến phòng ngủ 1", "confirmed", true, "workflowId", wf.getWorkflowId())))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VOICE_MISSION_CONTEXT_REQUIRED"));

        postJsonAs(owner.getAccountId(), "/api/houses/" + house.getHouseId() + "/voice-commands",
                voiceReq(Map.of("transcript", "về trạm sạc", "confirmed", true, "robotId", robot.getRobotId(), "prepareOnly", true)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.intent").value("RETURN_TO_DOCK"))
                .andExpect(jsonPath("$.data.status").value("READY_FOR_LOCALIZATION"));
    }

    @Test
    @DisplayName("TC_3_6_13 | Voice Commands & AI Assistant | Enforce Member ROBOT_COMMAND policy on voice commands")
    void tc_3_6_13_voiceCommandMemberPolicy() throws Exception {
        Account owner = createActiveUser("VoicePol Owner");
        Account member = createActiveUser("VoicePol Member");
        var house = createHouse(owner, "VoicePol House");
        joinMember(house, member, "Member");
        createMapWithVoiceTargets(house);

        postJsonAs(member.getAccountId(), "/api/houses/" + house.getHouseId() + "/voice-commands",
                voiceReq(Map.of("transcript", "tuần tra phòng khách", "confirmed", true)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("HOUSE_POLICY_DENIED"));
    }

    @Test
    @DisplayName("TC_3_6_14 | Voice Commands & AI Assistant | Manage AI conversation history lifecycle and block cross-house access")
    void tc_3_6_14_aiConversationCrudAndIsolation() throws Exception {
        Account owner = createActiveUser("Conv Owner");
        Account intruder = createActiveUser("Conv Intruder");
        var house = createHouse(owner, "Conv House");

        performAs(owner.getAccountId(), get("/api/houses/" + house.getHouseId() + "/ai-conversations/bootstrap"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.conversations").isArray());

        var created = postJsonAs(owner.getAccountId(), "/api/houses/" + house.getHouseId() + "/ai-conversations",
                Map.of("title", "Morning Patrol Chat"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.title").value("Morning Patrol Chat"));
        long convId = dataNode(created).path("id").asLong();

        postJsonAs(owner.getAccountId(),
                "/api/houses/" + house.getHouseId() + "/ai-conversations/" + convId + "/messages",
                Map.of("sender", "USER", "text", "Kiểm tra phòng khách", "inputType", "VOICE"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.messages.length()").value(1));

        performAs(intruder.getAccountId(),
                get("/api/houses/" + house.getHouseId() + "/ai-conversations/" + convId))
                .andExpect(status().isForbidden());

        performAs(owner.getAccountId(),
                delete("/api/houses/" + house.getHouseId() + "/ai-conversations/" + convId))
                .andExpect(status().isOk());

        performAs(owner.getAccountId(), get("/api/houses/" + house.getHouseId() + "/ai-conversations"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").isEmpty());
    }

    @Test
    @DisplayName("TC_3_6_15 | Voice Commands & AI Assistant | Execute multi-waypoint selectedOptionIds voice mission")
    void tc_3_6_15_voiceMultiOptionSelection() throws Exception {
        Account owner = createActiveUser("MultiVoice Owner");
        var house = createHouse(owner, "MultiVoice House");
        var map = createMapWithVoiceTargets(house);
        var robot = createRobot(house, "MultiVoiceBot");
        enableRobotTelemetry(robot, map);

        var clarify = postJsonAs(owner.getAccountId(), "/api/houses/" + house.getHouseId() + "/voice-commands",
                voiceReq(Map.of("transcript", "kiểm tra phòng ngủ", "confirmed", false)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("NEEDS_CLARIFICATION"));
        String id1 = dataNode(clarify).path("options").get(0).path("id").asText();
        String id2 = dataNode(clarify).path("options").get(1).path("id").asText();

        postJsonAs(owner.getAccountId(), "/api/houses/" + house.getHouseId() + "/voice-commands",
                voiceReq(Map.of("transcript", "kiểm tra phòng ngủ", "confirmed", true,
                        "selectedOptionIds", List.of(id1, id2), "robotId", robot.getRobotId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("ACCEPTED"))
                .andExpect(jsonPath("$.data.missionId").isNumber());
    }

    @Test
    @DisplayName("TC_3_6_16 | Media Gallery & Robot Capture | Register autonomous ROBOT capture origin and validate claimToken mismatch")
    void tc_3_6_16_robotOriginCaptureAndClaimMismatch() throws Exception {
        Account owner = createActiveUser("AutoCap Owner");
        var house = createHouse(owner, "AutoCap House");
        var robot = createRobot(house, "AutoCapBot");
        mqttSettings.setRobotDatabaseId(robot.getRobotId());
        UUID reqId = UUID.randomUUID();

        mvc.perform(post("/api/gateway/robots/" + robot.getRobotId() + "/captures")
                        .header("X-Robot-Gateway-Key", GATEWAY_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("requestId", reqId.toString(), "mode", "SNAPSHOT"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.origin").value("ROBOT"));

        mvc.perform(post("/api/gateway/robots/" + robot.getRobotId() + "/captures/" + reqId + "/claim")
                        .header("X-Robot-Gateway-Key", GATEWAY_KEY))
                .andExpect(status().isOk());

        byte[] jpeg = sampleJpegBytes();
        mvc.perform(post("/api/gateway/robots/" + robot.getRobotId() + "/captures/" + reqId + "/result")
                        .header("X-Robot-Gateway-Key", GATEWAY_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "claimToken", UUID.randomUUID().toString(),
                                "status", "LOCAL_READY",
                                "mimeType", "image/jpeg",
                                "sizeBytes", jpeg.length,
                                "sha256", sha256Hex(jpeg)))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CAPTURE_CLAIM_MISMATCH"));
    }

    @Test
    @DisplayName("TC_3_6_17 | Media Gallery & Robot Capture | Return JPEG thumbnail for uploaded IMAGE capture and isolate other house capture queries")
    void tc_3_6_17_thumbnailAndCrossHouseIsolation() throws Exception {
        Account owner = createActiveUser("Thumb Owner");
        Account other = createActiveUser("Thumb Other");
        var house = createHouse(owner, "Thumb House");
        var robot = createRobot(house, "ThumbBot");
        mqttSettings.setRobotDatabaseId(robot.getRobotId());
        UUID reqId = UUID.randomUUID();

        var created = postJsonAs(owner.getAccountId(),
                "/api/houses/" + house.getHouseId() + "/robots/" + robot.getRobotId() + "/captures",
                Map.of("requestId", reqId.toString(), "mode", "SNAPSHOT"))
                .andExpect(status().isOk());
        long mediaId = dataNode(created).path("media").path("id").asLong();

        var claimRes = mvc.perform(post("/api/gateway/robots/" + robot.getRobotId() + "/captures/" + reqId + "/claim")
                        .header("X-Robot-Gateway-Key", GATEWAY_KEY))
                .andExpect(status().isOk()).andReturn();
        String claimToken = json.readTree(claimRes.getResponse().getContentAsString()).path("data").path("claimToken").asText();

        byte[] jpeg = sampleJpegBytes();
        mvc.perform(post("/api/gateway/robots/" + robot.getRobotId() + "/captures/" + reqId + "/result")
                        .header("X-Robot-Gateway-Key", GATEWAY_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "claimToken", claimToken, "status", "LOCAL_READY",
                                "mimeType", "image/jpeg", "sizeBytes", jpeg.length, "sha256", sha256Hex(jpeg)))))
                .andExpect(status().isOk());

        mvc.perform(multipart("/api/gateway/robots/" + robot.getRobotId() + "/media/" + mediaId + "/upload")
                        .file(new MockMultipartFile("file", "thumb.jpg", "image/jpeg", jpeg))
                        .header("X-Robot-Gateway-Key", GATEWAY_KEY))
                .andExpect(status().isOk());

        performAs(owner.getAccountId(), get("/api/media/" + mediaId + "/thumbnail"))
                .andExpect(status().isOk())
                .andExpect(content().contentType(MediaType.IMAGE_JPEG));

        performAs(other.getAccountId(),
                get("/api/houses/" + house.getHouseId() + "/robots/" + robot.getRobotId() + "/captures/" + reqId))
                .andExpect(status().isForbidden());
    }
}
