package com.hsmibot.workflow.mqtt;

import com.hsmibot.common.api.ApiException;
import com.hsmibot.workflow.entity.GatewayCommand;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import java.time.ZoneId;
import java.util.Set;

/** Shared wire contract is also published in docs/mqtt-v2.schema.json. No transport secrets in JSON. */
@Component
public class MqttContract {
    public static final String ROBOT = "hsmibot";
    private final JsonMapper json;
    public MqttContract(JsonMapper json) { this.json = json; }

    public JsonNode parse(byte[] payload, String expectedType) {
        if (payload.length == 0 || payload.length > 4096) throw invalid();
        final JsonNode n;
        try {
            // Reject duplicate JSON properties, coercions, unknown fields and trailing JSON.
            n = JsonMapper.builder().enable(tools.jackson.core.StreamReadFeature.STRICT_DUPLICATE_DETECTION)
                    .enable(tools.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build().readTree(payload);
        } catch (Exception e) { throw invalid(); }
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
            var out = n.path("output");
            if (!out.isObject() || out.size() != 1 || !out.path("duration_seconds").isIntegralNumber()
                    || !out.path("duration_seconds").canConvertToInt() || out.path("duration_seconds").asInt() != 1 || !n.path("error").isNull()) throw invalid();
        } else if ("FAILED".equals(n.path("status").asText())) {
            if (!n.path("output").isNull() || !n.path("error").isTextual()
                    || n.path("error").asText().isBlank() || n.path("error").asText().codePointCount(0,n.path("error").asText().length()) > 256) throw invalid();
        } else throw invalid();
        return n;
    }

    public String command(GatewayCommand c) {
        var n = identity(c, "COMMAND");
        n.put("stepType", "CONDITION"); n.put("action", "WAIT");
        n.putObject("input").put("duration_seconds", 1);
        n.put("expiresAt", c.getExpiresAt().atZone(java.time.ZoneOffset.UTC).toInstant().toString());
        return n.toString();
    }
    public String resultAck(GatewayCommand c) {
        return identity(c, "RESULT_ACK").put("status", "ACCEPTED").toString();
    }
    private tools.jackson.databind.node.ObjectNode identity(GatewayCommand c, String type) {
        return json.createObjectNode().put("schemaVersion", 2).put("type", type).put("robotId", ROBOT)
                .put("commandId", c.getCommandId()).put("missionId", c.getMissionStep().getMissionTask().getMission().getMissionId())
                .put("missionStepId", c.getMissionStep().getMissionStepId());
    }
    public static ApiException invalid() {
        return new ApiException(HttpStatus.BAD_REQUEST, "MQTT_PAYLOAD_INVALID", "MQTT payload không đúng contract v2.");
    }
}
