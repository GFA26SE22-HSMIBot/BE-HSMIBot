package com.hsmibot.mapping.studio;

import com.hsmibot.common.api.ApiException;
import com.hsmibot.workflow.mqtt.MqttContract;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import static org.assertj.core.api.Assertions.*;

/** Strict telemetry {@code mode} contract (mapping-studio-v1 section 3) and the new OPERATION names, no Spring context. */
class TelemetryModeContractTest {
    final MqttContract contract = new MqttContract(JsonMapper.builder().build());
    static final String VALID = "{\"mode\":\"MAPPING\",\"state\":\"ACTIVE\",\"activeMap\":\"map_apartment_20261104\",\"previousMap\":null,"
            + "\"maps\":[\"map_apartment_20261104\",\"home_20261110\"],\"lastRequestId\":\"3f0c2a8e-6b1d-4c1e-9a55-0d7f1d7f6a01\","
            + "\"lastResult\":\"MAP_SAVED\",\"ageMs\":800}";

    static String telemetry(String mode) {
        return "{\"schemaVersion\":2,\"type\":\"TELEMETRY\",\"robotId\":\"hsmibot\",\"bootId\":\"" + "a".repeat(32) + "\",\"sequence\":1,"
                + "\"sentAt\":\"2026-11-10T12:00:00Z\",\"pose\":null,\"batteryMillivolts\":null,\"navigation\":null"
                + (mode == null ? "" : ",\"mode\":" + mode) + "}";
    }
    boolean accepted(String mode) {
        try { contract.telemetry(telemetry(mode).getBytes()); return true; } catch (ApiException e) { return false; }
    }
    static String with(String key, String value) {
        return VALID.replaceFirst("\"" + key + "\":(\\[[^\\]]*\\]|\"[^\"]*\"|null|\\d+)", "\"" + key + "\":" + java.util.regex.Matcher.quoteReplacement(value));
    }

    @Test void validAbsentAndNullModeAreAccepted() {
        assertThat(contract.telemetry(telemetry(VALID).getBytes()).path("mode").path("maps").size()).isEqualTo(2);
        assertThat(contract.telemetry(telemetry(null).getBytes()).has("mode")).isFalse();
        assertThat(contract.telemetry(telemetry("null").getBytes()).path("mode").isNull()).isTrue();
        assertThat(accepted(with("activeMap", "null"))).isTrue();
        assertThat(accepted(with("lastRequestId", "null"))).isTrue();
        assertThat(accepted(with("lastResult", "null"))).isTrue();
        assertThat(accepted(with("maps", "[]"))).isTrue();
        assertThat(accepted(with("state", "\"SWITCHING\""))).isTrue();
        assertThat(accepted(with("ageMs", "60000"))).isTrue();
        assertThat(accepted(with("previousMap", "\"Legacy-Map_1\""))).isTrue();
        assertThat(accepted(VALID.replace("}", ",\"driveMode\":\"AUTO\"}"))).isTrue();
        assertThat(accepted(VALID.replace("}", ",\"driveMode\":null}"))).isTrue();
        assertThat(accepted(VALID.replace("}", ",\"driveMode\":\"FAST\"}"))).isFalse();
    }

    @Test void everyFieldIsBounded() {
        assertThat(accepted(with("mode", "\"IDLE\""))).isFalse();
        assertThat(accepted(with("mode", "null"))).isFalse();
        assertThat(accepted(with("state", "\"DONE\""))).isFalse();
        assertThat(accepted(with("activeMap", "\"1map\""))).isFalse();
        assertThat(accepted(with("activeMap", "\"" + "m".repeat(65) + "\""))).isFalse();
        assertThat(accepted(with("previousMap", "\"../etc\""))).isFalse();
        assertThat(accepted(with("maps", "[\"a\",\"a\"]"))).as("unique").isFalse();
        assertThat(accepted(with("maps", "[1]"))).isFalse();
        assertThat(accepted(with("maps", "null"))).isFalse();
        var many = new StringBuilder("[");
        for (int i = 0; i < 33; i++) many.append(i == 0 ? "" : ",").append("\"m").append(i).append('"');
        assertThat(accepted(with("maps", many.append(']').toString()))).as("<= 32").isFalse();
        assertThat(accepted(with("maps", many.toString().replace(",\"m32\"", "")))).isTrue();
        assertThat(accepted(with("lastRequestId", "\"3F0C2A8E-6B1D-4C1E-9A55-0D7F1D7F6A01\""))).as("lower-case UUID").isFalse();
        assertThat(accepted(with("lastResult", "\"map_saved\""))).isFalse();
        assertThat(accepted(with("lastResult", "\"" + "A".repeat(81) + "\""))).isFalse();
        assertThat(accepted(with("ageMs", "60001"))).isFalse();
        assertThat(accepted(with("ageMs", "-1"))).isFalse();
        assertThat(accepted(with("ageMs", "1.5"))).isFalse();
        assertThat(accepted(VALID.replace("}", ",\"extra\":1}"))).as("unknown key").isFalse();
        assertThat(accepted(VALID.replace(",\"ageMs\":800", ""))).as("missing key").isFalse();
        assertThat(accepted("[]")).isFalse();
    }

    @Test void mappingOperationsAreKnownToOperationAckValidation() {
        for (var op : java.util.List.of("START_MAPPING", "STOP_MAPPING", "SAVE_MAP", "APPLY_MAP", "ROLLBACK_MAP")) {
            var ack = "{\"schemaVersion\":2,\"type\":\"OPERATION_ACK\",\"robotId\":\"hsmibot\",\"requestId\":\"3f0c2a8e-6b1d-4c1e-9a55-0d7f1d7f6a01\","
                    + "\"operation\":\"" + op + "\",\"accepted\":true,\"status\":\"MODE_CHANGE_REQUESTED\",\"observedAt\":\"2026-11-10T12:00:00Z\"}";
            assertThat(contract.operationAck(ack.getBytes()).path("operation").asText()).isEqualTo(op);
        }
    }
}
