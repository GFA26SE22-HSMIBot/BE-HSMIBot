package com.hsmibot.mission.execution;

import com.hsmibot.workflow.dto.WorkflowDtos.StepView;
import java.util.Map;

/** Frozen business configuration -> validated execution params. */
public interface StepExecutionHandler {
    String type();
    String action();
    Map<String,Object> params(StepView step);
}
