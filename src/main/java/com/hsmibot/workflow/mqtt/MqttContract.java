package com.hsmibot.workflow.mqtt;

import com.hsmibot.common.api.ApiException;
import com.hsmibot.workflow.entity.GatewayCommand;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import java.util.Set;

/** Shared wire contract is also published in docs/mqtt-v2.schema.json. No transport secrets in JSON. */
@Component
public class MqttContract {
    public static final String ROBOT = "hsmibot";
    /** The only FAILED error a Robot emits for a Backend CANCEL; it maps to CANCELLED, never to a wire status. */
    public static final String CANCELED_BY_BACKEND = "CANCELED_BY_BACKEND";
    private static final Set<String> TELEMETRY = Set.of("schemaVersion","type","robotId","bootId","sequence","sentAt",
            "pose","batteryMillivolts","navigation");
    private final JsonMapper json;
    public MqttContract(JsonMapper json) { this.json = json; }

    private static JsonNode strict(byte[] payload) {
        if (payload.length == 0 || payload.length > 4096) throw invalid();
        try {
            // Reject duplicate JSON properties, coercions, unknown fields and trailing JSON.
            return JsonMapper.builder().enable(tools.jackson.core.StreamReadFeature.STRICT_DUPLICATE_DETECTION)
                    .enable(tools.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build().readTree(payload);
        } catch (Exception e) { throw invalid(); }
    }

    public JsonNode parse(byte[] payload, String expectedType) {
        final JsonNode n = strict(payload);
        Set<String> fields = "COMMAND_ACK".equals(expectedType)
                ? Set.of("schemaVersion","type","robotId","commandId","missionId","missionStepId","status")
                : Set.of("schemaVersion","type","robotId","commandId","missionId","missionStepId","status","output","error");
        if (!n.isObject() || !n.propertyNames().equals(fields)
                || !n.path("schemaVersion").isIntegralNumber() || !n.path("schemaVersion").canConvertToInt() || n.path("schemaVersion").asInt() != 2
                || !expectedType.equals(n.path("type").asText()) || !ROBOT.equals(n.path("robotId").asText())) throw invalid();
        for (String key : Set.of("commandId","missionId","missionStepId"))
            if (!n.path(key).isIntegralNumber() || !n.path(key).canConvertToLong() || n.path(key).asLong() <= 0) throw invalid();
        if ("COMMAND_ACK".equals(expectedType)) {
            if (!"RECEIVED".equals(n.path("status").asText())) throw invalid();
        } else if ("SUCCEEDED".equals(n.path("status").asText())) {
            // The persisted command decides which of the two success shapes is acceptable.
            var out = n.path("output");
            boolean wait = out.isObject() && out.size() == 1 && out.path("duration_seconds").isIntegralNumber()
                    && out.path("duration_seconds").canConvertToInt() && out.path("duration_seconds").asInt() == 1;
            boolean navigation = out.isObject() && out.size() == 1 && "MOVE_TO_POINT".equals(out.path("action").asText());
            if ((!wait && !navigation) || !n.path("error").isNull()) throw invalid();
        } else if ("FAILED".equals(n.path("status").asText())) {
            if (!n.path("output").isNull() || !n.path("error").isTextual()
                    || n.path("error").asText().isBlank() || n.path("error").asText().codePointCount(0,n.path("error").asText().length()) > 256) throw invalid();
        } else throw invalid();
        return n;
    }

    public static boolean isNavigation(GatewayCommand c) {
        return "NAVIGATE".equals(c.getMissionStep().getStepType()) && "MOVE_TO_POINT".equals(c.getAction());
    }
    /** Navigation input is the payload until the first publication freezes the complete COMMAND body there. */
    public JsonNode navigationInput(GatewayCommand c) {
        var stored = json.readTree(c.getPayload());
        return NavigationPayload.validate(stored.has("type") ? stored.path("input") : stored);
    }
    public String command(GatewayCommand c) {
        var n = identity(c, "COMMAND");
        if (isNavigation(c)) {
            n.put("stepType", "NAVIGATE"); n.put("action", "MOVE_TO_POINT");
            n.set("input", navigationInput(c));
        } else {
            n.put("stepType", "CONDITION"); n.put("action", "WAIT");
            n.putObject("input").put("duration_seconds", 1);
        }
        n.put("expiresAt", c.getExpiresAt().atZone(java.time.ZoneOffset.UTC).toInstant().toString());
        return n.toString();
    }
    public String resultAck(GatewayCommand c) {
        return identity(c, "RESULT_ACK").put("status", "ACCEPTED").toString();
    }
    /** Exactly the common identity: a CANCEL can only stop the identified execution. */
    public String cancel(GatewayCommand c) {
        return identity(c, "CANCEL").toString();
    }
    private tools.jackson.databind.node.ObjectNode identity(GatewayCommand c, String type) {
        return json.createObjectNode().put("schemaVersion", 2).put("type", type).put("robotId", ROBOT)
                .put("commandId", c.getCommandId()).put("missionId", c.getMissionStep().getMissionTask().getMission().getMissionId())
                .put("missionStepId", c.getMissionStep().getMissionStepId());
    }

    public JsonNode telemetry(byte[] payload) {
        var n = strict(payload);
        if (!n.isObject() || !n.propertyNames().equals(TELEMETRY)
                || !n.path("schemaVersion").isIntegralNumber() || n.path("schemaVersion").asInt() != 2
                || !"TELEMETRY".equals(n.path("type").asText()) || !ROBOT.equals(n.path("robotId").asText())
                || !n.path("bootId").isTextual() || !n.path("bootId").asText().matches("[0-9a-f]{32}")
                || !n.path("sequence").isIntegralNumber() || !n.path("sequence").canConvertToLong() || n.path("sequence").asLong() <= 0
                || !n.path("sentAt").isTextual()) throw invalid();
        try { java.time.Instant.parse(n.path("sentAt").asText()); } catch (Exception e) { throw invalid(); }
        var pose = n.path("pose");
        if (!pose.isNull()) {
            if (!pose.isObject() || !pose.propertyNames().equals(Set.of("frameId","x","y","yaw","ageMs"))
                    || !"map".equals(pose.path("frameId").asText())
                    || !bounded(pose.path("x"), 1000) || !bounded(pose.path("y"), 1000) || !bounded(pose.path("yaw"), Math.PI + 1e-6)
                    || !pose.path("ageMs").isIntegralNumber() || pose.path("ageMs").asLong() < 0 || pose.path("ageMs").asLong() > 60000)
                throw invalid();
        }
        var battery = n.path("batteryMillivolts");
        if (!battery.isNull() && (!battery.isIntegralNumber() || battery.asLong() <= 0 || battery.asLong() > 65535)) throw invalid();
        var navigation = n.path("navigation");
        if (!navigation.isNull() && (!navigation.isObject() || !navigation.propertyNames().equals(Set.of("armed","faulted","graphReady"))
                || !navigation.path("armed").isBoolean() || !navigation.path("faulted").isBoolean()
                || !navigation.path("graphReady").isBoolean())) throw invalid();
        return n;
    }
    private static boolean bounded(JsonNode value, double limit) {
        return value.isNumber() && Double.isFinite(value.asDouble()) && Math.abs(value.asDouble()) <= limit;
    }
    public static ApiException invalid() {
        return new ApiException(HttpStatus.BAD_REQUEST, "MQTT_PAYLOAD_INVALID", "MQTT payload không đúng contract v2.");
    }
}
