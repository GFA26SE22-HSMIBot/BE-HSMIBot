package com.hsmibot.workflow;

import com.hsmibot.account.entity.Account;
import com.hsmibot.account.entity.AccountStatus;
import com.hsmibot.account.repository.AccountRepository;
import com.hsmibot.common.api.ApiException;
import com.hsmibot.house.dto.HouseDtos.HouseWrite;
import com.hsmibot.house.entity.HouseMember;
import com.hsmibot.house.entity.MemberRole;
import com.hsmibot.house.entity.MemberStatus;
import com.hsmibot.house.repository.HouseMemberRepository;
import com.hsmibot.house.repository.HouseRepository;
import com.hsmibot.house.service.HouseService;
import com.hsmibot.mapping.entity.Endpoint;
import com.hsmibot.mapping.entity.RobotMap;
import com.hsmibot.mapping.entity.Zone;
import com.hsmibot.mapping.repository.EndpointRepository;
import com.hsmibot.mapping.repository.MapRepository;
import com.hsmibot.mapping.repository.ZoneRepository;
import com.hsmibot.workflow.dto.WorkflowDtos.OrderWrite;
import com.hsmibot.workflow.dto.WorkflowDtos.StepWrite;
import com.hsmibot.workflow.dto.WorkflowDtos.TaskWrite;
import com.hsmibot.workflow.dto.WorkflowDtos.WorkflowWrite;
import com.hsmibot.workflow.entity.DefinitionStatus;
import com.hsmibot.workflow.entity.WorkflowStatus;
import com.hsmibot.workflow.service.WorkflowService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@ActiveProfiles("test")
class WorkflowIntegrationTest {
    @Autowired WorkflowService service;
    @Autowired AccountRepository accounts;
    @Autowired HouseService houses;
    @Autowired HouseRepository houseRepository;
    @Autowired HouseMemberRepository members;
    @Autowired MapRepository maps;
    @Autowired EndpointRepository endpoints;
    @Autowired ZoneRepository zones;

    Long ownerId;
    Long memberId;
    Long houseId;

    @BeforeEach
    void setup() {
        ownerId = account();
        memberId = account();
        houseId = houses.create(ownerId, new HouseWrite("Nhà workflow", null, null)).house().houseId();

        var member = new HouseMember();
        member.setHouse(houseRepository.findById(houseId).orElseThrow());
        member.setAccount(accounts.findById(memberId).orElseThrow());
        member.setRole(MemberRole.MEMBER);
        member.setDisplayName("Member");
        member.setStatus(MemberStatus.ACTIVE);
        member.setJoinedAt(LocalDateTime.now(ZoneOffset.UTC));
        member.setCreatedAt(LocalDateTime.now(ZoneOffset.UTC));
        members.saveAndFlush(member);
        mapping();
    }

    @Test
    void workflowIsHouseScopedAndOnlyOwnerCanMutate() {
        var created = service.create(ownerId, houseId, workflow("Tuần tra"));

        assertThat(created.houseId()).isEqualTo(houseId);
        assertThat(created.createdByAccountId()).isEqualTo(ownerId);
        assertThat(created.versionNo()).isEqualTo(1);
        assertThat(created.status()).isEqualTo(WorkflowStatus.DRAFT);
        fails(() -> service.create(memberId, houseId, workflow("Không được phép")), "HOUSE_OWNER_REQUIRED");
        fails(() -> service.get(memberId, houseId, created.workflowId()), "WORKFLOW_ACCESS_DENIED");
    }

