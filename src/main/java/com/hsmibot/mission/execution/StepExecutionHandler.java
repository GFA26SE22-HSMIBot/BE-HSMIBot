package com.hsmibot.mission.execution;

import com.hsmibot.workflow.domain.ActionOwner;
import com.hsmibot.workflow.dto.WorkflowDtos.StepView;
import java.util.List;

/** One executable StepType/Action. Installed handlers are the only source of executability. */
public interface StepExecutionHandler {
    String type();
    String action();
    ActionOwner owner();
    /** Problems in the frozen step, checked at activation and again at Mission start; {@code sequence} is every enabled step in execution order. */
    List<String> validate(StepView step, List<StepView> sequence);
}
