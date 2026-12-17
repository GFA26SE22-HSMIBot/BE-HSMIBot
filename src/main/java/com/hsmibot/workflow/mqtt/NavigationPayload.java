package com.hsmibot.workflow.mqtt;

import tools.jackson.databind.JsonNode;
import java.util.Set;

/** Robot FULL-01D full_protocol.parameters; deliberately separate from canonical WAIT. */
public final class NavigationPayload {
    public static final int MAX_TIMEOUT_SECONDS = 600;
    /** Robot full_protocol.speed_zones bounds. */
    public static final int SPEED_ZONES_MAX = 8, SPEED_ZONE_VERTICES_MAX = 8;
    /** Mission angular ceiling; SPEED-zone rotation may be lower once the Robot enforces it. */
    public static final double ROBOT_MAX_ANGULAR = 0.5, SPEED_ZONE_MIN_ANGULAR = 0.10, SPEED_ZONE_MAX_ANGULAR = 0.8;
    /** Leaves room for the COMMAND envelope inside the Robot's 4096-byte limit. */
    public static final int MAX_INPUT_BYTES = 3800;
    private NavigationPayload() {}
    public static JsonNode validate(JsonNode n) {
        var required = Set.of("x", "y", "yaw", "timeout_seconds");
        var allowed = Set.of("x", "y", "yaw", "timeout_seconds", "frame_id", "max_speed", "max_angular", "speed_zones");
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
            number(n, "max_speed", 0, .25);
            if (n.path("max_speed").asDouble() <= 0) throw MqttContract.invalid();
        }
        if (n.has("max_angular")) {
            number(n, "max_angular", 0, ROBOT_MAX_ANGULAR);
            if (n.path("max_angular").asDouble() <= 0) throw MqttContract.invalid();
        }
        if (n.has("speed_zones")) speedZones(n.path("speed_zones"));
        return n;
    }
    /** Same rules as the Robot: 1..8 zones of {max_speed (0,0.25], max_angular [0.10,0.8], polygon of 3..8 [x,y] with area}. */
    public static void speedZones(JsonNode zones) {
        if (!zones.isArray() || zones.isEmpty() || zones.size() > SPEED_ZONES_MAX) throw MqttContract.invalid();
        for (var z : zones) {
            if (!z.isObject() || !z.propertyNames().equals(Set.of("max_speed", "max_angular", "polygon"))) throw MqttContract.invalid();
            number(z, "max_speed", 0, .25); number(z, "max_angular", SPEED_ZONE_MIN_ANGULAR, SPEED_ZONE_MAX_ANGULAR);
            if (z.path("max_speed").asDouble() <= 0) throw MqttContract.invalid();
            var polygon = z.path("polygon");
            if (!polygon.isArray() || polygon.size() < 3 || polygon.size() > SPEED_ZONE_VERTICES_MAX) throw MqttContract.invalid();
            double area = 0;
            for (int i = 0; i < polygon.size(); i++) {
                var p = polygon.get(i); var q = polygon.get((i + 1) % polygon.size());
                for (var v : new JsonNode[]{p, q})
                    if (!v.isArray() || v.size() != 2 || !coordinate(v.get(0)) || !coordinate(v.get(1))) throw MqttContract.invalid();
                area += p.get(0).asDouble() * q.get(1).asDouble() - q.get(0).asDouble() * p.get(1).asDouble();
            }
            if (Math.abs(area) < 1e-9) throw MqttContract.invalid();
        }
    }
    public static void requireFits(JsonNode input) {
        if (input.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8).length > MAX_INPUT_BYTES)
            throw com.hsmibot.house.service.HouseAccess.error(409, "NAVIGATION_PAYLOAD_TOO_LARGE",
                "Lệnh điều hướng vượt giới hạn 4096 byte của MQTT; giảm số Endpoint hoặc Zone giới hạn tốc độ.");
    }
    private static boolean coordinate(JsonNode v) {
        return v.isNumber() && Double.isFinite(v.asDouble()) && Math.abs(v.asDouble()) <= 1000;
    }
    private static void number(JsonNode n, String key, double min, double max) {
        double value = n.path(key).asDouble();
        if (!n.path(key).isNumber() || !Double.isFinite(value) || value < min || value > max)
            throw MqttContract.invalid();
    }
}
