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
                || PHASE_PAUSE_FAILED.equals(phase);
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
}
