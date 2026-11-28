package com.hsmibot.mission.emergency;

import com.hsmibot.mission.entity.Mission;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;
import java.util.*;

/**
 * Targeted read/merge helpers for {@code mission.context_json.emergency}.
 * Always preserve sibling keys such as {@code steps}.
 */
public final class EmergencyContexts {
    public static final String KEY = "emergency";
    public static final String PHASE_TRIGGERED = "TRIGGERED";
    public static final String PHASE_PAUSING = "PAUSING_MISSION";
    public static final String PHASE_PAUSED = "PAUSED_EMERGENCY";
    public static final String PHASE_PAUSE_FAILED = "PAUSE_FAILED";
    public static final String PHASE_SELECTING_SAFE = "SELECTING_SAFE";
    public static final String PHASE_RETREATING = "RETREATING";
    public static final String PHASE_AT_SAFE = "AT_SAFE_WAITING";
    public static final String PHASE_RESUMING = "RESUMING";
    public static final String PHASE_RESUME_BLOCKED = "RESUME_BLOCKED";
    public static final String REASON_FIRE = "FIRE_DETECTED";

    private EmergencyContexts() {}

    @SuppressWarnings("unchecked")
    public static LinkedHashMap<String, Object> root(JsonMapper json, Mission m) {
        String raw = m.getContextJson();
        if (raw == null || raw.isBlank()) return new LinkedHashMap<>();
        return json.readValue(raw, new TypeReference<LinkedHashMap<String, Object>>() {});
    }

    @SuppressWarnings("unchecked")
    public static LinkedHashMap<String, Object> emergency(Map<String, Object> root) {
        Object value = root.get(KEY);
        if (value instanceof Map<?, ?> map) return new LinkedHashMap<>((Map<String, Object>) map);
        return new LinkedHashMap<>();
    }

    public static boolean active(Map<String, Object> emergency) {
        if (emergency == null || emergency.isEmpty()) return false;
        Object phase = emergency.get("phase");
        return PHASE_TRIGGERED.equals(phase) || PHASE_PAUSING.equals(phase) || PHASE_PAUSED.equals(phase)
                || PHASE_PAUSE_FAILED.equals(phase) || PHASE_SELECTING_SAFE.equals(phase)
                || PHASE_RETREATING.equals(phase) || PHASE_AT_SAFE.equals(phase)
                || PHASE_RESUMING.equals(phase) || PHASE_RESUME_BLOCKED.equals(phase);
    }

    public static void putEmergency(JsonMapper json, Mission m, Map<String, Object> emergency) {
        var root = root(json, m);
        root.put(KEY, emergency);
        m.setContextJson(json.writeValueAsString(root));
    }

    public static void clearEmergency(JsonMapper json, Mission m) {
        var root = root(json, m);
        root.remove(KEY);
        m.setContextJson(json.writeValueAsString(root));
    }

    /** True when Phase 3 retreat is in flight — resolve may only record intent. */
    public static boolean retreating(Map<String, Object> emergency) {
        if (emergency == null || emergency.isEmpty()) return false;
        Object phase = emergency.get("phase");
        return PHASE_RETREATING.equals(phase) || PHASE_SELECTING_SAFE.equals(phase);
    }

    public static boolean resumablePausePhase(Map<String, Object> emergency) {
        if (emergency == null) return false;
        Object phase = emergency.get("phase");
        return PHASE_PAUSED.equals(phase) || PHASE_AT_SAFE.equals(phase) || PHASE_PAUSE_FAILED.equals(phase);
    }
}
