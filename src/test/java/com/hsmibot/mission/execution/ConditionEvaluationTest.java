package com.hsmibot.mission.execution;

import com.hsmibot.workflow.dto.WorkflowDtos.StepView;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import java.util.*;
import static org.assertj.core.api.Assertions.*;

class ConditionEvaluationTest {
    final JsonMapper json = JsonMapper.builder().build();
    JsonNode node(String raw) { return json.readTree(raw); }
    StepView step(long id, String name, String type, String action, Map<String, Object> config) {
        return new StepView(id, name, type, action, null, 1, 60, 0, null, null, config, Map.of(), Map.of());
    }

    @Test void operatorsMatchTheRobotAgentSemantics() {
        assertThat(CheckIfHandler.compare(node("1"), "EQ", node("1.0"))).isTrue();
        assertThat(CheckIfHandler.compare(node("true"), "EQ", node("1"))).as("booleans and numbers stay distinct").isFalse();
        assertThat(CheckIfHandler.compare(node("\"a\""), "NE", node("\"b\""))).isTrue();
        assertThat(CheckIfHandler.compare(node("41.5"), "GT", node("40"))).isTrue();
        assertThat(CheckIfHandler.compare(node("40"), "GTE", node("40"))).isTrue();
        assertThat(CheckIfHandler.compare(node("3"), "LT", node("2"))).isFalse();
        assertThat(CheckIfHandler.compare(node("\"SMOKE\""), "IN", node("[\"SMOKE\",\"FIRE\"]"))).isTrue();
        assertThat(CheckIfHandler.compare(node("2"), "NOT_IN", node("[1,3]"))).isTrue();
        assertThat(CheckIfHandler.compare(node("\"ok\""), "IN", node("\"looks ok\""))).isTrue();
        assertThatThrownBy(() -> CheckIfHandler.compare(node("\"7\""), "GT", node("5"))).hasMessageStartingWith("CONDITION_TYPE_MISMATCH");
        assertThatThrownBy(() -> CheckIfHandler.compare(node("1"), "IN", node("\"123\""))).hasMessageStartingWith("CONDITION_TYPE_MISMATCH");
    }

    @Test void contextResolvesExplicitStepReferencesAndTheLatestMatchingOutput() {
        var first = step(10, "Đọc", "CONDITION", "WAIT", Map.of());
        var second = step(11, "Đọc lại", "CONDITION", "WAIT", Map.of());
        var context = new MissionContext(List.of(
            new MissionContext.Entry(first, 100L, node("{\"reading\":{\"smoke\":12},\"fire\":false}")),
            new MissionContext.Entry(second, 101L, node("{\"reading\":{\"smoke\":40}}"))));
        assertThat(context.resolve("reading.smoke")).hasValueSatisfying(v -> assertThat(v.asInt()).isEqualTo(40));
        assertThat(context.resolve("fire")).hasValueSatisfying(v -> assertThat(v.asBoolean()).isFalse());
        assertThat(context.resolve("steps.10.output.reading.smoke")).hasValueSatisfying(v -> assertThat(v.asInt()).isEqualTo(12));
        assertThat(context.resolve("steps.10.reading")).isEmpty();
        assertThat(context.resolve("steps.99.output.fire")).isEmpty();
        assertThat(context.resolve("reading.missing")).isEmpty();
        assertThat(context.resolve("unknown")).isEmpty();
    }

    @Test void branchTargetsAreForwardOnlyAndMustBeUnambiguous() {
        var later = List.of(step(21, "Báo", "NOTIFY", "LOG_EVENT", Map.of()), step(22, "Báo", "NOTIFY", "LOG_EVENT", Map.of()), step(23, "Kết thúc", "NOTIFY", "LOG_EVENT", Map.of()));
        assertThat(BranchTarget.find("Kết thúc", later)).isEqualTo(2);
        assertThat(BranchTarget.find("Báo", later)).as("duplicate names are ambiguous").isEqualTo(-1);
        assertThat(BranchTarget.find("step:22", later)).isEqualTo(1);
        assertThat(BranchTarget.find("Không có", later)).isEqualTo(-1);
        assertThat(BranchTarget.keyword("END")).isTrue();
        assertThat(BranchTarget.keyword("end")).isFalse();
    }

    @Test void checkIfValidationRejectsUnsafeOrMistypedConfigs() {
        var handler = new CheckIfHandler(json);
        var before = step(1, "Đọc", "SENSE_AND_DETECT", "READ_ENVIRONMENT", Map.of());
        var good = step(2, "Kiểm tra", "CONDITION", "CHECK_IF", Map.of("leftOperand", "steps.1.output.smoke", "operator", "GTE", "rightOperand", 30, "onTrue", "Báo", "onFalse", "END"));
        var after = step(3, "Báo", "NOTIFY", "PUSH_ALERT", Map.of());
        assertThat(handler.validate(good, List.of(before, good, after))).isEmpty();
        var forward = step(2, "Kiểm tra", "CONDITION", "CHECK_IF", Map.of("leftOperand", "steps.3.output.smoke", "operator", "EQ", "rightOperand", 1, "onTrue", "CONTINUE", "onFalse", "END"));
        assertThat(handler.validate(forward, List.of(before, forward, after))).anyMatch(p -> p.startsWith("leftOperand"));
        var expression = step(2, "Kiểm tra", "CONDITION", "CHECK_IF", Map.of("leftOperand", "java.lang.Runtime.getRuntime()", "operator", "EQ", "rightOperand", 1, "onTrue", "CONTINUE", "onFalse", "END"));
        assertThat(handler.validate(expression, List.of(before, expression, after))).anyMatch(p -> p.startsWith("leftOperand"));
        var mistyped = step(2, "Kiểm tra", "CONDITION", "CHECK_IF", Map.of("leftOperand", "smoke", "operator", "GT", "rightOperand", "nhiều", "onTrue", "Đọc", "onFalse", "END", "extra", 1));
        assertThat(handler.validate(mistyped, List.of(before, mistyped, after)))
            .anyMatch(p -> p.startsWith("rightOperand")).anyMatch(p -> p.startsWith("onTrue")).anyMatch(p -> p.contains("extra"));
    }
}
