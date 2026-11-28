package com.hsmibot.mission.emergency;

import com.hsmibot.alert.entity.Alert;
import com.hsmibot.alert.entity.AlertSeverityHistory;
import com.hsmibot.alert.repository.AlertRepository;
import com.hsmibot.alert.repository.AlertSeverityHistoryRepository;
import com.hsmibot.mission.repository.MissionRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;
import java.time.Instant;
import java.util.*;

/**
 * Durable no-mission emergency lock without new tables/columns.
 * <p>
 * Active emergency for a robot is inferred from:
 * <ul>
 *   <li>OPEN/ACKNOWLEDGED FIRE alert for that robot (DB, survives BE restart)</li>
 *   <li>optional {@code alert_severity_history} row {@code source_type=EMERGENCY_SESSION}</li>
 *   <li>PAUSED mission with {@code context_json.emergency} (mission path)</li>
 * </ul>
 */
@Service
public class EmergencyMotionGuard {
    private static final Logger log = LoggerFactory.getLogger(EmergencyMotionGuard.class);
    public static final String SOURCE_EMERGENCY_SESSION = "EMERGENCY_SESSION";

    private final AlertRepository alerts;
    private final AlertSeverityHistoryRepository history;
    private final MissionRepository missions;
    private final JsonMapper json;

    public EmergencyMotionGuard(AlertRepository alerts, AlertSeverityHistoryRepository history,
                                MissionRepository missions, JsonMapper json) {
        this.alerts = alerts;
        this.history = history;
        this.missions = missions;
        this.json = json;
    }

    /** True while teleop / new mission / normal resume must stay blocked. */
    @Transactional(readOnly = true)
    public boolean motionLocked(Long robotId) {
        if (robotId == null) return false;
        if (missions.existsByRobotRobotIdAndStatusIn(robotId,
                List.of("RUNNING", "PAUSED", "CANCEL_REQUESTED", "RECONCILING"))) {
            // PAUSED with or without emergency still owns motion; RUNNING too.
            return true;
        }
        return hasOpenFireForRobot(robotId);
    }

    @Transactional(readOnly = true)
    public boolean hasOpenFireForRobot(Long robotId) {
        return !alerts.findOpenFireEmergencyByRobotId(robotId).isEmpty();
    }

    /**
     * Persist no-mission emergency session against the FIRE alert (severity history reason JSON).
     * Idempotent: if an EMERGENCY_SESSION row already exists for this alert, reuse sessionId.
     */
    @Transactional
    public String recordNoMissionSession(Long alertId, Long robotId, Long houseId) {
        Alert alert = alerts.findById(alertId).orElse(null);
        if (alert == null) {
            log.warn("FIRE_EMERGENCY_NO_MISSION_ALERT_MISSING alertId={}", alertId);
            return UUID.randomUUID().toString();
        }
        var existing = history.findByAlertAlertIdOrderByChangedAtAsc(alertId).stream()
                .filter(h -> SOURCE_EMERGENCY_SESSION.equals(h.getSourceType()))
                .reduce((a, b) -> b);
        if (existing.isPresent()) {
            String sid = existing.get().getObservationKey();
            if (sid != null && !sid.isBlank()) return sid;
        }
        String sessionId = UUID.randomUUID().toString();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("sessionId", sessionId);
        payload.put("phase", EmergencyContexts.PHASE_PAUSING);
        payload.put("pauseReason", EmergencyContexts.REASON_FIRE);
        payload.put("noMission", true);
        payload.put("robotId", robotId);
        payload.put("houseId", houseId);
        payload.put("alertId", alertId);
        payload.put("triggeredAt", Instant.now().toString());
        AlertSeverityHistory row = new AlertSeverityHistory();
        row.setAlert(alert);
        row.setPreviousSeverity(alert.getSeverity());
        row.setNewSeverity(alert.getSeverity() == null ? "HIGH" : alert.getSeverity());
        row.setReason(json.writeValueAsString(payload));
        row.setSourceType(SOURCE_EMERGENCY_SESSION);
        row.setObservationKey(sessionId);
        row.setChangedAt(Instant.now());
        history.save(row);
        log.info("FIRE_EMERGENCY_NO_MISSION_SESSION alertId={} sessionId={} robotId={}",
                alertId, sessionId, robotId);
        return sessionId;
    }

    @Transactional(readOnly = true)
    public Optional<String> activeNoMissionSession(Long alertId) {
        if (alertId == null) return Optional.empty();
        return history.findByAlertAlertIdOrderByChangedAtAsc(alertId).stream()
                .filter(h -> SOURCE_EMERGENCY_SESSION.equals(h.getSourceType()))
                .map(AlertSeverityHistory::getObservationKey)
                .filter(Objects::nonNull)
                .reduce((a, b) -> b);
    }
}
