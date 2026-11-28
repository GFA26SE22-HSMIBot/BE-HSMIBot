package com.hsmibot.mission.emergency;

import com.hsmibot.alert.entity.Alert;
import com.hsmibot.alert.repository.AlertRepository;
import com.hsmibot.alert.repository.AlertSeverityHistoryRepository;
import com.hsmibot.mission.entity.Mission;
import com.hsmibot.mission.execution.MissionExecutionService;
import com.hsmibot.mission.repository.MissionRepository;
import com.hsmibot.navigation.LocalizationService;
import com.hsmibot.realtime.HouseRealtimePublisher;
import com.hsmibot.workflow.mqtt.MqttSettings;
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
 * Phase 4: after a FIRE alert is resolved, attempt durable auto-resume when gates pass.
 */
@Service
public class FireEmergencyResumeService {
    private static final Logger log = LoggerFactory.getLogger(FireEmergencyResumeService.class);
    public static final String RESUME_OPERATION = "RESUME_MISSION";
    public static final String UNLOCK_OPERATION = "EMERGENCY_UNLOCK";

    public record ResumeOutcome(String code, String blockedReason, Long missionId) {}

    private final AlertRepository alerts;
    private final AlertSeverityHistoryRepository history;
    private final MissionRepository missions;
    private final @Lazy MissionExecutionService execution;
    private final LocalizationService operations;
    private final EmergencyMotionGuard guard;
    private final MqttSettings mqtt;
    private final JsonMapper json;
    private final HouseRealtimePublisher realtime;

    public FireEmergencyResumeService(AlertRepository alerts,
                                        @org.springframework.beans.factory.annotation.Autowired(required = false)
                                        AlertSeverityHistoryRepository history,
                                        MissionRepository missions, @Lazy MissionExecutionService execution,
                                        LocalizationService operations, EmergencyMotionGuard guard,
                                        MqttSettings mqtt, JsonMapper json,
                                        @org.springframework.beans.factory.annotation.Autowired(required = false)
                                        HouseRealtimePublisher realtime) {
        this.alerts = alerts;
        this.history = history;
        this.missions = missions;
        this.execution = execution;
        this.operations = operations;
        this.guard = guard;
        this.mqtt = mqtt;
        this.json = json;
        this.realtime = realtime;
    }

    @Transactional
    public ResumeOutcome afterFireResolved(Alert alert, boolean duplicateResolve) {
        Long robotId = alert.getRobotId();
        Long houseId = FireEmergencyResolveService.houseId(alert);
        if (robotId == null) return new ResumeOutcome("NO_ROBOT", null, null);
        if (FireEmergencyResolveService.openFireForRobotInHouse(alerts, robotId, houseId, alert.getAlertId())) {
            persistOpenFireBlock(robotId, "OPEN_FIRE_REMAINING");
            publishAlertResolved(houseId, alert);
            return new ResumeOutcome("RESUME_BLOCKED", "OPEN_FIRE_REMAINING", null);
        }
        publishAlertResolved(houseId, alert);
        var paused = missions.findFirstByRobotRobotIdAndStatusOrderByCreatedAtAscMissionIdAsc(robotId, "PAUSED");
        if (paused.isEmpty()) {
            if (!duplicateResolve) {
                String sessionId = guard.activeNoMissionSession(alert.getAlertId()).orElse(UUID.randomUUID().toString());
                afterCommit(() -> publishUnlock(houseId, robotId, sessionId, alert.getAlertId()));
            }
            return new ResumeOutcome("EMERGENCY_UNLOCK_DISPATCHED", null, null);
        }
        return resumePausedMission(alert, duplicateResolve, paused.get(), houseId, robotId);
    }

