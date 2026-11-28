package com.hsmibot.mission.emergency;

import com.hsmibot.mission.entity.Mission;
import com.hsmibot.mission.execution.MissionExecutionService;
import com.hsmibot.mission.repository.MissionRepository;
import com.hsmibot.navigation.LocalizationService;
import com.hsmibot.robot.service.TeleopService;
import com.hsmibot.workflow.entity.GatewayCommand;
import com.hsmibot.workflow.mqtt.MqttContract;
import com.hsmibot.workflow.mqtt.MqttSettings;
import com.hsmibot.workflow.repository.GatewayCommandRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;
import java.time.Instant;
import java.util.*;

/**
 * Phase 2: fire → durable emergency pause request (no retreat/resume).
 * Reuses mission.context_json.emergency + in-flight gateway_command identity + MQTT OPERATION.
 */
@Service
public class FireEmergencyPauseService {
    private static final Logger log = LoggerFactory.getLogger(FireEmergencyPauseService.class);
    public static final String OPERATION = "EMERGENCY_PAUSE";

    private final MissionRepository missions;
    private final GatewayCommandRepository commands;
    private final MissionExecutionService execution;
    private final LocalizationService operations;
    private final TeleopService teleop;
    private final EmergencyMotionGuard guard;
    private final MqttSettings mqtt;
    private final JsonMapper json;

    public FireEmergencyPauseService(MissionRepository missions, GatewayCommandRepository commands,
                                     @Lazy MissionExecutionService execution, LocalizationService operations,
                                     TeleopService teleop, EmergencyMotionGuard guard, MqttSettings mqtt,
                                     JsonMapper json) {
        this.missions = missions;
        this.commands = commands;
        this.execution = execution;
        this.operations = operations;
        this.teleop = teleop;
        this.guard = guard;
        this.mqtt = mqtt;
        this.json = json;
    }

    /**
     * Called after a FIRE alert id is known. Never blocks media upload.
     * Idempotent for an already-active emergency on the same mission.
     */
    @Transactional
    public void onFireAlert(Long robotId, Long houseId, Long alertId) {
        if (alertId == null || robotId == null) return;
        var running = missions.findFirstByRobotRobotIdAndStatusOrderByCreatedAtAscMissionIdAsc(robotId, "RUNNING");
        if (running.isEmpty()) {
            log.info("FIRE_EMERGENCY_NO_MISSION robotId={} alertId={} — durable via OPEN alert + severity history",
                    robotId, alertId);
            String sessionId = guard.recordNoMissionSession(alertId, robotId, houseId);
            teleop.missionStarting(robotId); // fence until OPEN fire clears / unlock
            dispatchNoMissionLock(houseId, robotId, alertId, sessionId);
            return;
        }
        var m = execution.lock(running.get().getMissionId());
        var existing = EmergencyContexts.emergency(EmergencyContexts.root(json, m));
        if (EmergencyContexts.active(existing)) {
            linkAlert(existing, alertId);
            EmergencyContexts.putEmergency(json, m, existing);
            log.info("FIRE_EMERGENCY_DEDUPED missionId={} sessionId={} alertId={}",
                    m.getMissionId(), existing.get("sessionId"), alertId);
            return;
        }
        GatewayCommand bound = commands.forMission(m.getMissionId()).stream()
                .filter(c -> Set.of("QUEUED", "DELIVERED", "RECEIVED").contains(c.getStatus()))
                .filter(c -> Set.of("QUEUED", "DISPATCHED", "RUNNING", "RECONCILING").contains(c.getMissionStep().getStatus()))
                // The Gateway executes the oldest outstanding command, not the last
                // queued step of the workflow sent in the same MQTT batch.
                .min(Comparator.comparing(GatewayCommand::getCommandId))
                .orElse(null);
        String sessionId = UUID.randomUUID().toString();
        var emergency = new LinkedHashMap<String, Object>();
        emergency.put("sessionId", sessionId);
        emergency.put("phase", EmergencyContexts.PHASE_PAUSING);
        emergency.put("pauseReason", EmergencyContexts.REASON_FIRE);
        emergency.put("alertId", alertId);
        emergency.put("alertIds", new ArrayList<>(List.of(alertId)));
        emergency.put("missionId", m.getMissionId());
        emergency.put("robotId", robotId);
        emergency.put("houseId", houseId);
        emergency.put("checkpointVersion", 1);
        emergency.put("triggeredAt", Instant.now().toString());
        if (bound != null) {
            emergency.put("boundCommandId", bound.getCommandId());
            emergency.put("missionStepId", bound.getMissionStep().getMissionStepId());
            emergency.put("boundAction", bound.getAction());
        }
        EmergencyContexts.putEmergency(json, m, emergency);
        teleop.missionStarting(robotId); // fence teleop until pause settles
        Long missionId = m.getMissionId();
        Long commandId = bound == null ? null : bound.getCommandId();
        Long stepId = bound == null ? null : bound.getMissionStep().getMissionStepId();
        afterCommit(() -> publishPause(houseId, robotId, missionId, sessionId, alertId, commandId, stepId));
        log.info("FIRE_EMERGENCY_TRIGGERED missionId={} sessionId={} alertId={} boundCommandId={}",
                missionId, sessionId, alertId, commandId);
    }

