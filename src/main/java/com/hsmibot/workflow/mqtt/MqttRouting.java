package com.hsmibot.workflow.mqtt;

import com.hsmibot.common.api.ApiException;
import com.hsmibot.robot.entity.Robot;
import com.hsmibot.workflow.entity.TaskStep;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;
import java.util.List;
import java.util.Objects;

@Component
public class MqttRouting {
    private final MqttSettings settings;
    private final JsonMapper json;
    public MqttRouting(MqttSettings settings, JsonMapper json) { this.settings = settings; this.json = json; }
    public boolean selects(Robot robot) {
        return settings.isEnabled() && Objects.equals(settings.getRobotDatabaseId(), robot.getRobotId());
    }
    public void validate(Robot robot, List<TaskStep> definitions) {
        if (!selects(robot)) return;
        if (definitions.size() != 1 || !isWait(definitions.getFirst())) {
            throw new ApiException(HttpStatus.CONFLICT, "MQTT_SLICE_UNSUPPORTED",
                    "MQTT hiện chỉ hỗ trợ workflow có đúng một CONDITION/WAIT duration_seconds=1.");
        }
    }
    public boolean routes(com.hsmibot.workflow.entity.StepRun step, List<TaskStep> definitions) {
        // Existing multi-step HTTP runs must not acquire MQTT-owned successors when the flag changes.
        return selects(step.getTaskRun().getWorkflowRun().getRobot()) && definitions.size()==1
                && "CONDITION".equals(step.getStepType()) && "WAIT".equals(step.getAction()) && isWait(definitions.getFirst());
    }
    private boolean isWait(TaskStep step) {
        try {
            var input = json.readTree(step.getParamIn());
            return "CONDITION".equalsIgnoreCase(step.getStepType()) && "WAIT".equalsIgnoreCase(step.getAction())
                    && input.isObject() && input.size() == 1 && input.path("duration_seconds").isIntegralNumber()
                    && input.path("duration_seconds").canConvertToInt() && input.path("duration_seconds").asInt() == 1;
        } catch (Exception e) { return false; }
    }
}
