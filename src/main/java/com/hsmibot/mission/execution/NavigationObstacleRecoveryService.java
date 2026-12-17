package com.hsmibot.mission.execution;

import com.hsmibot.alert.service.AlertDistributionService;
import com.hsmibot.mapping.repository.EndpointRepository;
import com.hsmibot.mapping.service.ActiveMaps;
import com.hsmibot.mission.entity.Mission;
import com.hsmibot.mission.entity.MissionEvent;
import com.hsmibot.mission.repository.MissionEventRepository;
import com.hsmibot.mission.repository.MissionRepository;
import com.hsmibot.mission.repository.MissionStepRepository;
import com.hsmibot.robot.repository.RobotRepository;
import com.hsmibot.robot.service.RobotModeGuard;
import com.hsmibot.robot.service.TeleopService;
import com.hsmibot.workflow.dto.WorkflowDtos.StepView;
import com.hsmibot.workflow.dto.WorkflowDtos.TaskView;
import com.hsmibot.workflow.dto.WorkflowDtos.WorkflowView;
import com.hsmibot.workflow.entity.DefinitionStatus;
import com.hsmibot.workflow.entity.TaskStep;
import com.hsmibot.workflow.entity.Workflow;
import com.hsmibot.workflow.entity.WorkflowStatus;
import com.hsmibot.workflow.entity.WorkflowTask;
import com.hsmibot.workflow.mqtt.MqttContract;
import com.hsmibot.workflow.mqtt.MqttSettings;
import com.hsmibot.workflow.repository.TaskStepRepository;
import com.hsmibot.workflow.repository.WorkflowRepository;
import com.hsmibot.workflow.repository.WorkflowTaskRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * After a non-cancel navigation failure: alert the House, and unless the Robot is stuck,
 * start one system DOCK Mission to the Active Map CHARGER when available.
 */
@Service
public class NavigationObstacleRecoveryService {
    private static final Logger log = LoggerFactory.getLogger(NavigationObstacleRecoveryService.class);
    private static final Set<String> BUSY = Set.of("QUEUED", "RUNNING", "PAUSED", "CANCEL_REQUESTED", "RECONCILING");
    private static final String TRIGGER = "OBSTACLE_RECOVERY";

    private final MissionRepository missions;
    private final MissionStepRepository missionSteps;
    private final MissionEventRepository events;
    private final AlertDistributionService alerts;
    private final MissionExecutionService execution;
    private final RobotRepository robots;
    private final EndpointRepository endpoints;
    private final ActiveMaps activeMaps;
    private final WorkflowRepository workflows;
    private final WorkflowTaskRepository tasks;
    private final TaskStepRepository steps;
    private final MqttSettings mqtt;
    private final TeleopService teleop;
    private final RobotModeGuard modes;
    private final Clock clock;
    private final com.hsmibot.house.service.HouseNavigationSpeedService speeds;

