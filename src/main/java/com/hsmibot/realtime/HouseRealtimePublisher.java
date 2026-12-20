package com.hsmibot.realtime;

import com.hsmibot.alert.entity.Alert;
import com.hsmibot.mission.entity.Mission;
import com.hsmibot.mission.entity.MissionStep;
import com.hsmibot.robot.service.RobotTelemetryService.Status;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
public class HouseRealtimePublisher {
    private final SimpMessagingTemplate messaging;

    public HouseRealtimePublisher(SimpMessagingTemplate messaging) {
        this.messaging = messaging;
    }

    public void missionStatus(Mission mission) {
        Long houseId = houseId(mission);
        if (houseId == null) return;
        afterCommit(() -> send(houseId, StompDestinations.MISSIONS, "mission.status.changed",
                mission.getMissionId(), mission.getRobot() == null ? null : mission.getRobot().getRobotId(),
                Map.of("status", String.valueOf(mission.getStatus()),
                        "errorMessage", mission.getErrorMessage() == null ? "" : mission.getErrorMessage())));
    }

    public void missionPreparation(Long houseId, Long robotId, Long missionId, boolean localizing) {
        send(houseId, StompDestinations.MISSIONS, "mission.preparation.changed",
                missionId, robotId, Map.of("localizing", localizing));
    }

    public void step(Mission mission, MissionStep step, String eventType) {
        Long houseId = houseId(mission);
        if (houseId == null || step == null) return;
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("stepId", step.getMissionStepId());
        data.put("action", step.getAction());
        data.put("status", step.getStatus());
        if (step.getErrorMessage() != null) data.put("errorMessage", step.getErrorMessage());
        afterCommit(() -> send(houseId, StompDestinations.MISSIONS, eventType,
                mission.getMissionId(), mission.getRobot() == null ? null : mission.getRobot().getRobotId(), data));
    }

    public void robot(Long houseId, Status status, String eventType) {
        if (houseId == null || status == null) return;
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("online", status.online());
        data.put("source", status.source());
        data.put("pose", status.pose());
        data.put("lastSeenAt", status.lastSeenAt());
        data.put("currentZone", status.currentZone());
        data.put("batteryMillivolts", status.batteryMillivolts());
        data.put("batteryLevel", status.batteryLevel());
        data.put("navigation", status.navigation());
        data.put("plan", status.plan());
        data.put("environment", status.environment());
        data.put("localization", status.localization());
        data.put("mode", status.mode());
        send(houseId, StompDestinations.ROBOT, eventType, null, status.robotId(), data);
    }

    public void teleopAck(Long houseId, String sessionId, long sequence, boolean accepted,
                          String status, String errorCode, String message) {
        if (houseId == null || sessionId == null || sessionId.isBlank()) return;
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("sessionId", sessionId);
        data.put("sequence", sequence);
        data.put("accepted", accepted);
        data.put("status", status == null ? "" : status);
        if (errorCode != null && !errorCode.isBlank()) data.put("errorCode", errorCode);
        if (message != null && !message.isBlank()) data.put("message", message);
        send(houseId, StompDestinations.ROBOT, "robot.teleop.ack", null, null, data);
    }

    public void operationAck(Long houseId, Long robotId, String requestId, String operation, boolean accepted,
                             String status, Instant observedAt) {
        if (houseId == null || requestId == null || requestId.isBlank()) return;
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("requestId", requestId);
        data.put("operation", operation);
        data.put("accepted", accepted);
        data.put("status", status == null ? "" : status);
        data.put("observedAt", observedAt == null ? null : observedAt.toString());
        send(houseId, StompDestinations.ROBOT, "robot.operation.ack", null, robotId, data);
    }

    public void alertCreated(Alert alert, Long houseId) {
        alertCreated(alert, houseId, null);
    }

    public void alertCreated(Alert alert, Long houseId, com.hsmibot.media.entity.Media evidence) {
        if (alert == null || houseId == null) return;
        Map<String, Object> data = new LinkedHashMap<>();
        if (alert.getAlertId() != null) data.put("alertId", alert.getAlertId());
        data.put("type", String.valueOf(alert.getAlertType()));
        data.put("severity", String.valueOf(alert.getSeverity()));
        data.put("title", alert.getTitle() == null ? "" : alert.getTitle());
        data.put("status", String.valueOf(alert.getStatus()));
        data.put("message", alert.getMessage());
        data.put("createdAt", alert.getCreatedAt() == null ? null : alert.getCreatedAt().toString());
        if (alert.getFirstDetectedAt() != null) data.put("firstDetectedAt", alert.getFirstDetectedAt());
        if (evidence != null) {
            data.put("mediaId", evidence.getMediaId());
            data.put("evidenceStatus", evidence.getUploadStatus());
        }
        putLocation(data, alert);
        Long missionId = alert.getMissionEvent() == null || alert.getMissionEvent().getMission() == null
                ? null : alert.getMissionEvent().getMission().getMissionId();
        String dedupeKey = alert.getDedupeKey();
        boolean fire = dedupeKey != null && dedupeKey.startsWith("live-fire-event:");
        if (fire) data.put("eventKey", dedupeKey.substring(dedupeKey.indexOf(':', "live-fire-event:".length()) + 1));
        afterCommit(() -> {
            send(houseId, StompDestinations.ALERTS, "alert.created", missionId, alert.getRobotId(), data);
            if (fire) {
                org.slf4j.LoggerFactory.getLogger(HouseRealtimePublisher.class).info(
                        "FIRE_STOMP_PUBLISHED eventKey={} alertId={}", data.get("eventKey"), alert.getAlertId());
            }
        });
    }

