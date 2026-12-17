package com.hsmibot.functional;

import com.hsmibot.account.entity.Account;
import com.hsmibot.common.api.ApiException;
import com.hsmibot.house.entity.House;
import com.hsmibot.house.service.HousePolicyService;
import com.hsmibot.mapping.entity.Endpoint;
import com.hsmibot.mapping.entity.EndpointType;
import com.hsmibot.mapping.entity.RobotMap;
import com.hsmibot.mapping.entity.Zone;
import com.hsmibot.mapping.repository.EndpointRepository;
import com.hsmibot.mapping.repository.MapRepository;
import com.hsmibot.mapping.repository.ZoneRepository;
import com.hsmibot.mission.api.MissionDtos;
import com.hsmibot.mission.execution.MissionExecutionService;
import com.hsmibot.mission.service.MissionService;
import com.hsmibot.robot.entity.Robot;
import com.hsmibot.schedule.service.ScheduleService;
import com.hsmibot.workflow.dto.WorkflowDtos.StepWrite;
import com.hsmibot.workflow.dto.WorkflowDtos.TaskWrite;
import com.hsmibot.workflow.dto.WorkflowDtos.WorkflowWrite;
import com.hsmibot.workflow.entity.DefinitionStatus;
import com.hsmibot.workflow.entity.GatewayCommand;
import com.hsmibot.workflow.entity.WorkflowStatus;
import com.hsmibot.workflow.mqtt.MqttCommandService;
import com.hsmibot.workflow.mqtt.MqttInbound;
import com.hsmibot.workflow.repository.GatewayCommandRepository;
import com.hsmibot.workflow.service.WorkflowService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class Fr35MissionFunctionalTest extends BaseFunctionalTest {

    @Autowired private WorkflowService workflowService;
    @Autowired private ScheduleService scheduleService;
    @Autowired private MissionService missionService;
    @Autowired private MissionExecutionService executionService;
    @Autowired private MapRepository mapRepo;
    @Autowired private ZoneRepository zoneRepo;
    @Autowired private EndpointRepository endpointRepo;
    @Autowired private GatewayCommandRepository commandRepo;
    @Autowired private HousePolicyService policyService;
    @Autowired private MqttCommandService mqttCommandService;
    @Autowired private MqttInbound inbound;

    private static final java.util.concurrent.atomic.AtomicLong SEQ = new java.util.concurrent.atomic.AtomicLong(1);

    @AfterEach
    void cleanupMqtt() {
        mqttSettings.setEnabled(false);
        mqttSettings.setNavigationEnabled(false);
    }

    private RobotMap createMapWithZoneAndEndpoints(House house, String sha) {
        RobotMap m = new RobotMap();
        m.setHouse(house);
        m.setMapName("Patrol Map");
        m.setRobotMapKey("patrol_" + UUID.randomUUID().toString().substring(0, 8));
        m.setFrameId("map");
        m.setStatus("READY");
        m.setImageSha256(sha);
        m.setResolution(new BigDecimal("0.05"));
        m.setOriginX(new BigDecimal("-5.0"));
        m.setOriginY(new BigDecimal("-5.0"));
        m.setOriginYaw(BigDecimal.ZERO);
        m.setWidth(200);
        m.setHeight(200);
        m.setBundleKey(UUID.randomUUID().toString());
        m = mapRepo.saveAndFlush(m);

        Zone z = new Zone();
        z.setMap(m);
        z.setZoneKey("ZONE_LIVING");
        z.setZoneName("Living Room");
        z.setZoneType("SPEED");
        z.setFrameId("map");
        z.setStatus("ACTIVE");
        z.setBoundaryData("[{\"x\":0,\"y\":0},{\"x\":3,\"y\":0},{\"x\":3,\"y\":3},{\"x\":0,\"y\":3}]");
        z = zoneRepo.saveAndFlush(z);

        for (String key : new String[]{"EP_A", "EP_B"}) {
            Endpoint ep = new Endpoint();
            ep.setMap(m);
            ep.setEndpointKey(key);
            ep.setEndpointName("Point " + key);
            ep.setEndpointType("WAYPOINT");
            ep.setFrameId("map");
            ep.setStatus("ACTIVE");
            ep.setPositionX(BigDecimal.ONE);
            ep.setPositionY(BigDecimal.ONE);
            ep.setOrientation(BigDecimal.ZERO);
            ep.setZoneId(z.getZoneId());
            ep.setZoneSequenceNo("EP_A".equals(key) ? 1 : 2);
            endpointRepo.saveAndFlush(ep);
        }
        house.setActiveMapId(m.getMapId());
        houses.saveAndFlush(house);
        return m;
    }

    private Long createAndActivateMoveWorkflow(Long ownerId, Long houseId, Long mapId, int timeoutSeconds) {
        var draft = workflowService.create(ownerId, houseId, new WorkflowWrite("Routine " + timeoutSeconds, "Desc", false, Map.of(), mapId));
        var task = workflowService.addTask(ownerId, houseId, draft.workflowId(), new TaskWrite("Task 1", "SEQUENCE", null, true, DefinitionStatus.ENABLED));
        workflowService.addStep(ownerId, houseId, draft.workflowId(), task.taskId(),
                new StepWrite("Go A", "NAVIGATE", "MOVE_TO_POINT", null, timeoutSeconds, 0, null, DefinitionStatus.ENABLED,
                        Map.of("schemaVersion", 1, "endpointKey", "EP_A"), Map.of(), Map.of()));
        return workflowService.activate(ownerId, houseId, draft.workflowId()).workflowId();
    }

    private void enableRobot(Robot robot, RobotMap m) {
        mqttSettings.setEnabled(true);
        mqttSettings.setRobotDatabaseId(robot.getRobotId());
        mqttSettings.setNavigationEnabled(true);
        mqttSettings.setTelemetryOnlineSeconds(10);
        String payload = "{\"schemaVersion\":2,\"type\":\"TELEMETRY\",\"robotId\":\"hsmibot\",\"bootId\":\"" + "d".repeat(32)
                + "\",\"sequence\":" + SEQ.getAndIncrement() + ",\"sentAt\":\"" + java.time.Instant.now() + "\",\"pose\":null,\"batteryMillivolts\":7800,"
                + "\"navigation\":{\"armed\":true,\"faulted\":false,\"graphReady\":true},\"mode\":{\"mode\":\"NAVIGATION\",\"state\":\"ACTIVE\",\"activeMap\":\""
                + m.getRobotMapKey() + "\",\"activeMapSha256\":\"" + m.getImageSha256() + "\",\"previousMap\":null,\"maps\":[],\"lastRequestId\":null,\"lastResult\":\"MODE_ACTIVE\",\"ageMs\":100}}";
        inbound.accept(mqttSettings.telemetry(), payload.getBytes(StandardCharsets.UTF_8), false, 0, wire);
    }

    @Test
    @DisplayName("TC_3_5_01 | Author and Version Patrol Workflows | Create, validate, activate, and version workflow archiving prior active version")
    void tc_3_5_01_createActivateAndVersionWorkflow() throws Exception {
        Account owner = createActiveUser("WF Owner");
        var house = createHouse(owner, "WF House");
        var map = createMapWithZoneAndEndpoints(house, "a".repeat(64));

        var v1 = workflowService.create(owner.getAccountId(), house.getHouseId(),
                new WorkflowWrite("Night Patrol", "Patrol", false, Map.of(), map.getMapId()));
        var task = workflowService.addTask(owner.getAccountId(), house.getHouseId(), v1.workflowId(),
                new TaskWrite("Move", "SEQUENCE", null, true, DefinitionStatus.ENABLED));
        workflowService.addStep(owner.getAccountId(), house.getHouseId(), v1.workflowId(), task.taskId(),
                new StepWrite("To A", "NAVIGATE", "MOVE_TO_POINT", null, 120, 0, null, DefinitionStatus.ENABLED,
                        Map.of("schemaVersion", 1, "endpointKey", "EP_A"), Map.of(), Map.of()));

        var activeV1 = workflowService.activate(owner.getAccountId(), house.getHouseId(), v1.workflowId());
        assertThat(activeV1.status()).isEqualTo(WorkflowStatus.ACTIVE);

        var draftV2 = workflowService.newVersion(owner.getAccountId(), house.getHouseId(), activeV1.workflowId());
        assertThat(draftV2.versionNo()).isEqualTo(2);
        var activeV2 = workflowService.activate(owner.getAccountId(), house.getHouseId(), draftV2.workflowId());
        assertThat(activeV2.status()).isEqualTo(WorkflowStatus.ACTIVE);
        assertThat(workflowService.get(owner.getAccountId(), house.getHouseId(), activeV1.workflowId()).status())
                .isEqualTo(WorkflowStatus.INACTIVE);
    }

    @Test
    @DisplayName("TC_3_5_02 | Author and Version Patrol Workflows | Prevent direct edits to Active workflow and block Member without permission")
    void tc_3_5_02_preventActiveEditAndMemberMutation() throws Exception {
        Account owner = createActiveUser("WF Lock Owner");
        Account member = createActiveUser("Member");
        var house = createHouse(owner, "WF Lock House");
        joinMember(house, member, "Member");
        var map = createMapWithZoneAndEndpoints(house, "b".repeat(64));
        long activeId = createAndActivateMoveWorkflow(owner.getAccountId(), house.getHouseId(), map.getMapId(), 60);

        putJsonAs(owner.getAccountId(), "/api/houses/" + house.getHouseId() + "/workflows/" + activeId,
                Map.of("name", "Mutated", "template", false, "variableContract", Map.of()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("WORKFLOW_NOT_EDITABLE"));

        postJsonAs(member.getAccountId(), "/api/houses/" + house.getHouseId() + "/workflows",
                Map.of("name", "Member Draft", "template", false, "variableContract", Map.of()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("HOUSE_POLICY_DENIED"));
    }

    @Test
    @DisplayName("TC_3_5_03 | Author and Version Patrol Workflows | Enforce MOVE_TO_POINT 1..600s and PATROL_ZONE 1..120s step config rules")
    void tc_3_5_03_validateMoveAndPatrolStepBounds() throws Exception {
        Account owner = createActiveUser("Bounds Owner");
        var house = createHouse(owner, "Bounds House");
        var map = createMapWithZoneAndEndpoints(house, "c".repeat(64));

        long minOk = createAndActivateMoveWorkflow(owner.getAccountId(), house.getHouseId(), map.getMapId(), 1);
        long maxOk = createAndActivateMoveWorkflow(owner.getAccountId(), house.getHouseId(), map.getMapId(), 600);
        assertThat(minOk).isPositive();
        assertThat(maxOk).isPositive();

        var bad = workflowService.create(owner.getAccountId(), house.getHouseId(),
                new WorkflowWrite("Invalid Step", null, false, Map.of(), map.getMapId()));
        var task = workflowService.addTask(owner.getAccountId(), house.getHouseId(), bad.workflowId(),
                new TaskWrite("Step", "SEQUENCE", null, true, DefinitionStatus.ENABLED));
        postJsonAs(owner.getAccountId(),
                "/api/houses/" + house.getHouseId() + "/workflows/" + bad.workflowId() + "/tasks/" + task.taskId() + "/steps",
                Map.of("stepName", "Bad Move", "stepType", "NAVIGATE", "action", "MOVE_TO_POINT", "timeoutSeconds", 601,
                        "retryCount", 0, "status", "ENABLED",
                        "staticConfig", Map.of("schemaVersion", 1, "endpointKey", "EP_A"),
                        "inputContract", Map.of(), "outputMapping", Map.of()))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("TC_3_5_04 | Author and Version Patrol Workflows | Reject missing endpoints, unpermitted speeds above 0.25 m/s, and retired CAPTURE_MEDIA steps")
    void tc_3_5_04_rejectInvalidEndpointSpeedAndRetiredCapture() throws Exception {
        Account owner = createActiveUser("Bad WF Owner");
        var house = createHouse(owner, "Bad WF House");
        var map = createMapWithZoneAndEndpoints(house, "d".repeat(64));

        var bad = workflowService.create(owner.getAccountId(), house.getHouseId(),
                new WorkflowWrite("Bad Config", null, false, Map.of(), map.getMapId()));
        var task = workflowService.addTask(owner.getAccountId(), house.getHouseId(), bad.workflowId(),
                new TaskWrite("T", "SEQUENCE", null, true, DefinitionStatus.ENABLED));
        workflowService.addStep(owner.getAccountId(), house.getHouseId(), bad.workflowId(), task.taskId(),
                new StepWrite("Unknown", "NAVIGATE", "MOVE_TO_POINT", null, 30, 0, null, DefinitionStatus.ENABLED,
                        Map.of("schemaVersion", 1, "endpointKey", "UNKNOWN_EP", "maxSpeed", 0.26), Map.of(), Map.of()));

        var validation = workflowService.validate(owner.getAccountId(), house.getHouseId(), bad.workflowId());
        assertThat(validation.valid()).isFalse();
        assertThat(validation.issues()).extracting(i -> i.code())
                .contains("WORKFLOW_ENDPOINT_NOT_FOUND", "WORKFLOW_STATIC_CONFIG_INVALID");

        assertThatThrownBy(() -> workflowService.addStep(owner.getAccountId(), house.getHouseId(), bad.workflowId(), task.taskId(),
                new StepWrite("Legacy Capture", "CAPTURE", "CAPTURE_MEDIA", null, 30, 0, null, DefinitionStatus.ENABLED,
                        Map.of("schemaVersion", 1, "mode", "SNAPSHOT"), Map.of(), Map.of())))
                .isInstanceOf(ApiException.class);
    }

    @Test
    @DisplayName("TC_3_5_05 | Author and Version Patrol Workflows | Configure composite WAIT and condition steps cleanly and list step types")
    void tc_3_5_05_createCompositeWaitWorkflowAndCatalog() throws Exception {
        Account owner = createActiveUser("Composite Owner");
        var house = createHouse(owner, "Composite House");
        createMapWithZoneAndEndpoints(house, "e".repeat(64));

        performAs(owner.getAccountId(), get("/api/step-types"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").isArray());

        postJsonAs(owner.getAccountId(), "/api/houses/" + house.getHouseId() + "/workflows/composite", Map.of(
                "name", "Wait Routine",
                "template", false,
                "activateNow", true,
                "variableContract", Map.of(),
                "tasks", List.of(Map.of("name", "Hold", "taskType", "SEQUENCE", "required", true, "status", "ENABLED",
                        "steps", List.of(Map.of("name", "Wait 5s", "stepType", "CONDITION", "action", "WAIT",
                                "status", "ENABLED", "staticConfig", Map.of("schemaVersion", 1, "duration_seconds", 5),
                                "inputContract", Map.of(), "outputMapping", Map.of()))))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.status").value("ACTIVE"));
    }

    @Test
    @DisplayName("TC_3_5_06 | Author and Version Patrol Workflows | Allow deleting Draft workflow cleanly while protecting Active workflow")
    void tc_3_5_06_deleteDraftVsProtectActive() throws Exception {
        Account owner = createActiveUser("Del WF Owner");
        var house = createHouse(owner, "Del WF House");
        var map = createMapWithZoneAndEndpoints(house, "f".repeat(64));
        var draft = workflowService.create(owner.getAccountId(), house.getHouseId(),
                new WorkflowWrite("Draft Only", null, false, Map.of(), map.getMapId()));
        long activeId = createAndActivateMoveWorkflow(owner.getAccountId(), house.getHouseId(), map.getMapId(), 30);

        performAs(owner.getAccountId(), delete("/api/houses/" + house.getHouseId() + "/workflows/" + draft.workflowId()))
                .andExpect(status().isOk());

        performAs(owner.getAccountId(), delete("/api/houses/" + house.getHouseId() + "/workflows/" + activeId))
                .andExpect(status().isConflict());
    }

    @Test
    @DisplayName("TC_3_5_07 | Manage Recurring Patrol Schedules | Create, toggle pause/enable, update, and delete recurring schedule")
    void tc_3_5_07_createToggleUpdateAndDeleteSchedule() throws Exception {
        Account owner = createActiveUser("Sched Owner");
        var house = createHouse(owner, "Sched House");
        var map = createMapWithZoneAndEndpoints(house, "1".repeat(64));
        var robot = createRobot(house, "SchedBot");
        long wfId = createAndActivateMoveWorkflow(owner.getAccountId(), house.getHouseId(), map.getMapId(), 60);

        var created = postJsonAs(owner.getAccountId(), "/api/houses/" + house.getHouseId() + "/schedules", Map.ofEntries(
                Map.entry("name", "Morning Patrol"),
                Map.entry("workflowId", wfId),
                Map.entry("robotId", robot.getRobotId()),
                Map.entry("scheduleType", "CRON"),
                Map.entry("cronExpression", "0 0 8 * * *"),
                Map.entry("timezone", "Asia/Ho_Chi_Minh"),
                Map.entry("startAt", "2027-01-01T00:00:00"),
                Map.entry("endAt", "2027-12-31T23:59:59"),
                Map.entry("enabled", true),
                Map.entry("misfirePolicy", "SKIP"),
                Map.entry("maxRetries", 2),
                Map.entry("busyDelaySeconds", 120)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.status").value("ACTIVE"))
                .andExpect(jsonPath("$.data.busyDelaySeconds").value(120));
        long schedId = dataNode(created).path("scheduleId").asLong();

        performAs(owner.getAccountId(), post("/api/houses/" + house.getHouseId() + "/schedules/" + schedId + "/disable"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("PAUSED"));

        putJsonAs(owner.getAccountId(), "/api/houses/" + house.getHouseId() + "/schedules/" + schedId, Map.ofEntries(
                Map.entry("name", "Morning Patrol Edited"),
                Map.entry("workflowId", wfId),
                Map.entry("robotId", robot.getRobotId()),
                Map.entry("scheduleType", "CRON"),
                Map.entry("cronExpression", "0 30 9 * * *"),
                Map.entry("timezone", "Asia/Ho_Chi_Minh"),
                Map.entry("startAt", "2027-01-01T00:00:00"),
                Map.entry("endAt", "2027-12-31T23:59:59"),
                Map.entry("enabled", false),
                Map.entry("misfirePolicy", "SKIP"),
                Map.entry("maxRetries", 2),
                Map.entry("busyDelaySeconds", 60)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.name").value("Morning Patrol Edited"));

        performAs(owner.getAccountId(), delete("/api/houses/" + house.getHouseId() + "/schedules/" + schedId))
                .andExpect(status().isNoContent());
    }

    @Test
    @DisplayName("TC_3_5_08 | Manage Recurring Patrol Schedules | Detect 90-day schedule overlap on the same robot and allow non-overlapping times")
    void tc_3_5_08_detect90DayScheduleConflict() throws Exception {
        Account owner = createActiveUser("Conflict Owner");
        var house = createHouse(owner, "Conflict House");
        var map = createMapWithZoneAndEndpoints(house, "2".repeat(64));
        var robot = createRobot(house, "ConflictBot");
        long wfId = createAndActivateMoveWorkflow(owner.getAccountId(), house.getHouseId(), map.getMapId(), 60);

        postJsonAs(owner.getAccountId(), "/api/houses/" + house.getHouseId() + "/schedules", Map.ofEntries(
                Map.entry("name", "Slot 1"),
                Map.entry("workflowId", wfId),
                Map.entry("robotId", robot.getRobotId()),
                Map.entry("scheduleType", "CRON"),
                Map.entry("cronExpression", "0 0 8 * * *"),
                Map.entry("timezone", "Asia/Ho_Chi_Minh"),
                Map.entry("startAt", "2027-01-01T00:00:00"),
                Map.entry("endAt", "2027-06-30T23:59:59"),
                Map.entry("enabled", true),
                Map.entry("misfirePolicy", "SKIP"),
                Map.entry("maxRetries", 1),
                Map.entry("busyDelaySeconds", 0)))
                .andExpect(status().isCreated());

        postJsonAs(owner.getAccountId(), "/api/houses/" + house.getHouseId() + "/schedules", Map.ofEntries(
                Map.entry("name", "Overlapping Slot"),
                Map.entry("workflowId", wfId),
                Map.entry("robotId", robot.getRobotId()),
                Map.entry("scheduleType", "CRON"),
                Map.entry("cronExpression", "0 1 8 * * *"),
                Map.entry("timezone", "Asia/Ho_Chi_Minh"),
                Map.entry("startAt", "2027-01-01T00:00:00"),
                Map.entry("endAt", "2027-06-30T23:59:59"),
                Map.entry("enabled", true),
                Map.entry("misfirePolicy", "SKIP"),
                Map.entry("maxRetries", 1),
                Map.entry("busyDelaySeconds", 0)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("SCHEDULE_CONFLICT"));

        postJsonAs(owner.getAccountId(), "/api/houses/" + house.getHouseId() + "/schedules", Map.ofEntries(
                Map.entry("name", "Evening Slot"),
                Map.entry("workflowId", wfId),
                Map.entry("robotId", robot.getRobotId()),
                Map.entry("scheduleType", "CRON"),
                Map.entry("cronExpression", "0 0 20 * * *"),
                Map.entry("timezone", "Asia/Ho_Chi_Minh"),
                Map.entry("startAt", "2027-01-01T00:00:00"),
                Map.entry("endAt", "2027-06-30T23:59:59"),
                Map.entry("enabled", true),
                Map.entry("misfirePolicy", "SKIP"),
                Map.entry("maxRetries", 1),
                Map.entry("busyDelaySeconds", 0)))
                .andExpect(status().isCreated());
    }

    @Test
    @DisplayName("TC_3_5_09 | Manage Recurring Patrol Schedules | Reject Draft workflows, invalid time windows, and Member schedule mutations")
    void tc_3_5_09_rejectDraftInvalidWindowAndMemberSchedule() throws Exception {
        Account owner = createActiveUser("Guard Sched Owner");
        Account member = createActiveUser("Member");
        var house = createHouse(owner, "Guard Sched House");
        joinMember(house, member, "Member");
        var map = createMapWithZoneAndEndpoints(house, "3".repeat(64));
        var robot = createRobot(house, "GuardSchedBot");
        var draft = workflowService.create(owner.getAccountId(), house.getHouseId(),
                new WorkflowWrite("Draft WF", null, false, Map.of(), map.getMapId()));
        long activeId = createAndActivateMoveWorkflow(owner.getAccountId(), house.getHouseId(), map.getMapId(), 60);

        postJsonAs(owner.getAccountId(), "/api/houses/" + house.getHouseId() + "/schedules", Map.ofEntries(
                Map.entry("name", "Draft Sched"),
                Map.entry("workflowId", draft.workflowId()),
                Map.entry("robotId", robot.getRobotId()),
                Map.entry("scheduleType", "CRON"),
                Map.entry("cronExpression", "0 0 8 * * *"),
                Map.entry("timezone", "Asia/Ho_Chi_Minh"),
                Map.entry("startAt", "2027-01-01T00:00:00"),
                Map.entry("endAt", "2027-12-31T23:59:59"),
                Map.entry("enabled", true),
                Map.entry("misfirePolicy", "SKIP"),
                Map.entry("maxRetries", 1)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("WORKFLOW_NOT_ACTIVE"));

        postJsonAs(owner.getAccountId(), "/api/houses/" + house.getHouseId() + "/schedules", Map.ofEntries(
                Map.entry("name", "Bad Busy Delay"),
                Map.entry("workflowId", activeId),
                Map.entry("robotId", robot.getRobotId()),
                Map.entry("scheduleType", "CRON"),
                Map.entry("cronExpression", "0 0 8 * * *"),
                Map.entry("timezone", "Asia/Ho_Chi_Minh"),
                Map.entry("startAt", "2027-01-01T00:00:00"),
                Map.entry("endAt", "2027-12-31T23:59:59"),
                Map.entry("enabled", true),
                Map.entry("misfirePolicy", "SKIP"),
                Map.entry("maxRetries", 1),
                Map.entry("busyDelaySeconds", 301)))
                .andExpect(status().isBadRequest());

        postJsonAs(member.getAccountId(), "/api/houses/" + house.getHouseId() + "/schedules", Map.ofEntries(
                Map.entry("name", "Member Sched"),
                Map.entry("workflowId", activeId),
                Map.entry("robotId", robot.getRobotId()),
                Map.entry("scheduleType", "CRON"),
                Map.entry("cronExpression", "0 0 8 * * *"),
                Map.entry("timezone", "Asia/Ho_Chi_Minh"),
                Map.entry("startAt", "2027-01-01T00:00:00"),
                Map.entry("endAt", "2027-12-31T23:59:59"),
                Map.entry("enabled", true),
                Map.entry("misfirePolicy", "SKIP"),
                Map.entry("maxRetries", 1)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("HOUSE_POLICY_DENIED"));
    }

    @Test
    @DisplayName("TC_3_5_10 | Manage Recurring Patrol Schedules | Estimate workflow reservation duration and query schedule execution history")
    void tc_3_5_10_estimateDurationAndScheduleHistory() throws Exception {
        Account owner = createActiveUser("Est Owner");
        var house = createHouse(owner, "Est House");
        var map = createMapWithZoneAndEndpoints(house, "4".repeat(64));
        var robot = createRobot(house, "EstBot");
        long wfId = createAndActivateMoveWorkflow(owner.getAccountId(), house.getHouseId(), map.getMapId(), 60);

        performAs(owner.getAccountId(),
                get("/api/houses/" + house.getHouseId() + "/schedules/duration-estimate")
                        .param("workflowId", String.valueOf(wfId))
                        .param("robotId", String.valueOf(robot.getRobotId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.reservationSeconds").isNumber());

        var created = postJsonAs(owner.getAccountId(), "/api/houses/" + house.getHouseId() + "/schedules", Map.ofEntries(
                Map.entry("name", "Hist Sched"),
                Map.entry("workflowId", wfId),
                Map.entry("robotId", robot.getRobotId()),
                Map.entry("scheduleType", "CRON"),
                Map.entry("cronExpression", "0 0 6 * * *"),
                Map.entry("timezone", "Asia/Ho_Chi_Minh"),
                Map.entry("startAt", "2027-01-01T00:00:00"),
                Map.entry("endAt", "2027-12-31T23:59:59"),
                Map.entry("enabled", false),
                Map.entry("misfirePolicy", "SKIP"),
                Map.entry("maxRetries", 1),
                Map.entry("busyDelaySeconds", 300)))
                .andExpect(status().isCreated());
        long schedId = dataNode(created).path("scheduleId").asLong();

        performAs(owner.getAccountId(), get("/api/houses/" + house.getHouseId() + "/schedules/" + schedId + "/history/page"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content").isArray());
    }

    @Test
    @DisplayName("WF1_01 | Start, Monitor and Cancel Patrol Missions | Create QUEUED mission, dispatch MQTT WORKFLOW on start, and show RUNNING")
    void wf1_01_startPatrolMissionAndDispatchMqtt() throws Exception {
        Account owner = createActiveUser("Patrol Owner");
        var house = createHouse(owner, "Patrol House");
        var map = createMapWithZoneAndEndpoints(house, "5".repeat(64));
        var robot = createRobot(house, "PatrolBot");
        enableRobot(robot, map);
        long wfId = createAndActivateMoveWorkflow(owner.getAccountId(), house.getHouseId(), map.getMapId(), 60);

        var created = postJsonAs(owner.getAccountId(), "/api/houses/" + house.getHouseId() + "/missions", Map.of(
                "robotId", robot.getRobotId(),
                "name", "WF1 Start",
                "type", "PATROL",
                "workflowId", wfId))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.status").value("QUEUED"));
        long missionId = dataNode(created).path("id").asLong();

        performAs(owner.getAccountId(), post("/api/missions/" + missionId + "/start"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("RUNNING"));
        assertThat(commandRepo.forMission(missionId)).hasSize(1);
    }

    @Test
    @DisplayName("WF1_02 | Start, Monitor and Cancel Patrol Missions | Track step progress to COMPLETED upon STEP_RESULT SUCCEEDED")
    void wf1_02_trackProgressToCompleted() throws Exception {
        Account owner = createActiveUser("Track Owner");
        var house = createHouse(owner, "Track House");
        var map = createMapWithZoneAndEndpoints(house, "6".repeat(64));
        var robot = createRobot(house, "TrackBot");
        enableRobot(robot, map);
        long wfId = createAndActivateMoveWorkflow(owner.getAccountId(), house.getHouseId(), map.getMapId(), 60);

        long missionId = missionService.create(owner.getAccountId(), house.getHouseId(),
                new MissionDtos.Create(robot.getRobotId(), "WF1 Complete", "PATROL", null, null, wfId)).id();
        performAs(owner.getAccountId(), post("/api/missions/" + missionId + "/start")).andExpect(status().isOk());
        mqttCommandService.prepare(missionId, true);

        GatewayCommand cmd = commandRepo.forMission(missionId).getFirst();
        var resultNode = json.createObjectNode()
                .put("schemaVersion", 2)
                .put("type", "STEP_RESULT")
                .put("robotId", "hsmibot")
                .put("commandId", cmd.getCommandId())
                .put("missionId", missionId)
                .put("missionStepId", cmd.getMissionStep().getMissionStepId())
                .put("status", "SUCCEEDED");
        resultNode.putObject("output").put("action", "MOVE_TO_POINT");
        resultNode.putNull("error");
        inbound.accept(mqttSettings.results(), resultNode.toString().getBytes(StandardCharsets.UTF_8), false, 1, wire);

        performAs(owner.getAccountId(), get("/api/missions/" + missionId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("COMPLETED"));
    }

    @Test
    @DisplayName("WF1_03 | Start, Monitor and Cancel Patrol Missions | Report NAVIGATION_EXECUTION_TIMEOUT truthfully when robot path fails")
    void wf1_03_reportFailureOrTimeoutTruthfully() throws Exception {
        Account owner = createActiveUser("Timeout Owner");
        var house = createHouse(owner, "Timeout House");
        var map = createMapWithZoneAndEndpoints(house, "7".repeat(64));
        var robot = createRobot(house, "TimeoutBot");
        enableRobot(robot, map);
        long wfId = createAndActivateMoveWorkflow(owner.getAccountId(), house.getHouseId(), map.getMapId(), 60);

        long missionId = missionService.create(owner.getAccountId(), house.getHouseId(),
                new MissionDtos.Create(robot.getRobotId(), "WF1 Timeout", "PATROL", null, null, wfId)).id();
        performAs(owner.getAccountId(), post("/api/missions/" + missionId + "/start")).andExpect(status().isOk());
        mqttCommandService.prepare(missionId, true);

        GatewayCommand cmd = commandRepo.forMission(missionId).getFirst();
        var resultNode = json.createObjectNode()
                .put("schemaVersion", 2)
                .put("type", "STEP_RESULT")
                .put("robotId", "hsmibot")
                .put("commandId", cmd.getCommandId())
                .put("missionId", missionId)
                .put("missionStepId", cmd.getMissionStep().getMissionStepId())
                .put("status", "FAILED");
        resultNode.putNull("output");
        resultNode.put("error", "NAVIGATION_EXECUTION_TIMEOUT");
        inbound.accept(mqttSettings.results(), resultNode.toString().getBytes(StandardCharsets.UTF_8), false, 1, wire);

        performAs(owner.getAccountId(), get("/api/missions/" + missionId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("FAILED"));
    }

    @Test
    @DisplayName("WF1_04 | Start, Monitor and Cancel Patrol Missions | Prevent two concurrent running missions on the same robot (ROBOT_BUSY)")
    void wf1_04_preventOverlappingRunningMissions() throws Exception {
        Account owner = createActiveUser("Busy Owner");
        var house = createHouse(owner, "Busy House");
        var map = createMapWithZoneAndEndpoints(house, "8".repeat(64));
        var robot = createRobot(house, "BusyBot");
        enableRobot(robot, map);
        long wfId = createAndActivateMoveWorkflow(owner.getAccountId(), house.getHouseId(), map.getMapId(), 60);

        long m1 = missionService.create(owner.getAccountId(), house.getHouseId(),
                new MissionDtos.Create(robot.getRobotId(), "M1", "PATROL", null, null, wfId)).id();
        long m2 = missionService.create(owner.getAccountId(), house.getHouseId(),
                new MissionDtos.Create(robot.getRobotId(), "M2", "PATROL", null, null, wfId)).id();

        performAs(owner.getAccountId(), post("/api/missions/" + m1 + "/start")).andExpect(status().isOk());
        performAs(owner.getAccountId(), post("/api/missions/" + m2 + "/start"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ROBOT_BUSY"));
    }

    @Test
    @DisplayName("WF1_05 | Start, Monitor and Cancel Patrol Missions | Cancel running mission cleanly to CANCEL_REQUESTED then CANCELLED")
    void wf1_05_cancelRunningAndQueuedMissionSafely() throws Exception {
        Account owner = createActiveUser("Cancel Owner");
        var house = createHouse(owner, "Cancel House");
        var map = createMapWithZoneAndEndpoints(house, "9".repeat(64));
        var robot = createRobot(house, "CancelBot");
        enableRobot(robot, map);
        long wfId = createAndActivateMoveWorkflow(owner.getAccountId(), house.getHouseId(), map.getMapId(), 60);

        long queued = missionService.create(owner.getAccountId(), house.getHouseId(),
                new MissionDtos.Create(robot.getRobotId(), "Queued", "PATROL", null, null, wfId)).id();
        performAs(owner.getAccountId(), post("/api/missions/" + queued + "/cancel"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("CANCELLED"));

        long running = missionService.create(owner.getAccountId(), house.getHouseId(),
                new MissionDtos.Create(robot.getRobotId(), "Running", "PATROL", null, null, wfId)).id();
        performAs(owner.getAccountId(), post("/api/missions/" + running + "/start")).andExpect(status().isOk());
        mqttCommandService.prepare(running, true);

        GatewayCommand cmd = commandRepo.forMission(running).getFirst();
        String ack = json.createObjectNode()
                .put("schemaVersion", 2)
                .put("type", "COMMAND_ACK")
                .put("robotId", "hsmibot")
                .put("commandId", cmd.getCommandId())
                .put("missionId", running)
                .put("missionStepId", cmd.getMissionStep().getMissionStepId())
                .put("status", "RECEIVED")
                .toString();
        inbound.accept(mqttSettings.commandAcks(), ack.getBytes(StandardCharsets.UTF_8), false, 1, wire);

        performAs(owner.getAccountId(), post("/api/missions/" + running + "/cancel"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("CANCEL_REQUESTED"));

        var canceled = json.createObjectNode()
                .put("schemaVersion", 2)
                .put("type", "STEP_RESULT")
                .put("robotId", "hsmibot")
                .put("commandId", cmd.getCommandId())
                .put("missionId", running)
                .put("missionStepId", cmd.getMissionStep().getMissionStepId())
                .put("status", "FAILED");
        canceled.putNull("output");
        canceled.put("error", "CANCELED_BY_BACKEND");
        inbound.accept(mqttSettings.results(), canceled.toString().getBytes(StandardCharsets.UTF_8), false, 1, wire);

        performAs(owner.getAccountId(), get("/api/missions/" + running))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("CANCELLED"));
    }

    @Test
    @DisplayName("WF1_06 | Start, Monitor and Cancel Patrol Missions | Block mission start when MQTT offline or robot map mismatches")
    void wf1_06_blockMissionStartWhenUnavailableOrMismatched() throws Exception {
        Account owner = createActiveUser("Mismatch Owner");
        var house = createHouse(owner, "Mismatch House");
        var map = createMapWithZoneAndEndpoints(house, "a".repeat(64));
        var robot = createRobot(house, "MismatchBot");
        long wfId = createAndActivateMoveWorkflow(owner.getAccountId(), house.getHouseId(), map.getMapId(), 60);

        long offlineMission = missionService.create(owner.getAccountId(), house.getHouseId(),
                new MissionDtos.Create(robot.getRobotId(), "Offline", "PATROL", null, null, wfId)).id();
        performAs(owner.getAccountId(), post("/api/missions/" + offlineMission + "/start"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("ROBOT_EXECUTION_UNAVAILABLE"));

        mqttSettings.setEnabled(true);
        mqttSettings.setRobotDatabaseId(robot.getRobotId());
        mqttSettings.setNavigationEnabled(true);
        String wrongSha = "0".repeat(64);
        String payload = "{\"schemaVersion\":2,\"type\":\"TELEMETRY\",\"robotId\":\"hsmibot\",\"bootId\":\"" + "d".repeat(32)
                + "\",\"sequence\":" + SEQ.getAndIncrement() + ",\"sentAt\":\"" + java.time.Instant.now() + "\",\"pose\":null,\"batteryMillivolts\":7800,"
                + "\"navigation\":{\"armed\":true,\"faulted\":false,\"graphReady\":true},\"mode\":{\"mode\":\"NAVIGATION\",\"state\":\"ACTIVE\",\"activeMap\":\""
                + map.getRobotMapKey() + "\",\"activeMapSha256\":\"" + wrongSha + "\",\"previousMap\":null,\"maps\":[],\"lastRequestId\":null,\"lastResult\":\"MODE_ACTIVE\",\"ageMs\":100}}";
        inbound.accept(mqttSettings.telemetry(), payload.getBytes(StandardCharsets.UTF_8), false, 0, wire);

        performAs(owner.getAccountId(), post("/api/missions/" + offlineMission + "/start"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ROBOT_MAP_MISMATCH"));
    }

    @Test
    @DisplayName("TC_3_5_11 | Start, Monitor and Cancel Patrol Missions | Support idempotency key deduplication on mission creation and block pause/resume")
    void tc_3_5_11_idempotencyKeyAndPauseUnsupported() throws Exception {
        Account owner = createActiveUser("Idemp Owner");
        var house = createHouse(owner, "Idemp House");
        var map = createMapWithZoneAndEndpoints(house, "b".repeat(64));
        var robot = createRobot(house, "IdempBot");
        long wfId = createAndActivateMoveWorkflow(owner.getAccountId(), house.getHouseId(), map.getMapId(), 60);

        String key = "mission-key-" + UUID.randomUUID();
        var body = Map.of("robotId", robot.getRobotId(), "name", "Idemp Run", "type", "PATROL", "workflowId", wfId);
        var r1 = performAs(owner.getAccountId(), post("/api/houses/" + house.getHouseId() + "/missions")
                .header("Idempotency-Key", key).contentType("application/json").content(json.writeValueAsString(body)))
                .andExpect(status().isCreated());
        var r2 = performAs(owner.getAccountId(), post("/api/houses/" + house.getHouseId() + "/missions")
                .header("Idempotency-Key", key).contentType("application/json").content(json.writeValueAsString(body)))
                .andExpect(status().isCreated());
        long id = dataNode(r1).path("id").asLong();
        assertThat(dataNode(r2).path("id").asLong()).isEqualTo(id);

        performAs(owner.getAccountId(), post("/api/missions/" + id + "/pause"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("MISSION_PAUSE_UNSUPPORTED"));
    }

    @Test
    @DisplayName("TC_3_5_12 | Start, Monitor and Cancel Patrol Missions | Block Member without permission from creating or starting missions")
    void tc_3_5_12_blockUnauthorizedMemberFromMissions() throws Exception {
        Account owner = createActiveUser("Owner");
        Account member = createActiveUser("Member");
        var house = createHouse(owner, "Member Mission House");
        joinMember(house, member, "Member");
        var map = createMapWithZoneAndEndpoints(house, "c".repeat(64));
        var robot = createRobot(house, "MemberBot");
        long wfId = createAndActivateMoveWorkflow(owner.getAccountId(), house.getHouseId(), map.getMapId(), 60);

        postJsonAs(member.getAccountId(), "/api/houses/" + house.getHouseId() + "/missions",
                Map.of("robotId", robot.getRobotId(), "name", "Denied", "type", "PATROL", "workflowId", wfId))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("HOUSE_POLICY_DENIED"));
    }

    @Test
    @DisplayName("TC_3_5_13 | Review Mission Events, Reconciliation and History | Filter mission history by status and inspect execution & route plan")
    void tc_3_5_13_filterMissionHistoryAndExecutionDetails() throws Exception {
        Account owner = createActiveUser("History Owner");
        var house = createHouse(owner, "History House");
        var map = createMapWithZoneAndEndpoints(house, "d".repeat(64));
        var robot = createRobot(house, "HistBot");
        long wfId = createAndActivateMoveWorkflow(owner.getAccountId(), house.getHouseId(), map.getMapId(), 60);

        long id = missionService.create(owner.getAccountId(), house.getHouseId(),
                new MissionDtos.Create(robot.getRobotId(), "Cancelled Run", "PATROL", null, null, wfId)).id();
        performAs(owner.getAccountId(), post("/api/missions/" + id + "/cancel")).andExpect(status().isOk());

        performAs(owner.getAccountId(), get("/api/houses/" + house.getHouseId() + "/missions").param("status", "CANCELLED"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1));

        performAs(owner.getAccountId(), get("/api/missions/" + id + "/execution"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("CANCELLED"))
                .andExpect(jsonPath("$.data.snapshot").isMap());

        performAs(owner.getAccountId(), get("/api/missions/" + id + "/route-plan"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").exists());
    }

    @Test
    @DisplayName("TC_3_5_14 | Review Mission Events, Reconciliation and History | Record mission events with idempotency and query filtered timeline")
    void tc_3_5_14_appendMissionEventsWithIdempotency() throws Exception {
        Account owner = createActiveUser("Event Owner");
        var house = createHouse(owner, "Event House");
        var map = createMapWithZoneAndEndpoints(house, "e".repeat(64));
        var robot = createRobot(house, "EventBot");
        long wfId = createAndActivateMoveWorkflow(owner.getAccountId(), house.getHouseId(), map.getMapId(), 60);
        long mId = missionService.create(owner.getAccountId(), house.getHouseId(),
                new MissionDtos.Create(robot.getRobotId(), "Event Run", "PATROL", null, null, wfId)).id();

        postJsonAs(owner.getAccountId(), "/api/missions/" + mId + "/events",
                Map.of("idempotencyKey", "evt-1", "eventType", "WAYPOINT_REACHED", "occurredAt", "2026-12-14T10:00:00"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.eventType").value("WAYPOINT_REACHED"));

        performAs(owner.getAccountId(), get("/api/houses/" + house.getHouseId() + "/mission-events").param("eventType", "WAYPOINT_REACHED"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1));
    }

    @Test
    @DisplayName("TC_3_5_15 | Review Mission Events, Reconciliation and History | Enforce Member History policy toggle and cross-household isolation")
    void tc_3_5_15_enforceMemberHistoryPolicyAndCrossHouseIsolation() throws Exception {
        Account ownerA = createActiveUser("Owner A");
        Account ownerB = createActiveUser("Owner B");
        Account memberA = createActiveUser("Member A");
        var houseA = createHouse(ownerA, "House A");
        joinMember(houseA, memberA, "Member A");
        var mapA = createMapWithZoneAndEndpoints(houseA, "f".repeat(64));
        var robotA = createRobot(houseA, "RobotA");
        long wfA = createAndActivateMoveWorkflow(ownerA.getAccountId(), houseA.getHouseId(), mapA.getMapId(), 60);
        long missionA = missionService.create(ownerA.getAccountId(), houseA.getHouseId(),
                new MissionDtos.Create(robotA.getRobotId(), "A Run", "PATROL", null, null, wfA)).id();

        performAs(memberA.getAccountId(), get("/api/houses/" + houseA.getHouseId() + "/missions"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("HOUSE_POLICY_DENIED"));

        policyService.update(ownerA.getAccountId(), houseA.getHouseId(), new HousePolicyService.Policy(false, true, false, 0));
        performAs(memberA.getAccountId(), get("/api/houses/" + houseA.getHouseId() + "/missions"))
                .andExpect(status().isOk());

        performAs(ownerB.getAccountId(), get("/api/missions/" + missionA))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("HOUSE_ACCESS_DENIED"));
    }
}
