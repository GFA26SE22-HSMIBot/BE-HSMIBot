package com.hsmibot.workflow.mqtt;

import tools.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.TreeMap;

/** Stable SHA-256 over sorted STEP_RESULT / COMMAND_ACK JSON properties (same as durable receipts). */
final class MqttPayloadHashes {
    private MqttPayloadHashes() {}

    static String hash(JsonNode n) {
        var sorted = new TreeMap<String, JsonNode>();
        n.properties().forEach(e -> sorted.put(e.getKey(), e.getValue()));
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(sorted.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