    /** Severity, evidence or location update for an existing alert (same alertId). */
    public void alertUpdated(Alert alert, Long houseId, String previousSeverity, String newSeverity, String reason) {
        if (alert == null || houseId == null) return;
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("alertId", alert.getAlertId());
        data.put("type", String.valueOf(alert.getAlertType()));
        data.put("severity", String.valueOf(alert.getSeverity()));
        data.put("previousSeverity", previousSeverity);
        data.put("newSeverity", newSeverity);
        data.put("reason", reason == null ? "" : reason);
        data.put("title", alert.getTitle() == null ? "" : alert.getTitle());
        data.put("status", String.valueOf(alert.getStatus()));
        data.put("message", alert.getMessage() == null ? "" : alert.getMessage());
        putLocation(data, alert);
        afterCommit(() -> send(houseId, StompDestinations.ALERTS, "alert.updated", null, alert.getRobotId(), data));
    }

    private static void putLocation(Map<String, Object> data, Alert alert) {
        if (alert.getZoneNameSnapshot() != null) data.put("zoneNameSnapshot", alert.getZoneNameSnapshot());
        if (alert.getLocationStatus() != null) data.put("locationStatus", alert.getLocationStatus());
        if (alert.getLocationSource() != null) data.put("locationSource", alert.getLocationSource());
        if (alert.getPoseTimestamp() != null) data.put("locationTimestamp", alert.getPoseTimestamp().toString());
        if (alert.getObservationTimestamp() != null) data.put("eventAt", alert.getObservationTimestamp().toString());
        if (alert.getLocationResolvedAt() != null) data.put("locationResolvedAt", alert.getLocationResolvedAt().toString());
        if (alert.getMapId() != null) data.put("mapId", alert.getMapId());
        if (alert.getLocationMapHash() != null) data.put("mapHash", alert.getLocationMapHash());
        if (alert.getZone() != null) data.put("zoneId", alert.getZone().getZoneId());
        if (alert.getPositionX() != null) data.put("positionX", alert.getPositionX());
        if (alert.getPositionY() != null) data.put("positionY", alert.getPositionY());
        if (alert.getRobotYaw() != null) data.put("robotYaw", alert.getRobotYaw());
        if (alert.getCategory() != null) data.put("category", alert.getCategory());
    }

    public void alertRead(Long houseId, Long alertId, Long accountId, boolean read, java.time.LocalDateTime readAt) {
        if (houseId == null || alertId == null) return;
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("alertId", alertId);
        data.put("accountId", accountId);
        data.put("read", read);
        data.put("readAt", readAt == null ? null : readAt.toString());
        afterCommit(() -> send(houseId, StompDestinations.ALERTS, "alert.read", null, null, data));
    }

    public void alertReadAll(Long houseId, Long accountId, java.time.LocalDateTime readAt, int markedCount) {
        if (houseId == null) return;
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("houseId", houseId);
        data.put("accountId", accountId);
        data.put("readAt", readAt == null ? null : readAt.toString());
        data.put("markedCount", markedCount);
        afterCommit(() -> send(houseId, StompDestinations.ALERTS, "alert.read_all", null, null, data));
    }

    /** Fired after alert retention permanently removes older alerts for a house. */
    public void alertsDeleted(Long houseId, java.util.Collection<Long> alertIds) {
        if (houseId == null || alertIds == null || alertIds.isEmpty()) return;
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("alertIds", List.copyOf(alertIds));
        data.put("count", alertIds.size());
        afterCommit(() -> send(houseId, StompDestinations.ALERTS, "alert.deleted", null, null, data));
    }

    public void memberEvent(Long houseId, String eventType, Map<String, Object> data) {
        if (houseId == null) return;
        afterCommit(() -> send(houseId, StompDestinations.MEMBERS, eventType, null, null, data));
    }

    /** Live MJPEG face recognition overlay; never a Mission Event. */
    public void recognition(Long houseId, Long robotId, String eventType, Map<String, Object> data) {
        if (houseId == null) return;
        afterCommit(() -> send(houseId, StompDestinations.RECOGNITION, eventType, null, robotId, data));
    }

    private void send(Long houseId, String channel, String eventType, Long missionId, Long robotId, Map<String, Object> data) {
        messaging.convertAndSend(StompDestinations.topic(houseId, channel),
                new RealtimeEvent(UUID.randomUUID().toString(), eventType, Instant.now(), houseId, missionId, robotId, data));
    }

    private static Long houseId(Mission mission) {
        if (mission == null || mission.getRobot() == null || mission.getRobot().getHouse() == null) return null;
        return mission.getRobot().getHouse().getHouseId();
    }

    private static void afterCommit(Runnable task) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            task.run();
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCommit() { task.run(); }
        });
    }
}
