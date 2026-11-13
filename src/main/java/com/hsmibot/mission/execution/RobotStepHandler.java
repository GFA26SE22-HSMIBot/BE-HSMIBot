package com.hsmibot.mission.execution;

import com.hsmibot.mission.entity.Mission;
import com.hsmibot.mission.entity.MissionStep;
import com.hsmibot.workflow.domain.ActionOwner;
import com.hsmibot.workflow.dto.WorkflowDtos.StepView;

/** A step executed by the Robot through one MQTT GatewayCommand. */
public interface RobotStepHandler extends StepExecutionHandler {
    record Command(String payload, int timeoutSeconds, long expirySeconds, boolean navigation) {}
    default ActionOwner owner() { return ActionOwner.ROBOT; }
    /** Navigation needs the reviewed MQTT_NAVIGATION_* authority window at Mission start. */
    default boolean navigation() { return false; }
    /** The action the Robot executes; DOCK travels as MOVE_TO_POINT because the Robot has no docking server. */
    default String wireAction() { return action(); }
    /** Resolves the command; also run for every robot step at Mission start, so it must not persist anything. */
    Command command(Mission mission, StepView step);
    /** The command actually dispatched for this Mission step; may reserve per-step records (once per step). */
    default Command prepare(Mission mission, MissionStep missionStep, StepView step) { return command(mission, step); }
}