    @Test
    void activatingNewVersionAtomicallyReplacesActiveVersionAndKeepsNewIds() {
        var first = validDraft();
        var activeV1 = service.activate(ownerId, houseId, first.workflowId());
        var draftV2 = service.newVersion(ownerId, houseId, activeV1.workflowId());

        assertThat(draftV2.workflowKey()).isEqualTo(activeV1.workflowKey());
        assertThat(draftV2.versionNo()).isEqualTo(2);
        assertThat(draftV2.previousWorkflowId()).isEqualTo(activeV1.workflowId());
        assertThat(draftV2.tasks().getFirst().taskId()).isNotEqualTo(activeV1.tasks().getFirst().taskId());
        assertThat(draftV2.tasks().getFirst().steps().getFirst().stepId())
            .isNotEqualTo(activeV1.tasks().getFirst().steps().getFirst().stepId());
        var copiedSteps = draftV2.tasks().getFirst().steps();
        @SuppressWarnings("unchecked")
        var copiedParameter = (Map<String, Object>) ((Map<String, Object>) copiedSteps.get(1).inputContract()
            .get("parameters")).get("origin");
        @SuppressWarnings("unchecked")
        var copiedSource = (Map<String, Object>) copiedParameter.get("source");
        assertThat(((Number) copiedSource.get("stepId")).longValue()).isEqualTo(copiedSteps.getFirst().stepId());

        var activeV2 = service.activate(ownerId, houseId, draftV2.workflowId());
        assertThat(activeV2.status()).isEqualTo(WorkflowStatus.ACTIVE);
        assertThat(service.get(ownerId, houseId, activeV1.workflowId()).status()).isEqualTo(WorkflowStatus.INACTIVE);
        assertThat(service.list(ownerId, houseId, WorkflowStatus.ACTIVE, 0, 20).items())
            .extracting(v -> v.workflowId()).containsExactly(activeV2.workflowId());
        fails(() -> service.update(ownerId, houseId, activeV2.workflowId(), workflow("Không sửa được")), "WORKFLOW_NOT_EDITABLE");
    }

    @Test
    void reorderRequiresTheCompleteIdSetAndUpdatesSequences() {
        var workflow = service.create(ownerId, houseId, workflow("Thứ tự"));
        var first = service.addTask(ownerId, houseId, workflow.workflowId(), task("Một"));
        var second = service.addTask(ownerId, houseId, workflow.workflowId(), task("Hai"));

        var reordered = service.reorderTasks(ownerId, houseId, workflow.workflowId(),
            new OrderWrite(List.of(second.taskId(), first.taskId())));
        assertThat(reordered.tasks()).extracting(t -> t.name()).containsExactly("Hai", "Một");
        assertThat(reordered.tasks()).extracting(t -> t.sequenceNo()).containsExactly(1, 2);
        fails(() -> service.reorderTasks(ownerId, houseId, workflow.workflowId(),
            new OrderWrite(List.of(first.taskId()))), "WORKFLOW_STEP_ORDER_INVALID");
    }

    @Test
    void activationValidatesNavigateConfigAgainstTheHouseMap() {
        var workflow = service.create(ownerId, houseId, workflow("Sai endpoint"));
        var task = service.addTask(ownerId, houseId, workflow.workflowId(), task("Điểm đến"));
        service.addStep(ownerId, houseId, workflow.workflowId(), task.taskId(),
            step("MOVE_TO_POINT", Map.of("schemaVersion", 1, "endpointKey", "UNKNOWN", "maxSpeed", 0.21)));

        var validation = service.validate(ownerId, houseId, workflow.workflowId());
        assertThat(validation.valid()).isFalse();
        assertThat(validation.issues()).extracting(i -> i.code())
            .contains("WORKFLOW_ENDPOINT_NOT_FOUND", "WORKFLOW_STATIC_CONFIG_INVALID");
        fails(() -> service.activate(ownerId, houseId, workflow.workflowId()), "WORKFLOW_VALIDATION_FAILED");
    }

