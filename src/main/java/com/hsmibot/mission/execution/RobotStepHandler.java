package com.hsmibot.mission.execution;

import com.hsmibot.mission.entity.Mission;
import com.hsmibot.mission.entity.MissionStep;
import com.hsmibot.workflow.domain.ActionOwner;
import com.hsmibot.workflow.dto.WorkflowDtos.StepView;

/** A step executed by the Robot through one MQTT GatewayCommand. */
public interface RobotStepHandler extends StepExecutionHandler {
    record Command(String payload, int timeoutSeconds, long expirySeconds, boolean navigation) {}
    default ActionOwner owner() { return ActionOwner.ROBOT; }
    /** Navigation needs reviewed authority and the 50 ms lease instead of the WAIT outbox. */
    default boolean navigation() { return false; }
    /** Resolves the command; also run for every robot step at Mission start, so it must not persist anything. */
    Command command(Mission mission, StepView step);
    /** The command actually dispatched for this Mission step; may reserve per-step records (once per step). */
    default Command prepare(Mission mission, MissionStep missionStep, StepView step) { return command(mission, step); }
}
