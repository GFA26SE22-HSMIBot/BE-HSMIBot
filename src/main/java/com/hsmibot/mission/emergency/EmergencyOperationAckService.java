package com.hsmibot.mission.emergency;

import com.hsmibot.mission.execution.MissionExecutionService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import java.util.LinkedHashMap;

/**
 * Merge Phase 3 EMERGENCY_SELECT_SAFE / EMERGENCY_RETREAT OPERATION_ACK detail into context_json.emergency.
 * After SAFE_SELECTED, dispatch EMERGENCY_RETREAT so retreat is not stuck waiting for a manual ops call.
 */
@Service
public class EmergencyOperationAckService {
    private static final Logger log = LoggerFactory.getLogger(EmergencyOperationAckService.class);
    public static final String OP_SELECT = "EMERGENCY_SELECT_SAFE";
    public static final String OP_RETREAT = "EMERGENCY_RETREAT";

    private final MissionExecutionService execution;
    private final JsonMapper json;
    private final org.springframework.beans.factory.ObjectProvider<FireEmergencyRetreatService> retreat;

    public EmergencyOperationAckService(MissionExecutionService execution, JsonMapper json,
                                        org.springframework.beans.factory.ObjectProvider<FireEmergencyRetreatService> retreat) {
        this.execution = execution;
        this.json = json;
        this.retreat = retreat;
    }

    /**
     * Idempotent merge when the Robot ACKs a fire-emergency operation (QoS 1, not retained).
     */
    @Transactional
    public void acceptAck(JsonNode ack) {
        String operation = ack.path("operation").asText();
        if (!OP_SELECT.equals(operation) && !OP_RETREAT.equals(operation)) return;
        JsonNode detail = ack.path("detail");
        if (detail.isMissingNode() || !detail.isObject()) return;
        String sessionId = detail.path("sessionId").asText(null);
        if (sessionId == null || sessionId.isBlank()) return;
        if (!detail.hasNonNull("missionId")) {
            log.info("EMERGENCY_ACK_NO_MISSION_ID sessionId={} operation={}", sessionId, operation);
            return;
        }
        long missionId = detail.path("missionId").asLong();
        var m = execution.lock(missionId);
        var emergency = EmergencyContexts.emergency(EmergencyContexts.root(json, m));
        if (!sessionId.equals(String.valueOf(emergency.get("sessionId")))) {
            log.warn("EMERGENCY_ACK_SESSION_MISMATCH missionId={} operation={}", missionId, operation);
            return;
        }
        Long houseId = emergency.get("houseId") instanceof Number h ? h.longValue() : null;
        Long robotId = emergency.get("robotId") instanceof Number r ? r.longValue() : null;
        Long selectedEndpointId = null;
        if (OP_SELECT.equals(operation)) {
            String selStatus = detail.path("status").asText();
            if ("SAFE_SELECTED".equals(selStatus))
                emergency.put("phase", EmergencyContexts.PHASE_RETREATING);
            else if ("RETREAT_BLOCKED".equals(selStatus))
                emergency.put("phase", EmergencyContexts.PHASE_PAUSED);
            if (detail.hasNonNull("selectedSafeEndpointId")) {
                selectedEndpointId = detail.path("selectedSafeEndpointId").asLong();
                emergency.put("selectedSafeEndpointId", selectedEndpointId);
            }
            emergency.put("safeSelection", json.convertValue(detail, new tools.jackson.core.type.TypeReference<LinkedHashMap<String, Object>>() {}));
            if ("RETREAT_BLOCKED".equals(detail.path("status").asText()))
                emergency.put("resumeBlockReason", "RETREAT_BLOCKED");
        } else {
            emergency.put("retreat", json.convertValue(detail, new tools.jackson.core.type.TypeReference<LinkedHashMap<String, Object>>() {}));
            String status = detail.path("status").asText();
            if ("RETREAT_SUCCEEDED".equals(status)) {
                emergency.put("phase", EmergencyContexts.PHASE_AT_SAFE);
                if (detail.hasNonNull("selectedSafeEndpointId"))
                    emergency.put("selectedSafeEndpointId", detail.path("selectedSafeEndpointId").asLong());
            } else if ("RETREAT_BLOCKED".equals(status) || "RETREAT_FAILED".equals(status) || "RETREAT_TIMEOUT".equals(status)) {
                emergency.put("resumeBlockReason", status);
                if (!EmergencyContexts.PHASE_AT_SAFE.equals(emergency.get("phase")))
                    emergency.put("phase", EmergencyContexts.PHASE_PAUSED);
            }
        }
        EmergencyContexts.putEmergency(json, m, emergency);
        log.info("EMERGENCY_ACK_MERGED missionId={} operation={} status={}", missionId, operation, ack.path("status").asText());
        if (OP_SELECT.equals(operation) && "SAFE_SELECTED".equals(detail.path("status").asText())
                && houseId != null && robotId != null) {
            var publisher = retreat.getIfAvailable();
            if (publisher != null)
                publisher.publishRetreat(houseId, robotId, missionId, sessionId, selectedEndpointId);
        }
    }
}