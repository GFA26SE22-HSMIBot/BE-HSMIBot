package com.hsmibot.mission.emergency;

import com.hsmibot.navigation.LocalizationService;
import com.hsmibot.workflow.mqtt.MqttSettings;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;
import java.util.Objects;

/**
 * After emergency pause is durable, request robot-initiated safe selection (ops channel).
 */
@Service
public class FireEmergencyRetreatService {
    private static final Logger log = LoggerFactory.getLogger(FireEmergencyRetreatService.class);
    public static final String OPERATION_SELECT = EmergencyOperationAckService.OP_SELECT;

    private final LocalizationService operations;
    private final MqttSettings mqtt;
    private final JsonMapper json;

    public FireEmergencyRetreatService(LocalizationService operations, MqttSettings mqtt, JsonMapper json) {
        this.operations = operations;
        this.mqtt = mqtt;
        this.json = json;
    }

    public void afterPauseConfirmed(Long houseId, Long robotId, Long missionId, String sessionId, Long alertId) {
        if (houseId == null || robotId == null || sessionId == null) return;
        afterCommit(() -> publishSelect(houseId, robotId, missionId, sessionId, alertId));
    }

    private void publishSelect(Long houseId, Long robotId, Long missionId, String sessionId, Long alertId) {
        if (!mqtt.isEnabled() || !Objects.equals(mqtt.getRobotDatabaseId(), robotId)) {
            log.warn("EMERGENCY_SELECT_SKIPPED robotId={} — MQTT not bound", robotId);
            return;
        }
        try {
            ObjectNode params = json.createObjectNode()
                    .put("sessionId", sessionId)
                    .put("missionId", missionId)
                    .put("alertId", alertId);
            operations.publish(houseId, robotId, OPERATION_SELECT, params);
            log.info("EMERGENCY_SELECT_PUBLISHED missionId={} sessionId={}", missionId, sessionId);
        } catch (RuntimeException ex) {
            log.warn("EMERGENCY_SELECT_PUBLISH_FAILED missionId={} sessionId={}: {}", missionId, sessionId, ex.toString());
        }
    }

    public void publishRetreat(Long houseId, Long robotId, Long missionId, String sessionId, Long endpointId) {
        if (!mqtt.isEnabled() || !Objects.equals(mqtt.getRobotDatabaseId(), robotId)) return;
        try {
            ObjectNode params = json.createObjectNode()
                    .put("sessionId", sessionId)
                    .put("missionId", missionId);
            if (endpointId != null) params.put("selectedSafeEndpointId", endpointId);
            params.put("retreatTimeoutSeconds", 120);
            operations.publish(houseId, robotId, EmergencyOperationAckService.OP_RETREAT, params);
        } catch (RuntimeException ex) {
            log.warn("EMERGENCY_RETREAT_PUBLISH_FAILED missionId={}: {}", missionId, ex.toString());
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