    public NavigationObstacleRecoveryService(MissionRepository missions, MissionStepRepository missionSteps,
                                             MissionEventRepository events, AlertDistributionService alerts,
                                             MissionExecutionService execution, RobotRepository robots,
                                             EndpointRepository endpoints, ActiveMaps activeMaps,
                                             WorkflowRepository workflows, WorkflowTaskRepository tasks,
                                             TaskStepRepository steps, MqttSettings mqtt, TeleopService teleop,
                                             RobotModeGuard modes, Clock clock,
                                             com.hsmibot.house.service.HouseNavigationSpeedService speeds) {
        this.missions = missions;
        this.missionSteps = missionSteps;
        this.events = events;
        this.alerts = alerts;
        this.execution = execution;
        this.robots = robots;
        this.endpoints = endpoints;
        this.activeMaps = activeMaps;
        this.workflows = workflows;
        this.tasks = tasks;
        this.steps = steps;
        this.mqtt = mqtt;
        this.teleop = teleop;
        this.modes = modes;
        this.clock = clock;
        this.speeds = speeds;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void onNavigationFailed(MissionNavigationFailedEvent event) {
        if (event == null || event.missionId() == null || event.errorCode() == null) return;
        if (!MqttContract.NAVIGATION_OBSTACLE_ERRORS.contains(event.errorCode())) return;
        var mission = missions.findById(event.missionId()).orElse(null);
        if (mission == null || !"FAILED".equals(mission.getStatus())) return;
        if (mission.getWorkflow() != null && Workflow.SYSTEM_RECOVERY_DOCK.equals(mission.getWorkflow().getWorkflowType())) {
            alert(mission, event.failedStepId(), event.errorCode());
            return;
        }
        alert(mission, event.failedStepId(), event.errorCode());
        if (MqttContract.STUCK_NO_ESCAPE.equals(event.errorCode())) return;
        try {
            startRecoveryDock(mission);
        } catch (RuntimeException ex) {
            log.warn("Obstacle recovery DOCK skipped for mission {}: {}", mission.getMissionId(), ex.getMessage());
        }
    }

    private void alert(Mission mission, Long stepId, String code) {
        String key = "obstacle-mission:" + mission.getMissionId() + ":" + code;
        if (events.findByIdempotencyKey(key).isPresent()) return;
        var step = stepId == null ? null : missionSteps.findById(stepId).orElse(null);
        boolean stuck = MqttContract.STUCK_NO_ESCAPE.equals(code);
        var event = new MissionEvent();
        event.setMission(mission);
        event.setMissionStep(step);
        event.setRobot(mission.getRobot());
        event.setEventType(code);
        event.setSeverity(stuck ? "CRITICAL" : "HIGH");
        event.setSource("ROBOT");
        event.setTitle(stuck ? "Robot bị kẹt" : "Điều hướng gặp vật cản");
        event.setDescription(message(code));
        event.setOccurredAt(LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC));
        event.setIdempotencyKey(key);
        alerts.distributeMissionEvent(events.save(event));
    }

    private static String message(String code) {
        return switch (code) {
            case MqttContract.PATH_BLOCKED ->
                    "Đường tới đích vẫn bị chặn sau khi robot chờ và thử lại. Mission đã dừng."
                            + " Hệ thống sẽ cố gắng đưa robot về điểm sạc nếu có.";
            case MqttContract.PATROL_ALL_BLOCKED ->
                    "Không tới được Endpoint nào trong tuần tra vì vật cản/cửa đóng."
                            + " Mission đã dừng; hệ thống sẽ cố gắng đưa robot về điểm sạc nếu có.";
            case MqttContract.STUCK_NO_ESCAPE ->
                    "Robot bị kẹt và không lên được lộ trình thoát. Hãy di chuyển vật cản hoặc dùng Teleop / đặt lại pose."
                            + " Hệ thống không tự đẩy robot thêm.";
            case "NAVIGATION_EXECUTION_TIMEOUT" ->
                    "Hết hạn điều hướng Nav2. Mission đã dừng; hệ thống sẽ cố gắng đưa robot về điểm sạc nếu có.";
            default -> "Điều hướng thất bại (" + code + "). Mission đã dừng.";
        };
    }