    @Test
    void patrolZoneNeedsEndpointsInsideTheZoneAndNoLongerTakesAPathPattern() {
        var empty = new Zone();
        empty.setMap(maps.findByHouseHouseIdOrderByMapId(houseId).getFirst());
        empty.setZoneKey("ZONE_EMPTY");
        empty.setZoneName("Zone trống");
        empty.setZoneType("SPEED");
        empty.setFrameId("map");
        empty.setStatus("ACTIVE");
        empty.setBoundaryData("[{\"x\":6,\"y\":6},{\"x\":9,\"y\":6},{\"x\":9,\"y\":9},{\"x\":6,\"y\":9}]");
        empty.setCreatedAt(LocalDateTime.now(ZoneOffset.UTC));
        zones.saveAndFlush(empty);
        // EP_START lies inside ZONE_A's polygon, but only an assigned Endpoint is patrolled.
        var unassigned = service.create(ownerId, houseId, workflow("Tuần tra chưa gán"));
        var unassignedTask = service.addTask(ownerId, houseId, unassigned.workflowId(), task("Zone A"));
        service.addStep(ownerId, houseId, unassigned.workflowId(), unassignedTask.taskId(), step("PATROL_ZONE", Map.of("schemaVersion", 1, "zoneKey", "ZONE_A")));
        assertThat(service.validate(ownerId, houseId, unassigned.workflowId()).issues()).extracting(i -> i.code()).containsExactly("PATROL_ZONE_NO_ENDPOINTS");
        var mapId = maps.findByHouseHouseIdOrderByMapId(houseId).getFirst().getMapId();
        var start = endpoints.findByMapMapIdAndEndpointKey(mapId, "EP_START").orElseThrow();
        start.setZoneId(zones.findByMapMapIdAndZoneKey(mapId, "ZONE_A").orElseThrow().getZoneId());
        start.setZoneSequenceNo(1);
        endpoints.saveAndFlush(start);
        var invalid = service.create(ownerId, houseId, workflow("Tuần tra sai"));
        var task = service.addTask(ownerId, houseId, invalid.workflowId(), task("Zone"));
        service.addStep(ownerId, houseId, invalid.workflowId(), task.taskId(), step("PATROL_ZONE",
            Map.of("schemaVersion", 1, "zoneKey", "ZONE_A", "pathPattern", "WALL_FOLLOWING", "coverageRequired", 0)));
        service.addStep(ownerId, houseId, invalid.workflowId(), task.taskId(), step("PATROL_ZONE", Map.of("schemaVersion", 1, "zoneKey", "ZONE_EMPTY")));
        service.addStep(ownerId, houseId, invalid.workflowId(), task.taskId(), step("PATROL_ZONE", Map.of("schemaVersion", 1, "zoneKey", "ZONE_MISSING")));

        var issues = service.validate(ownerId, houseId, invalid.workflowId()).issues();
        assertThat(issues).extracting(i -> i.code()).contains("WORKFLOW_ZONE_NOT_FOUND", "PATROL_ZONE_NO_ENDPOINTS");
        assertThat(issues).extracting(i -> i.message()).contains("Field pathPattern không được hỗ trợ.", "Field coverageRequired không được hỗ trợ.");

        var valid = service.create(ownerId, houseId, workflow("Tuần tra Zone A"));
        var patrol = service.addTask(ownerId, houseId, valid.workflowId(), task("Zone A"));
        service.addStep(ownerId, houseId, valid.workflowId(), patrol.taskId(), step("PATROL_ZONE",
            Map.of("schemaVersion", 1, "zoneKey", "ZONE_A", "maxSpeed", 0.15, "sensors", List.of("SMOKE", "TEMPERATURE"))));
        assertThat(service.validate(ownerId, houseId, valid.workflowId()).issues()).isEmpty();
        assertThat(service.activate(ownerId, houseId, valid.workflowId()).status()).isEqualTo(WorkflowStatus.ACTIVE);
    }

    private com.hsmibot.workflow.dto.WorkflowDtos.WorkflowView validDraft() {
        var workflow = service.create(ownerId, houseId, workflow("Hợp lệ"));
        var task = service.addTask(ownerId, houseId, workflow.workflowId(), task("Di chuyển"));
        var first = service.addStep(ownerId, houseId, workflow.workflowId(), task.taskId(),
            step("MOVE_TO_POINT", Map.of("schemaVersion", 1, "endpointKey", "EP_START", "maxSpeed", 0.1)));
        service.addStep(ownerId, houseId, workflow.workflowId(), task.taskId(),
            new StepWrite("Điểm tiếp theo", "NAVIGATE", "MOVE_TO_POINT", null, 60, 1, 2,
                DefinitionStatus.ENABLED, Map.of("schemaVersion", 1, "endpointKey", "EP_START"),
                Map.of("schemaVersion", 1, "parameters", Map.of("origin", Map.of(
                    "type", "OBJECT", "source", Map.of("kind", "PREVIOUS_STEP_OUTPUT", "stepId", first.stepId())))),
                Map.of()));
        return service.get(ownerId, houseId, workflow.workflowId());
    }

