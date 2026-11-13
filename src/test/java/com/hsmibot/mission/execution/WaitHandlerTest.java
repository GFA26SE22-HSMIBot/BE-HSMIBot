package com.hsmibot.mission.execution;

import com.hsmibot.workflow.dto.WorkflowDtos.StepView;
import com.hsmibot.workflow.entity.DefinitionStatus;
import com.hsmibot.workflow.mqtt.MqttSettings;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import java.util.Map;
import static org.assertj.core.api.Assertions.assertThat;

/** WAIT validity follows the retry configuration plus the wait itself. The step timeout is stored and ignored for expiresAt. */
class WaitHandlerTest {
    final MqttSettings settings = new MqttSettings();
    final WaitHandler handler = new WaitHandler(JsonMapper.builder().build(), settings);

    @Test void timeoutsFromOneToFiveShareTheRetryBudget() {
        settings.setRetrySeconds(5);
        for (int timeout : new int[]{1, 2, 3, 4, 5}) {
            var command = handler.command(null, step(timeout, Map.of("schemaVersion", 1, "durationSeconds", 1)));
            assertThat(command.expirySeconds()).isEqualTo(10);
            assertThat(command.timeoutSeconds()).isEqualTo(1);
            assertThat(handler.validate(step(timeout, Map.of("schemaVersion", 1, "durationSeconds", 1)), java.util.List.of())).isEmpty();
        }
    }

    @Test void validityFollowsTheConfiguredRetryIntervalAndTheDuration() {
        settings.setRetrySeconds(8);
        assertThat(handler.validitySeconds(1)).isEqualTo(8 + WaitHandler.SCAN_SLACK_SECONDS + 1 + WaitHandler.RESULT_SLACK_SECONDS);
        assertThat(handler.command(null, step(1, Map.of("schemaVersion", 1, "durationSeconds", 1))).expirySeconds()).isEqualTo(13);
        var minute = handler.command(null, step(1, Map.of("schemaVersion", 1, "durationSeconds", 60)));
        assertThat(minute.expirySeconds()).isEqualTo(8 + 2 + 60 + 2);
        assertThat(minute.timeoutSeconds()).isEqualTo(60);
        assertThat(minute.payload()).isEqualTo("{\"duration_seconds\":60}");
    }

    @Test void durationIsAWholeNumberOfSecondsFromOneToAnHour() {
        for (Object ok : new Object[]{1, 59, 3600})
            assertThat(handler.validate(step(5, Map.of("schemaVersion", 1, "duration_seconds", ok)), java.util.List.of())).as(ok.toString()).isEmpty();
        for (Object bad : new Object[]{0, -1, 3601, 1.5, "10"})
            assertThat(handler.validate(step(5, Map.of("schemaVersion", 1, "duration_seconds", bad)), java.util.List.of())).as(bad.toString()).isNotEmpty();
        assertThat(handler.validate(step(5, Map.of("schemaVersion", 1, "duration_seconds", 2, "durationSeconds", 2)), java.util.List.of()))
            .as("one spelling only").isNotEmpty();
    }

    static StepView step(int timeoutSeconds, Map<String, Object> config) {
        return new StepView(1L, "Chờ", "CONDITION", "WAIT", null, 1, timeoutSeconds, 0, 0,
                DefinitionStatus.ENABLED, config, Map.of(), Map.of());
    }
}
