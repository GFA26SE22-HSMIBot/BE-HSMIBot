package com.hsmibot.mission.execution;

import com.hsmibot.mission.entity.Mission;
import com.hsmibot.workflow.domain.ActionOwner;
import com.hsmibot.workflow.dto.WorkflowDtos.StepView;

/** A step executed by the Robot through one MQTT GatewayCommand. */
public interface RobotStepHandler extends StepExecutionHandler {
    record Command(String payload, int timeoutSeconds, long expirySeconds, boolean navigation) {}
    default ActionOwner owner() { return ActionOwner.ROBOT; }
    /** Navigation needs reviewed authority and the 50 ms lease instead of the WAIT outbox. */
    default boolean navigation() { return false; }
    /** Resolves the command at dispatch; throws a 409 ApiException when the target is unavailable. */
    Command command(Mission mission, StepView step);
}