    private void startRecoveryDock(Mission failed) {
        var robot = failed.getRobot();
        if (robot == null || robot.getRobotId() == null) return;
        Long robotId = robot.getRobotId();
        robots.lock(robotId).orElseThrow();
        if (missions.existsByRobotRobotIdAndStatusIn(robotId, BUSY)) return;
        if (teleop.controlActive(robotId)) return;
        modes.requireNavigation(robotId);
        if (!mqtt.isEnabled() || !Objects.equals(mqtt.getRobotDatabaseId(), robotId)) return;
        var map = activeMaps.find(robot.getHouse().getHouseId()).filter(m -> "READY".equals(m.getStatus())).orElse(null);
        if (map == null) return;
        var charger = endpoints.findByMapMapIdOrderByEndpointId(map.getMapId()).stream()
                .filter(e -> "ACTIVE".equals(e.getStatus()) && "CHARGER".equals(e.getEndpointType())
                        && "map".equals(e.getFrameId()))
                .findFirst()
                .orElse(null);
        if (charger == null) return;
        var account = failed.getRequestedBy();
        if (account == null) return;
        var workflow = systemWorkflow(robot.getHouse(), account);
        var task = tasks.findByWorkflowWorkflowIdOrderBySequenceNo(workflow.getWorkflowId()).getFirst();
        var step = steps.findByWorkflowTaskWorkflowTaskIdOrderBySequenceNo(task.getWorkflowTaskId()).getFirst();
        var config = new LinkedHashMap<String, Object>();
        config.put("schemaVersion", 1);
        config.put("dockEndpointKey", charger.getEndpointKey());
        config.put("maxSpeed", speeds.resolve(robot.getHouse().getHouseId()).normalMaxLinear());
        var stepView = new StepView(step.getTaskStepId(), step.getStepName(), "NAVIGATE", "DOCK",
                step.getDescription(), 1, MoveToPointHandler.DEFAULT_TIMEOUT_SECONDS, 0, 0,
                DefinitionStatus.ENABLED, config, Map.of(), Map.of());
        var snapshot = new WorkflowView(workflow.getWorkflowId(), robot.getHouse().getHouseId(),
                workflow.getWorkflowKey(), workflow.getVersionNo(), null, workflow.getWorkflowName(),
                workflow.getDescription(), workflow.getStatus(), false, Map.of(), null, null,
                workflow.getCreatedAt(), workflow.getUpdatedAt(),
                List.of(new TaskView(task.getWorkflowTaskId(), task.getTaskName(), task.getTaskType(),
                        task.getDescription(), 1, true, DefinitionStatus.ENABLED, List.of(stepView))), null);
        var m = new Mission();
        m.setRobot(robot);
        m.setRequestedBy(account);
        m.setWorkflow(workflow);
        m.setMissionName("Recovery DOCK (" + charger.getEndpointKey() + ")");
        m.setTriggerType(TRIGGER);
        m.setStatus("QUEUED");
        m.setCreatedAt(LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC));
        m.setExecutionSnapshot(Map.of("workflow", snapshot, "obstacleRecovery",
                Map.of("fromMissionId", failed.getMissionId(), "dockEndpointKey", charger.getEndpointKey())));
        missions.saveAndFlush(m);
        execution.initialize(m, snapshot);
        execution.start(account.getAccountId(), m.getMissionId());
    }

    private Workflow systemWorkflow(com.hsmibot.house.entity.House house, com.hsmibot.account.entity.Account account) {
        var existing = workflows.findFirstByHouseHouseIdAndWorkflowTypeOrderByWorkflowIdAsc(
                house.getHouseId(), Workflow.SYSTEM_RECOVERY_DOCK);
        if (existing.isPresent()) return existing.get();
        var now = LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
        var w = new Workflow();
        w.setHouse(house);
        w.setWorkflowKey(UUID.randomUUID());
        w.setVersionNo(1);
        w.setWorkflowName("Recovery DOCK (hệ thống)");
        w.setDescription("Nguồn Mission nội bộ đưa robot về CHARGER sau lỗi vật cản; không hiển thị hoặc chỉnh sửa.");
        w.setWorkflowType(Workflow.SYSTEM_RECOVERY_DOCK);
        w.setStatus(WorkflowStatus.ACTIVE);
        w.setTemplate(false);
        w.setVariableContract(Map.of());
        w.setCreatedBy(account);
        w.setCreatedAt(now);
        w = workflows.saveAndFlush(w);
        var t = new WorkflowTask();
        t.setWorkflow(w);
        t.setTaskName("Recovery DOCK");
        t.setTaskType("SEQUENCE");
        t.setSequenceNo(1);
        t.setRequired(true);
        t.setStatus(DefinitionStatus.ENABLED);
        t.setCreatedAt(now);
        t = tasks.saveAndFlush(t);
        var s = new TaskStep();
        s.setWorkflowTask(t);
        s.setSequenceNo(1);
        s.setStepName("Về điểm sạc");
        s.setStepType("NAVIGATE");
        s.setAction("DOCK");
        s.setStatus(DefinitionStatus.ENABLED);
        s.setStaticConfig(Map.of("schemaVersion", 1, "recoveryDock", true));
        s.setInputContract(Map.of());
        s.setOutputMapping(Map.of());
        s.setTimeoutSeconds(MoveToPointHandler.DEFAULT_TIMEOUT_SECONDS);
        s.setRetryCount(0);
        s.setRetryDelaySeconds(0);
        s.setCreatedAt(now);
        steps.saveAndFlush(s);
        return w;
    }
}
