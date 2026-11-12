package com.hsmibot.robot;

import com.hsmibot.common.api.ApiException;
import com.hsmibot.workflow.mqtt.MqttContract;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.*;

/**
 * The optional telemetry {@code teleop} block: the velocity ceilings the Robot's Gateway will admit,
 * so the Web App offers the speeds the Robot accepts instead of a hard-coded guess. No Spring context.
 */
class TeleopLimitsContractTest {
    final MqttContract contract = new MqttContract(JsonMapper.builder().build());

    static String telemetry(String teleop) {
        return "{\"schemaVersion\":2,\"type\":\"TELEMETRY\",\"robotId\":\"hsmibot\",\"bootId\":\"" + "a".repeat(32) + "\",\"sequence\":1,"
                + "\"sentAt\":\"2026-11-10T12:00:00Z\",\"pose\":null,\"batteryMillivolts\":null,\"navigation\":null"
                + (teleop == null ? "" : ",\"teleop\":" + teleop) + "}";
    }

    boolean accepted(String teleop) {
        try { contract.telemetry(telemetry(teleop).getBytes()); return true; } catch (ApiException e) { return false; }
    }

    @Test void anOlderRobotThatOmitsTheBlockStaysValid() {
        assertThat(contract.telemetry(telemetry(null).getBytes()).has("teleop")).isFalse();
    }

    @Test void theOptInProfileAndTheRefusalValueAreBothCarried() {
        assertThat(accepted("{\"maxLinearSpeed\":0.20,\"maxAngularSpeed\":0.50}")).isTrue();
        assertThat(accepted("{\"maxLinearSpeed\":0.30,\"maxAngularSpeed\":0.50}")).isTrue();
        assertThat(accepted("{\"maxLinearSpeed\":0.30,\"maxAngularSpeed\":0.80}")).isTrue();
        // 0 is the Robot reporting that it refuses Teleop, which must reach the Web App, not be dropped.
        assertThat(accepted("{\"maxLinearSpeed\":0,\"maxAngularSpeed\":0.50}")).isTrue();
        var node = contract.telemetry(telemetry("{\"maxLinearSpeed\":0.30,\"maxAngularSpeed\":0.50}").getBytes());
        assertThat(node.path("teleop").path("maxLinearSpeed").asDouble()).isEqualTo(0.30);
        assertThat(node.path("teleop").path("maxAngularSpeed").asDouble()).isEqualTo(0.50);
    }

    @Test void theMechanicalCeilingBoundsTheReportedOneAndTheShapeIsExact() {
        assertThat(accepted("{\"maxLinearSpeed\":0.51,\"maxAngularSpeed\":0.50}")).isFalse();
        assertThat(accepted("{\"maxLinearSpeed\":-0.10,\"maxAngularSpeed\":0.50}")).isFalse();
        assertThat(accepted("{\"maxLinearSpeed\":0.20,\"maxAngularSpeed\":0.81}")).isFalse();
        assertThat(accepted("{\"maxLinearSpeed\":0.20}")).as("both ceilings or none").isFalse();
        assertThat(accepted("{\"maxLinearSpeed\":0.20,\"maxAngularSpeed\":0.50,\"extra\":1}")).isFalse();
        assertThat(accepted("{\"maxLinearSpeed\":\"0.20\",\"maxAngularSpeed\":0.50}")).isFalse();
        assertThat(accepted("null")).as("a null block is not a ceiling of zero").isFalse();
    }
}