    private ResumeOutcome resumePausedMission(Alert alert, boolean duplicateResolve, Mission candidate,
                                              Long houseId, Long robotId) {
        var m = execution.lock(candidate.getMissionId());
        var emergency = EmergencyContexts.emergency(EmergencyContexts.root(json, m));
        if (!EmergencyContexts.active(emergency))
            return new ResumeOutcome("NO_ACTIVE_EMERGENCY", null, m.getMissionId());
        if (EmergencyContexts.PHASE_PAUSING.equals(emergency.get("phase")))
            return new ResumeOutcome("RESUME_BLOCKED", "PAUSE_IN_FLIGHT", m.getMissionId());
        if (EmergencyContexts.retreating(emergency)) {
            emergency.put("resolveIntent", true);
            emergency.put("resolveAlertId", alert.getAlertId());
            emergency.put("resumeBlockedReason", "RETREAT_IN_FLIGHT");
            EmergencyContexts.putEmergency(json, m, emergency);
            publishEmergency(m, emergency, "emergency.resolve.intent");
            return new ResumeOutcome("RESUME_DEFERRED", "RETREAT_IN_FLIGHT", m.getMissionId());
        }
        if (!EmergencyContexts.resumablePausePhase(emergency)
                && !EmergencyContexts.PHASE_RESUMING.equals(emergency.get("phase")))
            return new ResumeOutcome("RESUME_BLOCKED", "PHASE_NOT_RESUMABLE", m.getMissionId());
        if (!(emergency.get("checkpoint") instanceof Map<?, ?>))
            return new ResumeOutcome("RESUME_BLOCKED", "CHECKPOINT_MISSING", m.getMissionId());
        if (Boolean.TRUE.equals(emergency.get("resumeDispatched")) && duplicateResolve)
            return new ResumeOutcome("RESUME_ALREADY_DISPATCHED", null, m.getMissionId());
        emergency.put("phase", EmergencyContexts.PHASE_RESUMING);
        emergency.put("resolveIntent", true);
        emergency.put("resolveAlertId", alert.getAlertId());
        emergency.put("resumeDispatched", true);
        emergency.remove("resumeBlockedReason");
        EmergencyContexts.putEmergency(json, m, emergency);
        publishEmergency(m, emergency, "emergency.resume.requested");
        Long missionId = m.getMissionId();
        String sessionId = String.valueOf(emergency.get("sessionId"));
        afterCommit(() -> publishResume(houseId, robotId, missionId, sessionId, alert.getAlertId(), emergency));
        return new ResumeOutcome("RESUME_DISPATCHED", null, missionId);
    }

    @SuppressWarnings("unchecked")
    private void publishResume(Long houseId, Long robotId, Long missionId, String sessionId, Long alertId,
                               Map<String, Object> emergency) {
        if (!mqtt.isEnabled() || !Objects.equals(mqtt.getRobotDatabaseId(), robotId)) {
            log.warn("FIRE_RESUME_MQTT_SKIPPED missionId={} robotId={}", missionId, robotId);
            return;
        }
        try {
            ObjectNode params = json.createObjectNode()
                    .put("missionId", missionId)
                    .put("sessionId", sessionId)
                    .put("alertId", alertId)
                    .put("checkpointVersion", emergency.get("checkpointVersion") instanceof Number n ? n.intValue() : 1);
            Object checkpoint = emergency.get("checkpoint");
            if (checkpoint instanceof Map<?, ?> map) params.set("checkpoint", json.valueToTree(map));
            Object bound = emergency.get("boundCommandId");
            if (bound instanceof Number n) params.put("commandId", n.longValue());
            operations.publish(houseId, robotId, RESUME_OPERATION, params);
            log.info("FIRE_RESUME_PUBLISHED missionId={} sessionId={}", missionId, sessionId);
        } catch (RuntimeException ex) {
            log.warn("FIRE_RESUME_PUBLISH_FAILED missionId={}: {}", missionId, ex.toString());
        }
    }

    private void publishUnlock(Long houseId, Long robotId, String sessionId, Long alertId) {
        if (!mqtt.isEnabled() || !Objects.equals(mqtt.getRobotDatabaseId(), robotId)) return;
        try {
            ObjectNode params = json.createObjectNode()
                    .put("sessionId", sessionId)
                    .put("alertId", alertId)
                    .put("noMission", true);
            operations.publish(houseId, robotId, UNLOCK_OPERATION, params);
            if (realtime != null) {
                Map<String, Object> data = new LinkedHashMap<>();
                data.put("alertId", alertId);
                data.put("sessionId", sessionId);
                realtime.emergencyUnlock(houseId, robotId, data);
            }
        } catch (RuntimeException ex) {
            log.warn("FIRE_UNLOCK_PUBLISH_FAILED robotId={}: {}", robotId, ex.toString());
        }
    }

    private void persistOpenFireBlock(Long robotId, String reason) {
        var paused = missions.findFirstByRobotRobotIdAndStatusOrderByCreatedAtAscMissionIdAsc(robotId, "PAUSED");
        if (paused.isEmpty()) return;
        var m = execution.lock(paused.get().getMissionId());
        var emergency = EmergencyContexts.emergency(EmergencyContexts.root(json, m));
        if (!EmergencyContexts.active(emergency)) return;
        emergency.put("phase", EmergencyContexts.PHASE_RESUME_BLOCKED);
        emergency.put("resumeBlockedReason", reason);
        EmergencyContexts.putEmergency(json, m, emergency);
        publishEmergency(m, emergency, "emergency.resume.blocked");
    }

    private void publishEmergency(Mission m, Map<String, Object> emergency, String eventType) {
        if (realtime == null || m.getRobot() == null || m.getRobot().getHouse() == null) return;
        Map<String, Object> data = new LinkedHashMap<>(emergency);
        data.put("missionId", m.getMissionId());
        realtime.emergencySession(m.getRobot().getHouse().getHouseId(), m.getRobot().getRobotId(),
                m.getMissionId(), eventType, data);
    }

    private void publishAlertResolved(Long houseId, Alert alert) {
        if (realtime != null) realtime.alertResolved(houseId, alert.getAlertId(), alert.getRobotId());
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