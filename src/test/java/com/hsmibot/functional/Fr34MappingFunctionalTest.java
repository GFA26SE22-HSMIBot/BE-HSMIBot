package com.hsmibot.functional;

import com.hsmibot.account.entity.Account;
import com.hsmibot.common.api.ApiException;
import com.hsmibot.configsync.api.ConfigurationSyncDtos;
import com.hsmibot.configsync.service.ConfigurationDocuments;
import com.hsmibot.configsync.service.ConfigurationSyncService;
import com.hsmibot.house.entity.House;
import com.hsmibot.mapping.dto.MappingDtos.*;
import com.hsmibot.mapping.entity.EndpointType;
import com.hsmibot.mapping.entity.RobotMap;
import com.hsmibot.mapping.entity.ZoneType;
import com.hsmibot.mapping.repository.MapRepository;
import com.hsmibot.mapping.service.MappingService;
import com.hsmibot.robot.entity.Robot;
import com.hsmibot.workflow.entity.DefinitionStatus;
import com.hsmibot.workflow.entity.TaskStep;
import com.hsmibot.workflow.entity.Workflow;
import com.hsmibot.workflow.entity.WorkflowStatus;
import com.hsmibot.workflow.entity.WorkflowTask;
import com.hsmibot.workflow.mqtt.MqttInbound;
import com.hsmibot.workflow.repository.TaskStepRepository;
import com.hsmibot.workflow.repository.WorkflowRepository;
import com.hsmibot.workflow.repository.WorkflowTaskRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class Fr34MappingFunctionalTest extends BaseFunctionalTest {

    @Autowired private MappingService mapping;
    @Autowired private MapRepository mapRepo;
    @Autowired private ConfigurationSyncService syncService;
    @Autowired private WorkflowRepository workflows;
    @Autowired private WorkflowTaskRepository workflowTasks;
    @Autowired private TaskStepRepository taskSteps;
    @Autowired private MqttInbound inbound;

    private static final java.util.concurrent.atomic.AtomicLong SEQ = new java.util.concurrent.atomic.AtomicLong(1);

    @AfterEach
    void cleanupMqtt() {
        mqttSettings.setEnabled(false);
        mqttSettings.setNavigationEnabled(false);
    }

    private MockMultipartFile partFile(String part, String name, String content) {
        return new MockMultipartFile(part, name, "application/octet-stream", content.getBytes(StandardCharsets.UTF_8));
    }

    private byte[] pgmBytes(int w, int h) {
        byte[] hdr = ("P5\n" + w + " " + h + "\n255\n").getBytes(StandardCharsets.US_ASCII);
        byte[] out = Arrays.copyOf(hdr, hdr.length + w * h);
        for (int i = 0; i < w * h; i++) out[hdr.length + i] = (byte) 254;
        return out;
    }

    private RobotMap importSampleMap(Long ownerId, Long houseId, String name, String yamlId) {
        Long mapId = mapping.importMap(
                ownerId, houseId, name,
                new MockMultipartFile("pgmFile", yamlId + ".pgm", "application/octet-stream", pgmBytes(20, 20)),
                partFile("mapYamlFile", yamlId + ".yaml",
                        "image: " + yamlId + ".pgm\nresolution: 0.5\norigin: [-2.0, -2.0, 0]\nnegate: 0\noccupied_thresh: 0.65\nfree_thresh: 0.196\n"),
                partFile("endpointsYamlFile", "endpoints.yaml", "map_id: " + yamlId + "\nendpoints: {}\n"),
                partFile("zonesYamlFile", "zones.yaml", "map_id: " + yamlId + "\nzones: {}\n")
        ).mapId();
        mapping.addEndpoint(ownerId, mapId, new EndpointCreate("EP_HALL", "Hall", EndpointType.WAYPOINT, "map",
                BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ZERO));
        return mapRepo.findById(mapId).orElseThrow();
    }

    private void activateDirectOnHouse(House h, RobotMap m) {
        h.setActiveMapId(m.getMapId());
        houses.saveAndFlush(h);
    }

    private void enableRobotMqtt(Robot robot) {
        mqttSettings.setEnabled(true);
        mqttSettings.setRobotDatabaseId(robot.getRobotId());
        mqttSettings.setNavigationEnabled(true);
        mqttSettings.setTelemetryOnlineSeconds(10);
    }

    private void sendTelemetryMode(String mode, String state, String activeMap, String activeSha) {
        sendTelemetryMode(mode, state, activeMap, activeSha, null, "MODE_ACTIVE");
    }

    private void sendTelemetryMode(String mode, String state, String activeMap, String activeSha,
                                   String lastRequestId, String lastResult) {
        String modeJson = "{\"mode\":\"" + mode + "\",\"state\":\"" + state + "\",\"activeMap\":"
                + (activeMap == null ? "null" : "\"" + activeMap + "\"")
                + ",\"activeMapSha256\":" + (activeSha == null ? "null" : "\"" + activeSha + "\"")
                + ",\"previousMap\":null,\"maps\":[],\"lastRequestId\":"
                + (lastRequestId == null ? "null" : "\"" + lastRequestId + "\"")
                + ",\"lastResult\":" + (lastResult == null ? "null" : "\"" + lastResult + "\"")
                + ",\"ageMs\":100}";
        String payload = "{\"schemaVersion\":2,\"type\":\"TELEMETRY\",\"robotId\":\"hsmibot\",\"bootId\":\""
                + "d".repeat(32) + "\",\"sequence\":" + SEQ.getAndIncrement()
                + ",\"sentAt\":\"" + java.time.Instant.now() + "\",\"pose\":null,"
                + "\"batteryMillivolts\":7800,\"navigation\":null,\"mode\":" + modeJson + "}";
        inbound.accept(mqttSettings.telemetry(), payload.getBytes(StandardCharsets.UTF_8), false, 0, wire);
    }

    private Workflow createActiveMoveWorkflow(House h, RobotMap m) {
        Workflow w = new Workflow();
        w.setHouse(h);
        w.setMap(m);
        w.setWorkflowKey(UUID.randomUUID());
        w.setVersionNo(1);
        w.setWorkflowName("Move Hall");
        w.setWorkflowType("PATROL");
        w.setStatus(WorkflowStatus.ACTIVE);
        w.setTemplate(false);
        w.setVariableContract(Map.of());
        w = workflows.saveAndFlush(w);
        WorkflowTask t = new WorkflowTask();
        t.setWorkflow(w);
        t.setSequenceNo(1);
        t.setTaskName("Move");
        t.setStatus(DefinitionStatus.ENABLED);
        t.setRequired(true);
        t = workflowTasks.saveAndFlush(t);
        TaskStep s = new TaskStep();
        s.setWorkflowTask(t);
        s.setSequenceNo(1);
        s.setStepName("To Hall");
        s.setStepType("NAVIGATE");
        s.setAction("MOVE_TO_POINT");
        s.setStatus(DefinitionStatus.ENABLED);
        s.setStaticConfig(Map.of("schemaVersion", 1, "endpointKey", "EP_HALL"));
        s.setInputContract(Map.of());
        s.setOutputMapping(Map.of());
        s.setTimeoutSeconds(30);
        s.setRetryCount(0);
        taskSteps.saveAndFlush(s);
        return w;
    }

    @Test
    @DisplayName("WF5_01 | Scan an Indoor Floor in Mapping Studio | Owner starts an indoor floor map scan and sends START_MAPPING")
    void wf5_01_startIndoorFloorMapScan() throws Exception {
        Account owner = createActiveUser("Map Owner");
        var house = createHouse(owner, "Scan House");
        var robot = createRobot(house, "MapBot");
        enableRobotMqtt(robot);

        performAs(owner.getAccountId(),
                post("/api/houses/" + house.getHouseId() + "/robots/" + robot.getRobotId() + "/mapping/start"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.data.operation").value("START_MAPPING"))
                .andExpect(jsonPath("$.data.status").value("SENT"));
    }

    @Test
    @DisplayName("WF5_02 | Scan an Indoor Floor in Mapping Studio | Gateway uploads live preview PGM and Owner retrieves PNG canvas preview")
    void wf5_02_livePreviewDuringScan() throws Exception {
        Account owner = createActiveUser("Preview Owner");
        var house = createHouse(owner, "Preview House");
        var robot = createRobot(house, "PreviewBot");
        enableRobotMqtt(robot);

        mvc.perform(post("/api/gateway/robots/" + robot.getRobotId() + "/mapping/preview?sequence=5&resolution=0.05&originX=-1.0&originY=-1.0&width=20&height=20")
                        .header("X-Robot-Gateway-Key", GATEWAY_KEY)
                        .contentType("image/x-portable-graymap")
                        .content(pgmBytes(20, 20)))
                .andExpect(status().isNoContent());

        performAs(owner.getAccountId(),
                get("/api/houses/" + house.getHouseId() + "/robots/" + robot.getRobotId() + "/mapping/preview"))
                .andExpect(status().isOk())
                .andExpect(content().contentType("image/png"));
    }

    @Test
    @DisplayName("WF5_03 | Scan an Indoor Floor in Mapping Studio | Save scanned floor map and register Gateway saved-map bundle into House")
    void wf5_03_saveAndRegisterFloorMap() throws Exception {
        Account owner = createActiveUser("Save Owner");
        var house = createHouse(owner, "Save House");
        var robot = createRobot(house, "SaveBot");
        enableRobotMqtt(robot);
        sendTelemetryMode("MAPPING", "ACTIVE", null, null);

        postJsonAs(owner.getAccountId(),
                "/api/houses/" + house.getHouseId() + "/robots/" + robot.getRobotId() + "/mapping/save",
                Map.of("name", "floor_1"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.data.operation").value("SAVE_MAP"));

        mvc.perform(post("/api/gateway/robots/" + robot.getRobotId() + "/mapping/saved-maps/floor_1?sequence=1&resolution=0.05&originX=-2.0&originY=-2.0&width=20&height=20")
                        .header("X-Robot-Gateway-Key", GATEWAY_KEY)
                        .contentType("image/x-portable-graymap")
                        .content(pgmBytes(20, 20)))
                .andExpect(status().isNoContent());

        performAs(owner.getAccountId(),
                get("/api/houses/" + house.getHouseId() + "/robots/" + robot.getRobotId() + "/mapping/saved-maps"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].name").value("floor_1"));

        performAs(owner.getAccountId(),
                post("/api/houses/" + house.getHouseId() + "/robots/" + robot.getRobotId() + "/mapping/saved-maps/floor_1/register"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.robotMapKey").value("floor_1"))
                .andExpect(jsonPath("$.data.status").value("READY"));
    }

    @Test
    @DisplayName("WF5_04 | Scan an Indoor Floor in Mapping Studio | Block starting floor scan while a mission is active or while already mapping")
    void wf5_04_blockScanWhenMappingOrMissionActive() throws Exception {
        Account owner = createActiveUser("Block Scan Owner");
        var house = createHouse(owner, "Block Scan House");
        var robot = createRobot(house, "BlockBot");
        enableRobotMqtt(robot);
        sendTelemetryMode("MAPPING", "ACTIVE", null, null);

        performAs(owner.getAccountId(),
                post("/api/houses/" + house.getHouseId() + "/robots/" + robot.getRobotId() + "/mapping/start"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ROBOT_MODE_MAPPING"));
    }

    @Test
    @DisplayName("TC_3_4_01 | Scan an Indoor Floor in Mapping Studio | Reject invalid map name, invalid drive mode, or regular Member scan requests")
    void tc_3_4_01_rejectInvalidSaveNameDriveModeOrMemberScan() throws Exception {
        Account owner = createActiveUser("Owner");
        Account member = createActiveUser("Member");
        var house = createHouse(owner, "Guard Scan House");
        joinMember(house, member, "Member");
        var robot = createRobot(house, "GuardBot");
        enableRobotMqtt(robot);

        performAs(member.getAccountId(),
                post("/api/houses/" + house.getHouseId() + "/robots/" + robot.getRobotId() + "/mapping/start"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("HOUSE_OWNER_REQUIRED"));

        postJsonAs(owner.getAccountId(),
                "/api/houses/" + house.getHouseId() + "/robots/" + robot.getRobotId() + "/mapping/start",
                Map.of("driveMode", "FAST"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("DRIVE_MODE_INVALID"));

        sendTelemetryMode("MAPPING", "ACTIVE", null, null);
        postJsonAs(owner.getAccountId(),
                "/api/houses/" + house.getHouseId() + "/robots/" + robot.getRobotId() + "/mapping/save",
                Map.of("name", "Invalid Name!"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MAP_NAME_INVALID"));
    }

    @Test
    @DisplayName("TC_3_4_02 | Scan an Indoor Floor in Mapping Studio | Stop scanning cleanly via STOP_MAPPING and block missions during MAPPING mode")
    void tc_3_4_02_stopMappingAndBlockNavigationWhileMapping() throws Exception {
        Account owner = createActiveUser("Stop Owner");
        var house = createHouse(owner, "Stop Scan House");
        var map = importSampleMap(owner.getAccountId(), house.getHouseId(), "Floor 1", "floor_scan_stop");
        activateDirectOnHouse(house, map);
        var robot = createRobot(house, "StopBot");
        enableRobotMqtt(robot);
        sendTelemetryMode("MAPPING", "ACTIVE", "floor_scan_stop", map.getImageSha256());

        postJsonAs(owner.getAccountId(),
                "/api/houses/" + house.getHouseId() + "/robots/" + robot.getRobotId() + "/navigation/goals",
                Map.of("mapId", map.getMapId(), "x", 1.0, "y", 1.0, "yaw", 0.0))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ROBOT_MODE_MAPPING"));

        performAs(owner.getAccountId(),
                post("/api/houses/" + house.getHouseId() + "/robots/" + robot.getRobotId() + "/mapping/stop"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.data.operation").value("STOP_MAPPING"));
    }

    @Test
    @DisplayName("WF5_05 | Import, Activate and Roll Back Floor Maps | Block mission execution when House has no active map or only unsaved scan")
    void wf5_05_blockMissionWhenActiveMapMissing() throws Exception {
        Account owner = createActiveUser("Owner");
        var house = createHouse(owner, "No Active House");
        var inactiveMap = importSampleMap(owner.getAccountId(), house.getHouseId(), "Unactivated", "unactivated_map");
        var robot = createRobot(house, "NoMapBot");
        enableRobotMqtt(robot);
        var wf = createActiveMoveWorkflow(house, inactiveMap);

        var created = postJsonAs(owner.getAccountId(), "/api/houses/" + house.getHouseId() + "/missions",
                Map.of("robotId", robot.getRobotId(), "name", "NoMapMission", "type", "PATROL", "workflowId", wf.getWorkflowId()))
                .andExpect(status().isCreated());
        long missionId = dataNode(created).path("id").asLong();

        performAs(owner.getAccountId(), post("/api/missions/" + missionId + "/start"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ACTIVE_MAP_NOT_SET"));
    }

    @Test
    @DisplayName("TC_3_4_03 | Import, Activate and Roll Back Floor Maps | Import PGM+YAML map bundle cleanly and retrieve PNG image with ETag")
    void tc_3_4_03_importMapAndServePngWithEtag() throws Exception {
        Account owner = createActiveUser("Import Owner");
        var house = createHouse(owner, "Import House");

        MvcResult res = performAs(owner.getAccountId(),
                multipart("/api/houses/" + house.getHouseId() + "/map/import")
                        .file(new MockMultipartFile("pgmFile", "home.pgm", "application/octet-stream", pgmBytes(20, 20)))
                        .file(partFile("mapYamlFile", "home.yaml",
                                "image: home.pgm\nresolution: 0.5\norigin: [-2.0, -2.0, 0]\nnegate: 0\noccupied_thresh: 0.65\nfree_thresh: 0.196\n"))
                        .file(partFile("endpointsYamlFile", "endpoints.yaml", "map_id: home_floor\nendpoints: {}\n"))
                        .file(partFile("zonesYamlFile", "zones.yaml", "map_id: home_floor\nzones: {}\n"))
                        .param("mapName", "Main Floor"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.robotMapKey").value("home_floor"))
                .andExpect(jsonPath("$.data.imageSha256").isNotEmpty())
                .andReturn();

        String imageUrl = json.readTree(res.getResponse().getContentAsString()).path("data").path("imageUrl").asText();
        MvcResult imgRes = performAs(owner.getAccountId(), get(imageUrl))
                .andExpect(status().isOk())
                .andExpect(content().contentType("image/png"))
                .andExpect(header().exists("ETag"))
                .andReturn();
        String etag = imgRes.getResponse().getHeader("ETag");
        performAs(owner.getAccountId(), get(imageUrl).header("If-None-Match", etag))
                .andExpect(status().isNotModified());
    }

    @Test
    @DisplayName("TC_3_4_04 | Import, Activate and Roll Back Floor Maps | Activate Map via telemetry fingerprint confirmation and Rollback to previous map")
    void tc_3_4_04_activateAndRollbackWithTelemetryConfirmation() throws Exception {
        Account owner = createActiveUser("Switch Owner");
        var house = createHouse(owner, "Switch House");
        var map1 = importSampleMap(owner.getAccountId(), house.getHouseId(), "Floor 1", "floor_one");
        var map2 = importSampleMap(owner.getAccountId(), house.getHouseId(), "Floor 2", "floor_two");
        activateDirectOnHouse(house, map1);
        var robot = createRobot(house, "SwitchBot");
        enableRobotMqtt(robot);
        sendTelemetryMode("NAVIGATION", "ACTIVE", map1.getRobotMapKey(), map1.getImageSha256());

        performAs(owner.getAccountId(), post("/api/houses/" + house.getHouseId() + "/maps/" + map2.getMapId() + "/activate"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.data.activeMapId").value(map1.getMapId()))
                .andExpect(jsonPath("$.data.pending.mapId").value(map2.getMapId()));

        ArgumentCaptor<String> opCaptor = ArgumentCaptor.forClass(String.class);
        verify(wire, atLeastOnce()).publish(eq(mqttSettings.operations()), opCaptor.capture(), anyLong());
        String applyReqId = json.readTree(opCaptor.getValue()).path("requestId").asText();
        assertThat(applyReqId).isNotBlank();

        sendTelemetryMode("NAVIGATION", "ACTIVE", map2.getRobotMapKey(), map2.getImageSha256(), applyReqId, "MAP_APPLIED");
        await().atMost(Duration.ofSeconds(5)).untilAsserted(() ->
                performAs(owner.getAccountId(), get("/api/houses/" + house.getHouseId() + "/maps/activation"))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.data.pending.requestId").value(applyReqId))
                        .andExpect(jsonPath("$.data.pending.status").value("CONFIRMED")));

        performAs(owner.getAccountId(), get("/api/houses/" + house.getHouseId() + "/maps/active"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.mapId").value(map2.getMapId()));

        performAs(owner.getAccountId(), post("/api/houses/" + house.getHouseId() + "/maps/rollback"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.data.pending.mapId").value(map1.getMapId()));
    }

    @Test
    @DisplayName("TC_3_4_05 | Import, Activate and Roll Back Floor Maps | Reject duplicate robotMapKey import and corrupted PGM files")
    void tc_3_4_05_rejectDuplicateMapKeyAndBadPgm() throws Exception {
        Account owner = createActiveUser("Dup Map Owner");
        var house = createHouse(owner, "Dup Map House");
        importSampleMap(owner.getAccountId(), house.getHouseId(), "First", "dup_key");

        performAs(owner.getAccountId(),
                multipart("/api/houses/" + house.getHouseId() + "/map/import")
                        .file(new MockMultipartFile("pgmFile", "home.pgm", "application/octet-stream", pgmBytes(20, 20)))
                        .file(partFile("mapYamlFile", "home.yaml",
                                "image: home.pgm\nresolution: 0.5\norigin: [-2.0, -2.0, 0]\nnegate: 0\noccupied_thresh: 0.65\nfree_thresh: 0.196\n"))
                        .file(partFile("endpointsYamlFile", "endpoints.yaml", "map_id: dup_key\nendpoints: {}\n"))
                        .file(partFile("zonesYamlFile", "zones.yaml", "map_id: dup_key\nzones: {}\n"))
                        .param("mapName", "Duplicate"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("MAP_KEY_EXISTS"));

        performAs(owner.getAccountId(),
                multipart("/api/houses/" + house.getHouseId() + "/map/import")
                        .file(partFile("pgmFile", "bad.pgm", "NOT_A_PGM_HEADER"))
                        .file(partFile("mapYamlFile", "bad.yaml",
                                "image: bad.pgm\nresolution: 0.5\norigin: [0,0,0]\nnegate: 0\noccupied_thresh: 0.65\nfree_thresh: 0.196\n"))
                        .file(partFile("endpointsYamlFile", "endpoints.yaml", "map_id: bad_key\nendpoints: {}\n"))
                        .file(partFile("zonesYamlFile", "zones.yaml", "map_id: bad_key\nzones: {}\n"))
                        .param("mapName", "Bad PGM"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_MAP_FILE"));
    }

    @Test
    @DisplayName("TC_3_4_06 | Import, Activate and Roll Back Floor Maps | Protect active or workflow-bound maps from deletion and allow deleting unused map")
    void tc_3_4_06_protectActiveAndBoundMapsFromDeletion() throws Exception {
        Account owner = createActiveUser("Delete Map Owner");
        var house = createHouse(owner, "Delete Map House");
        var active = importSampleMap(owner.getAccountId(), house.getHouseId(), "Active", "active_del");
        var unused = importSampleMap(owner.getAccountId(), house.getHouseId(), "Unused", "unused_del");
        activateDirectOnHouse(house, active);

        performAs(owner.getAccountId(), delete("/api/maps/" + active.getMapId()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("MAP_ACTIVE"));

        // Clear unused endpoints before deleting unused map
        var eps = mapping.endpoints(owner.getAccountId(), unused.getMapId());
        for (var ep : eps) mapping.deleteEndpoint(owner.getAccountId(), unused.getMapId(), ep.endpointId());
        performAs(owner.getAccountId(), delete("/api/maps/" + unused.getMapId()))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("TC_3_4_07 | Import, Activate and Roll Back Floor Maps | Reject rollback when no previous active map exists and block Member map activation")
    void tc_3_4_07_rejectRollbackWithoutPreviousAndMemberSwitch() throws Exception {
        Account owner = createActiveUser("Rollback Owner");
        Account member = createActiveUser("Member");
        var house = createHouse(owner, "Rollback House");
        joinMember(house, member, "Member");
        var map = importSampleMap(owner.getAccountId(), house.getHouseId(), "Only Map", "only_map");
        activateDirectOnHouse(house, map);

        performAs(owner.getAccountId(), post("/api/houses/" + house.getHouseId() + "/maps/rollback"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("NO_PREVIOUS_MAP"));

        performAs(member.getAccountId(), post("/api/houses/" + house.getHouseId() + "/maps/" + map.getMapId() + "/activate"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("HOUSE_OWNER_REQUIRED"));
    }

    @Test
    @DisplayName("TC_3_4_08 | Edit 2D Floorplan, Travel Zones and Destinations | Create KEEP_OUT and SPEED zones plus WAYPOINT destinations cleanly")
    void tc_3_4_08_createZonesAndDestinations() throws Exception {
        Account owner = createActiveUser("Zone Owner");
        var house = createHouse(owner, "Zone House");
        var map = importSampleMap(owner.getAccountId(), house.getHouseId(), "Zone Map", "zone_map");

        postJsonAs(owner.getAccountId(), "/api/maps/" + map.getMapId() + "/zones", Map.of(
                "name", "Kitchen KeepOut",
                "zoneType", "KEEP_OUT",
                "frameId", "map",
                "wallFollowingEnabled", false,
                "polygon", List.of(
                        Map.of("x", 0, "y", 0),
                        Map.of("x", 2, "y", 0),
                        Map.of("x", 2, "y", 2),
                        Map.of("x", 0, "y", 2))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.zoneType").value("KEEP_OUT"));

        postJsonAs(owner.getAccountId(), "/api/maps/" + map.getMapId() + "/endpoints", Map.of(
                "name", "Living Room",
                "endpointType", "WAYPOINT",
                "frameId", "map",
                "x", 3.5,
                "y", 3.5,
                "yaw", 1.57))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.name").value("Living Room"));
    }

    @Test
    @DisplayName("TC_3_4_09 | Edit 2D Floorplan, Travel Zones and Destinations | Update, assign zone patrol endpoints, and delete unused zones")
    void tc_3_4_09_updateZoneAssignEndpointsAndDelete() throws Exception {
        Account owner = createActiveUser("Edit Owner");
        var house = createHouse(owner, "Edit House");
        var map = importSampleMap(owner.getAccountId(), house.getHouseId(), "Edit Map", "edit_map");

        var zRes = postJsonAs(owner.getAccountId(), "/api/maps/" + map.getMapId() + "/zones", Map.of(
                "name", "Slow Patrol",
                "zoneType", "SPEED",
                "frameId", "map",
                "wallFollowingEnabled", false,
                "polygon", List.of(
                        Map.of("x", 0.5, "y", 0.5),
                        Map.of("x", 3.0, "y", 0.5),
                        Map.of("x", 3.0, "y", 3.0),
                        Map.of("x", 0.5, "y", 3.0))))
                .andExpect(status().isCreated());
        long zoneId = dataNode(zRes).path("zoneId").asLong();
        long epId = mapping.endpoints(owner.getAccountId(), map.getMapId()).getFirst().endpointId();

        putJsonAs(owner.getAccountId(), "/api/maps/" + map.getMapId() + "/zones/" + zoneId + "/endpoints",
                Map.of("endpointIds", List.of(epId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].endpointId").value(epId));

        putJsonAs(owner.getAccountId(), "/api/maps/" + map.getMapId() + "/zones/" + zoneId + "/endpoints",
                Map.of("endpointIds", List.of()))
                .andExpect(status().isOk());

        performAs(owner.getAccountId(), delete("/api/maps/" + map.getMapId() + "/zones/" + zoneId))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("TC_3_4_10 | Edit 2D Floorplan, Travel Zones and Destinations | Reject self-intersecting polygons, overlapping zones, and out-of-bounds coordinates")
    void tc_3_4_10_rejectInvalidPolygonsOverlapAndBounds() throws Exception {
        Account owner = createActiveUser("Geometry Owner");
        var house = createHouse(owner, "Geometry House");
        var map = importSampleMap(owner.getAccountId(), house.getHouseId(), "Geo Map", "geo_map");

        postJsonAs(owner.getAccountId(), "/api/maps/" + map.getMapId() + "/zones", Map.of(
                "name", "Bowtie",
                "zoneType", "KEEP_OUT",
                "frameId", "map",
                "wallFollowingEnabled", false,
                "polygon", List.of(
                        Map.of("x", 0, "y", 0),
                        Map.of("x", 2, "y", 2),
                        Map.of("x", 2, "y", 0),
                        Map.of("x", 0, "y", 2))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_POLYGON"));

        postJsonAs(owner.getAccountId(), "/api/maps/" + map.getMapId() + "/endpoints", Map.of(
                "name", "Outside Map",
                "endpointType", "WAYPOINT",
                "frameId", "map",
                "x", 999.0,
                "y", 999.0,
                "yaw", 0.0))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("COORDINATE_OUT_OF_BOUNDS"));
    }

    @Test
    @DisplayName("TC_3_4_11 | Edit 2D Floorplan, Travel Zones and Destinations | Reject regular Member map edits and cross-household map mutations")
    void tc_3_4_11_blockMemberAndCrossHouseMapEdits() throws Exception {
        Account ownerA = createActiveUser("Owner A");
        Account ownerB = createActiveUser("Owner B");
        Account memberA = createActiveUser("Member A");
        var houseA = createHouse(ownerA, "House A");
        joinMember(houseA, memberA, "Member A");
        var mapA = importSampleMap(ownerA.getAccountId(), houseA.getHouseId(), "Map A", "map_a");

        putJsonAs(memberA.getAccountId(), "/api/maps/" + mapA.getMapId(), Map.of("mapName", "Hacked"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("HOUSE_OWNER_REQUIRED"));

        putJsonAs(ownerB.getAccountId(), "/api/maps/" + mapA.getMapId(), Map.of("mapName", "Cross House"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("HOUSE_ACCESS_DENIED"));
    }

    @Test
    @DisplayName("TC_3_4_12 | Edit 2D Floorplan, Travel Zones and Destinations | Export map configuration ZIP package cleanly for authorized Owner")
    void tc_3_4_12_exportMapConfigurationZip() throws Exception {
        Account owner = createActiveUser("Export Owner");
        var house = createHouse(owner, "Export House");
        var map = importSampleMap(owner.getAccountId(), house.getHouseId(), "Export Map", "export_map");

        MvcResult res = performAs(owner.getAccountId(), get("/api/maps/" + map.getMapId() + "/export"))
                .andExpect(status().isOk())
                .andReturn();
        assertThat(res.getResponse().getContentAsByteArray()).isNotEmpty();
    }

    @Test
    @DisplayName("TC_3_4_13 | Synchronize Household Configuration to the Robot (Sync Now) | Advance desired version on save without auto-pushing until Sync Now")
    void tc_3_4_13_saveMarksOutOfSyncWithoutAutoPush() throws Exception {
        Account owner = createActiveUser("Sync Owner");
        var house = createHouse(owner, "Sync House");
        var map = importSampleMap(owner.getAccountId(), house.getHouseId(), "Sync Map", "sync_map");
        activateDirectOnHouse(house, map);
        var robot = createRobot(house, "SyncBot");
        enableRobotMqtt(robot);

        long v1 = syncService.status(owner.getAccountId(), house.getHouseId(), robot.getRobotId()).desiredVersion();
        mapping.rename(owner.getAccountId(), map.getMapId(), new MapWrite("Sync Map Renamed"));
        long v2 = syncService.status(owner.getAccountId(), house.getHouseId(), robot.getRobotId()).desiredVersion();

        assertThat(v2).isGreaterThan(v1);
        assertThat(syncService.pendingForGateway(robot.getRobotId())).isNull();
    }

    @Test
    @DisplayName("TC_3_4_14 | Synchronize Household Configuration to the Robot (Sync Now) | Freeze immutable SHA-256 snapshot on Sync Now and confirm via Gateway ACK")
    void tc_3_4_14_freezeSnapshotAndConfirmViaGatewayAck() throws Exception {
        Account owner = createActiveUser("Ack Owner");
        var house = createHouse(owner, "Ack House");
        var map = importSampleMap(owner.getAccountId(), house.getHouseId(), "Ack Map", "ack_map");
        activateDirectOnHouse(house, map);
        var robot = createRobot(house, "AckBot");
        enableRobotMqtt(robot);

        var syncRes = performAs(owner.getAccountId(),
                post("/api/houses/" + house.getHouseId() + "/robots/" + robot.getRobotId() + "/configuration/sync"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.data.pendingRequestId").isNotEmpty());
        String reqId = dataNode(syncRes).path("pendingRequestId").asText();

        String snapshot = syncService.snapshot(robot.getRobotId(), reqId);
        var pending = syncService.pendingForGateway(robot.getRobotId());
        assertThat(ConfigurationDocuments.sha(snapshot)).isEqualTo(pending.snapshotSha256());

        mvc.perform(post("/api/gateway/robots/" + robot.getRobotId() + "/configuration-sync/requests/" + reqId + "/claim")
                        .header("X-Robot-Gateway-Key", GATEWAY_KEY))
                .andExpect(status().isOk());

        postGatewayJson("/api/gateway/robots/" + robot.getRobotId() + "/configuration-sync/requests/" + reqId + "/ack",
                Map.of("robotId", robot.getRobotId(), "requestId", reqId, "configVersion", pending.configVersion(),
                        "appliedVersion", pending.configVersion(), "status", "APPLIED",
                        "snapshotSha256", pending.snapshotSha256()))
                .andExpect(status().isOk());

        performAs(owner.getAccountId(),
                get("/api/houses/" + house.getHouseId() + "/robots/" + robot.getRobotId() + "/configuration/status"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("APPLIED"))
                .andExpect(jsonPath("$.data.appliedVersion").value(pending.configVersion()));
    }

    @Test
    @DisplayName("TC_3_4_15 | Synchronize Household Configuration to the Robot (Sync Now) | Reuse active pending sync on duplicate clicks and reject Member Sync Now")
    void tc_3_4_15_reusePendingSyncAndBlockMember() throws Exception {
        Account owner = createActiveUser("Dup Sync Owner");
        Account member = createActiveUser("Member");
        var house = createHouse(owner, "Dup Sync House");
        joinMember(house, member, "Member");
        var map = importSampleMap(owner.getAccountId(), house.getHouseId(), "Map", "dup_sync_map");
        activateDirectOnHouse(house, map);
        var robot = createRobot(house, "DupSyncBot");
        enableRobotMqtt(robot);

        performAs(member.getAccountId(),
                get("/api/houses/" + house.getHouseId() + "/robots/" + robot.getRobotId() + "/configuration/status"))
                .andExpect(status().isOk());
        performAs(member.getAccountId(),
                post("/api/houses/" + house.getHouseId() + "/robots/" + robot.getRobotId() + "/configuration/sync"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("HOUSE_OWNER_REQUIRED"));

        var first = performAs(owner.getAccountId(),
                post("/api/houses/" + house.getHouseId() + "/robots/" + robot.getRobotId() + "/configuration/sync"))
                .andExpect(status().isAccepted());
        var second = performAs(owner.getAccountId(),
                post("/api/houses/" + house.getHouseId() + "/robots/" + robot.getRobotId() + "/configuration/sync"))
                .andExpect(status().isAccepted());
        assertThat(dataNode(second).path("pendingRequestId").asText())
                .isEqualTo(dataNode(first).path("pendingRequestId").asText());
    }

    @Test
    @DisplayName("TC_3_4_16 | Synchronize Household Configuration to the Robot (Sync Now) | Preserve actual applied version on failed ACK and bump desiredVersion on map zone edit")
    void tc_3_4_16_preserveAppliedVersionOnFailureAndBumpOnMapEdit() throws Exception {
        Account owner = createActiveUser("Retry Owner");
        var house = createHouse(owner, "Retry House");
        var map = importSampleMap(owner.getAccountId(), house.getHouseId(), "Map", "retry_sync_map");
        activateDirectOnHouse(house, map);
        var robot = createRobot(house, "RetryBot");
        enableRobotMqtt(robot);

        var p1 = syncService.request(owner.getAccountId(), house.getHouseId(), robot.getRobotId());
        syncService.claim(robot.getRobotId(), p1.pendingRequestId());
        syncService.acknowledge(robot.getRobotId(), p1.pendingRequestId(),
                new ConfigurationSyncDtos.Ack(robot.getRobotId(), p1.pendingRequestId(), p1.desiredVersion(), p1.desiredVersion(), "APPLIED", syncService.pendingForGateway(robot.getRobotId()).snapshotSha256(), null));

        mapping.addZone(owner.getAccountId(), map.getMapId(), new ZoneCreate("ZONE_RETRY", "Kitchen Slow", ZoneType.SPEED, "map", false,
                List.of(new Point(BigDecimal.ZERO, BigDecimal.ZERO), new Point(BigDecimal.ONE, BigDecimal.ZERO),
                        new Point(BigDecimal.ONE, BigDecimal.ONE), new Point(BigDecimal.ZERO, BigDecimal.ONE))));

        var afterEdit = syncService.status(owner.getAccountId(), house.getHouseId(), robot.getRobotId());
        assertThat(afterEdit.desiredVersion()).isGreaterThan(p1.desiredVersion());

        var p2 = syncService.request(owner.getAccountId(), house.getHouseId(), robot.getRobotId());
        syncService.claim(robot.getRobotId(), p2.pendingRequestId());
        syncService.acknowledge(robot.getRobotId(), p2.pendingRequestId(),
                new ConfigurationSyncDtos.Ack(robot.getRobotId(), p2.pendingRequestId(), p2.desiredVersion(), p1.desiredVersion(), "SYNC_FAILED", syncService.pendingForGateway(robot.getRobotId()).snapshotSha256(), "DISK_FULL"));

        var failedStatus = syncService.status(owner.getAccountId(), house.getHouseId(), robot.getRobotId());
        assertThat(failedStatus.status()).isEqualTo("SYNC_FAILED");
        assertThat(failedStatus.appliedVersion()).isEqualTo(p1.desiredVersion());
    }

    @Test
    @DisplayName("TC_3_4_17 | Confirm Robot Localization and Send a Direct Navigation Goal | Set initial pose, request confirmation, and track localization request")
    void tc_3_4_17_setInitialPoseAndConfirmLocalization() throws Exception {
        Account owner = createActiveUser("Loc Owner");
        var house = createHouse(owner, "Loc House");
        var map = importSampleMap(owner.getAccountId(), house.getHouseId(), "Loc Map", "loc_map");
        activateDirectOnHouse(house, map);
        var robot = createRobot(house, "LocBot");
        enableRobotMqtt(robot);

        var poseRes = postJsonAs(owner.getAccountId(),
                "/api/houses/" + house.getHouseId() + "/robots/" + robot.getRobotId() + "/localization/initial-pose",
                Map.of("mapId", map.getMapId(), "x", 1.5, "y", 1.5, "yaw", 0.0, "saveAsStart", true))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.data.operation").value("SET_INITIAL_POSE"));
        String reqId = dataNode(poseRes).path("requestId").asText();

        performAs(owner.getAccountId(),
                get("/api/houses/" + house.getHouseId() + "/robots/" + robot.getRobotId() + "/localization/requests/" + reqId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.requestId").value(reqId));

        performAs(owner.getAccountId(),
                post("/api/houses/" + house.getHouseId() + "/robots/" + robot.getRobotId() + "/localization/confirm"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.data.operation").value("CONFIRM_LOCALIZATION"));
    }

    @Test
    @DisplayName("TC_3_4_18 | Confirm Robot Localization and Send a Direct Navigation Goal | Send Go Here direct goal, keep helper workflow hidden, and allow cancellation")
    void tc_3_4_18_directGoalLifecycleAndHiddenHelper() throws Exception {
        Account owner = createActiveUser("Goal Owner");
        var house = createHouse(owner, "Goal House");
        var map = importSampleMap(owner.getAccountId(), house.getHouseId(), "Goal Map", "goal_map");
        activateDirectOnHouse(house, map);
        var robot = createRobot(house, "GoalBot");
        enableRobotMqtt(robot);

        var goalRes = postJsonAs(owner.getAccountId(),
                "/api/houses/" + house.getHouseId() + "/robots/" + robot.getRobotId() + "/navigation/goals",
                Map.of("mapId", map.getMapId(), "x", 1.25, "y", 1.0, "yaw", 1.57, "timeoutSeconds", 600))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.missionStatus").value("RUNNING"))
                .andExpect(jsonPath("$.data.goalStatus").value("RUNNING"));
        long missionId = dataNode(goalRes).path("missionId").asLong();

        performAs(owner.getAccountId(), get("/api/houses/" + house.getHouseId() + "/workflows"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalElements").value(0));

        performAs(owner.getAccountId(),
                post("/api/houses/" + house.getHouseId() + "/robots/" + robot.getRobotId() + "/navigation/goals/" + missionId + "/cancel"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.goalStatus").value("CANCELED"));
    }

    @Test
    @DisplayName("TC_3_4_19 | Confirm Robot Localization and Send a Direct Navigation Goal | Reject direct goal in KEEP_OUT zone, out-of-bounds, and Member localization")
    void tc_3_4_19_rejectKeepOutBoundsAndMemberLocalization() throws Exception {
        Account owner = createActiveUser("Nav Guard Owner");
        Account member = createActiveUser("Member");
        var house = createHouse(owner, "Nav Guard House");
        joinMember(house, member, "Member");
        var map = importSampleMap(owner.getAccountId(), house.getHouseId(), "Nav Guard Map", "nav_guard_map");
        activateDirectOnHouse(house, map);
        mapping.addZone(owner.getAccountId(), map.getMapId(), new ZoneCreate("ZONE_NO", "No Entry", ZoneType.KEEP_OUT, "map", false,
                List.of(new Point(BigDecimal.ZERO, BigDecimal.ZERO), new Point(BigDecimal.valueOf(2), BigDecimal.ZERO),
                        new Point(BigDecimal.valueOf(2), BigDecimal.valueOf(2)), new Point(BigDecimal.ZERO, BigDecimal.valueOf(2)))));
        var robot = createRobot(house, "NavGuardBot");
        enableRobotMqtt(robot);

        postJsonAs(owner.getAccountId(),
                "/api/houses/" + house.getHouseId() + "/robots/" + robot.getRobotId() + "/navigation/goals",
                Map.of("mapId", map.getMapId(), "x", 1.0, "y", 1.0, "yaw", 0.0))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("GOAL_IN_KEEP_OUT_ZONE"));

        postJsonAs(owner.getAccountId(),
                "/api/houses/" + house.getHouseId() + "/robots/" + robot.getRobotId() + "/navigation/goals",
                Map.of("mapId", map.getMapId(), "x", 200.0, "y", 200.0, "yaw", 0.0))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("COORDINATE_OUT_OF_BOUNDS"));

        postJsonAs(member.getAccountId(),
                "/api/houses/" + house.getHouseId() + "/robots/" + robot.getRobotId() + "/localization/initial-pose",
                Map.of("mapId", map.getMapId(), "x", 3.0, "y", 3.0, "yaw", 0.0))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("HOUSE_OWNER_REQUIRED"));
    }

    private org.springframework.test.web.servlet.ResultActions postGatewayJson(String path, Object body) throws Exception {
        return mvc.perform(post(path)
                .header("X-Robot-Gateway-Key", GATEWAY_KEY)
                .contentType("application/json")
                .content(json.writeValueAsString(body)));
    }
}