    private WorkflowWrite workflow(String name) {
        return new WorkflowWrite(name, null, false, Map.of());
    }

    private TaskWrite task(String name) {
        return new TaskWrite(name, "NAVIGATION", null, true, DefinitionStatus.ENABLED);
    }

    private StepWrite step(String action, Map<String, Object> config) {
        return new StepWrite("Điều hướng", "NAVIGATE", action, null, 60, 1, 2,
            DefinitionStatus.ENABLED, config, Map.of(), Map.of());
    }

    private StepWrite stepOf(String name, String type, String action, Map<String, Object> config) {
        return new StepWrite(name, type, action, null, 60, 0, null, DefinitionStatus.ENABLED, config, Map.of(), Map.of());
    }

    @Test
    void activationAcceptsBackendStepsValidatedByTheirExecutionHandlers() {
        var workflow = service.create(ownerId, houseId, workflow("Nhiều bước"));
        var task = service.addTask(ownerId, houseId, workflow.workflowId(), task("Kiểm tra"));
        service.addStep(ownerId, houseId, workflow.workflowId(), task.taskId(), stepOf("Chờ", "CONDITION", "WAIT", Map.of("schemaVersion", 1, "durationSeconds", 1)));
        service.addStep(ownerId, houseId, workflow.workflowId(), task.taskId(), stepOf("Kiểm tra", "CONDITION", "CHECK_IF",
            Map.of("schemaVersion", 1, "leftOperand", "duration_seconds", "operator", "EQ", "rightOperand", 1, "onTrue", "Báo động", "onFalse", "END")));
        service.addStep(ownerId, houseId, workflow.workflowId(), task.taskId(), stepOf("Ghi log", "NOTIFY", "LOG_EVENT",
            Map.of("schemaVersion", 1, "eventType", "PATROL_DONE", "severity", "INFO", "description", "Xong")));
        service.addStep(ownerId, houseId, workflow.workflowId(), task.taskId(), stepOf("Báo động", "NOTIFY", "PUSH_ALERT",
            Map.of("schemaVersion", 1, "alertType", "FIRE_DETECTED", "severity", "CRITICAL", "message", "Cháy", "recipientScope", "HOUSE_MEMBERS")));

        assertThat(service.validate(ownerId, houseId, workflow.workflowId()).issues()).isEmpty();
        assertThat(service.activate(ownerId, houseId, workflow.workflowId()).status()).isEqualTo(WorkflowStatus.ACTIVE);
    }

    @Test
    void activationRejectsUnknownBranchTargetsBadSeveritiesAndActionsWithoutAHandler() {
        var workflow = service.create(ownerId, houseId, workflow("Sai nhánh"));
        var task = service.addTask(ownerId, houseId, workflow.workflowId(), task("Kiểm tra"));
        service.addStep(ownerId, houseId, workflow.workflowId(), task.taskId(), stepOf("Ghi log", "NOTIFY", "LOG_EVENT",
            Map.of("eventType", "PATROL_DONE", "severity", "SEVERE", "description", "Xong")));
        service.addStep(ownerId, houseId, workflow.workflowId(), task.taskId(), stepOf("Kiểm tra", "CONDITION", "CHECK_IF",
            Map.of("leftOperand", "x", "operator", "EQ", "rightOperand", 1, "onTrue", "Ghi log", "onFalse", "Không có")));
        service.addStep(ownerId, houseId, workflow.workflowId(), task.taskId(), stepOf("Nghe lệnh", "COMMUNICATE", "RECEIVE_COMMAND", Map.of()));

        var issues = service.validate(ownerId, houseId, workflow.workflowId()).issues();
        assertThat(issues).extracting(i -> i.code()).contains("WORKFLOW_STATIC_CONFIG_INVALID", "WORKFLOW_ACTION_NOT_EXECUTABLE");
        assertThat(issues).extracting(i -> i.message())
            .anyMatch(m -> m.startsWith("severity"))
            .anyMatch(m -> m.startsWith("onTrue")).anyMatch(m -> m.startsWith("onFalse"))
            .anyMatch(m -> m.contains("COMMUNICATE/RECEIVE_COMMAND"));
        fails(() -> service.activate(ownerId, houseId, workflow.workflowId()), "WORKFLOW_VALIDATION_FAILED");
    }

