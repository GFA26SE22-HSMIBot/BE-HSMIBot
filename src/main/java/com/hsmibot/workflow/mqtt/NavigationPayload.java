package com.hsmibot.workflow.mqtt;

import tools.jackson.databind.JsonNode;
import java.util.Set;

/** Robot FULL-01D full_protocol.parameters; deliberately separate from canonical WAIT. */
public final class NavigationPayload {
    public static final int MAX_TIMEOUT_SECONDS = 600;
    private NavigationPayload() {}
    public static JsonNode validate(JsonNode n) {
        var required = Set.of("x", "y", "yaw", "timeout_seconds");
        var allowed = Set.of("x", "y", "yaw", "timeout_seconds", "frame_id", "max_speed");
        if (n == null || !n.isObject() || !n.propertyNames().containsAll(required)
                || !allowed.containsAll(n.propertyNames())) throw MqttContract.invalid();
        number(n, "x", -1000, 1000); number(n, "y", -1000, 1000);
        number(n, "yaw", -Math.PI, Math.PI);
        // The Robot's Nav2 execution deadline for this goal, from goal acceptance; PATROL_ZONE caps
        // each of its own legs separately in PatrolZoneHandler.
        if (!n.path("timeout_seconds").isIntegralNumber() || !n.path("timeout_seconds").canConvertToInt()
                || n.path("timeout_seconds").asInt() < 1
                || n.path("timeout_seconds").asInt() > MAX_TIMEOUT_SECONDS)
            throw MqttContract.invalid();
        if (n.has("frame_id") && (!n.path("frame_id").isTextual() || !"map".equals(n.path("frame_id").asText())))
            throw MqttContract.invalid();
        if (n.has("max_speed")) {
            number(n, "max_speed", 0, .2);
            if (n.path("max_speed").asDouble() <= 0) throw MqttContract.invalid();
        }
        return n;
    }
    private static void number(JsonNode n, String key, double min, double max) {
        double value = n.path(key).asDouble();
        if (!n.path(key).isNumber() || !Double.isFinite(value) || value < min || value > max)
            throw MqttContract.invalid();
    }
}
