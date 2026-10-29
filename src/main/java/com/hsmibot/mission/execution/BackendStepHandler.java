package com.hsmibot.mission.execution;

import com.hsmibot.mission.entity.MissionStep;
import com.hsmibot.workflow.domain.ActionOwner;
import com.hsmibot.workflow.dto.WorkflowDtos.StepView;

/** A step executed inside the Mission transaction; it never reaches the Robot. */
public interface BackendStepHandler extends StepExecutionHandler {
    /** {@code next} is a CHECK_IF branch target ({@link BranchTarget}); null continues with the following step. */
    record Outcome(boolean succeeded, String output, String error, String next) {
        public static Outcome success(String output) { return new Outcome(true, output, null, null); }
        public static Outcome failure(String error) { return new Outcome(false, null, error, null); }
    }
    default ActionOwner owner() { return ActionOwner.BACKEND; }
    /** Throw ApiException or IllegalArgumentException for a business failure; other exceptions roll the Mission back. */
    Outcome execute(MissionStep step, StepView view, MissionContext context);
}