    @Test
    void createCompositeWorkflowCreatesAllTasksAndStepsInOneGo() {
        var step1 = step("MOVE_TO_POINT", Map.of("schemaVersion", 1, "endpointKey", "EP_START", "maxSpeed", 0.15));
        var step2 = stepOf("Chờ", "CONDITION", "WAIT", Map.of("schemaVersion", 1, "durationSeconds", 1));
        var req = new com.hsmibot.workflow.dto.WorkflowDtos.WorkflowCompositeWrite(
            "Tuần tra một chạm",
            "Mô tả quy trình",
            false,
            true,
            Map.of(),
            null,
            List.of(step1, step2)
        );
        var created = service.createComposite(ownerId, houseId, req);
        assertThat(created.name()).isEqualTo("Tuần tra một chạm");
        assertThat(created.status()).isEqualTo(WorkflowStatus.ACTIVE);
        assertThat(created.tasks()).hasSize(1);
        assertThat(created.tasks().getFirst().steps()).hasSize(2);
        assertThat(created.tasks().getFirst().steps().getFirst().action()).isEqualTo("MOVE_TO_POINT");
    }

    private Long account() {
        var account = new Account();
        account.setEmail(UUID.randomUUID() + "@example.com");
        account.setFullName("Workflow test");
        account.setStatus(AccountStatus.ACTIVE);
        account.setEmailVerifiedAt(Instant.now());
        account.setCreatedAt(LocalDateTime.now(ZoneOffset.UTC));
        account.setUpdatedAt(account.getCreatedAt());
        return accounts.saveAndFlush(account).getAccountId();
    }

    private void mapping() {
        var map = new RobotMap();
        map.setHouse(houseRepository.findById(houseId).orElseThrow());
        map.setMapName("Map test");
        map.setStatus("READY");
        map.setRobotMapKey("map_" + houseId);
        map.setFrameId("map");
        map.setOriginYaw(BigDecimal.ZERO);
        map.setBundleKey(UUID.randomUUID().toString());
        map.setResolution(BigDecimal.ONE);
        map.setOriginX(BigDecimal.ZERO);
        map.setOriginY(BigDecimal.ZERO);
        map.setWidth(10);
        map.setHeight(10);
        map.setCreatedAt(LocalDateTime.now(ZoneOffset.UTC));
        map = maps.saveAndFlush(map);
        var house = houseRepository.findById(houseId).orElseThrow();
        house.setActiveMapId(map.getMapId());
        houseRepository.saveAndFlush(house);

        var endpoint = new Endpoint();
        endpoint.setMap(map);
        endpoint.setEndpointKey("EP_START");
        endpoint.setEndpointName("Start");
        endpoint.setEndpointType("WAYPOINT");
        endpoint.setFrameId("map");
        endpoint.setStatus("ACTIVE");
        endpoint.setPositionX(BigDecimal.ONE);
        endpoint.setPositionY(BigDecimal.ONE);
        endpoint.setOrientation(BigDecimal.ZERO);
        endpoint.setCreatedAt(LocalDateTime.now(ZoneOffset.UTC));
        endpoints.saveAndFlush(endpoint);

        var zone = new Zone();
        zone.setMap(map);
        zone.setZoneKey("ZONE_A");
        zone.setZoneName("Zone A");
        zone.setZoneType("SPEED");
        zone.setFrameId("map");
        zone.setStatus("ACTIVE");
        zone.setWallFollowingEnabled(false);
        zone.setBoundaryData("[{\"x\":0,\"y\":0},{\"x\":5,\"y\":0},{\"x\":5,\"y\":5},{\"x\":0,\"y\":5}]");
        zone.setCreatedAt(LocalDateTime.now(ZoneOffset.UTC));
        zones.saveAndFlush(zone);
    }

    private void fails(org.assertj.core.api.ThrowableAssert.ThrowingCallable call, String code) {
        assertThatThrownBy(call).isInstanceOfSatisfying(ApiException.class,
            error -> assertThat(error.code()).isEqualTo(code));
    }
}