    @SuppressWarnings("unchecked")
    private void linkAlert(Map<String, Object> emergency, Long alertId) {
        Object raw = emergency.get("alertIds");
        List<Object> ids = raw instanceof List<?> list ? new ArrayList<>(list) : new ArrayList<>();
        if (!ids.contains(alertId)) ids.add(alertId);
        emergency.put("alertIds", ids);
        emergency.put("alertId", alertId);
    }

    private void dispatchNoMissionLock(Long houseId, Long robotId, Long alertId, String sessionId) {
        afterCommit(() -> {
            try {
                ObjectNode params = json.createObjectNode()
                        .put("alertId", alertId)
                        .put("sessionId", sessionId)
                        .put("noMission", true)
                        .put("pauseReason", EmergencyContexts.REASON_FIRE);
                operations.publish(houseId, robotId, OPERATION, params);
                log.info("FIRE_EMERGENCY_NO_MISSION_PUBLISHED robotId={} alertId={} sessionId={}",
                        robotId, alertId, sessionId);
            } catch (RuntimeException ex) {
                log.warn("FIRE_EMERGENCY_NO_MISSION_PUBLISH_FAILED robotId={} alertId={}: {}",
                        robotId, alertId, ex.toString());
            }
        });
    }

    private void publishPause(Long houseId, Long robotId, Long missionId, String sessionId, Long alertId,
                              Long commandId, Long stepId) {
        if (!mqtt.isEnabled() || !Objects.equals(mqtt.getRobotDatabaseId(), robotId)) {
            log.warn("FIRE_EMERGENCY_MQTT_SKIPPED missionId={} robotId={} — MQTT not bound", missionId, robotId);
            return;
        }
        try {
            ObjectNode params = json.createObjectNode()
                    .put("missionId", missionId)
                    .put("sessionId", sessionId)
                    .put("alertId", alertId)
                    .put("pauseReason", EmergencyContexts.REASON_FIRE)
                    .put("checkpointVersion", 1);
            if (commandId != null) params.put("commandId", commandId);
            if (stepId != null) params.put("missionStepId", stepId);
            operations.publish(houseId, robotId, OPERATION, params);
            log.info("FIRE_EMERGENCY_PAUSE_PUBLISHED missionId={} sessionId={} commandId={}",
                    missionId, sessionId, commandId);
        } catch (RuntimeException ex) {
            log.warn("FIRE_EMERGENCY_PAUSE_PUBLISH_FAILED missionId={} sessionId={}: {}",
                    missionId, sessionId, ex.toString());
        }
    }

    private static void afterCommit(Runnable action) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            action.run();
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCommit() { action.run(); }
        });
    }
}
