package com.hsmibot.mission.execution;

import com.hsmibot.workflow.dto.WorkflowDtos.StepView;
import com.hsmibot.workflow.entity.DefinitionStatus;
import com.hsmibot.workflow.mqtt.MqttSettings;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import java.util.Map;
import static org.assertj.core.api.Assertions.assertThat;

/** WAIT validity follows the retry configuration. The step timeout is stored and ignored for expiresAt. */
class WaitHandlerTest {
    final MqttSettings settings = new MqttSettings();
    final WaitHandler handler = new WaitHandler(JsonMapper.builder().build(), settings);

    @Test void timeoutsFromOneToFiveShareTheRetryBudget() {
        settings.setRetrySeconds(5);
        for (int timeout : new int[]{1, 2, 3, 4, 5}) {
            var command = handler.command(null, step(timeout));
            assertThat(command.expirySeconds()).isEqualTo(10);
            assertThat(command.timeoutSeconds()).isEqualTo(WaitHandler.ROBOT_WAIT_SECONDS);
            assertThat(handler.validate(step(timeout), java.util.List.of())).isEmpty();
        }
    }

    @Test void validityFollowsTheConfiguredRetryInterval() {
        settings.setRetrySeconds(8);
        assertThat(handler.validitySeconds()).isEqualTo(8 + WaitHandler.SCAN_SLACK_SECONDS + WaitHandler.ROBOT_WAIT_SECONDS + WaitHandler.RESULT_SLACK_SECONDS);
        assertThat(handler.command(null, step(1)).expirySeconds()).isEqualTo(13);
    }

    static StepView step(int timeoutSeconds) {
        return new StepView(1L, "Chờ", "CONDITION", "WAIT", null, 1, timeoutSeconds, 0, 0,
                DefinitionStatus.ENABLED, Map.of("schemaVersion", 1, "durationSeconds", 1), Map.of(), Map.of());
    }
}
