package com.hsmibot.mission.execution;

import java.util.Map;

/** Boundary for a future authenticated robot gateway. No production simulator. */
public interface RobotExecutionPort {
    /** Local configuration/capability check only; must not perform network I/O. */
    boolean available(Long robotId);
    void dispatch(Command command);
    void cancel(Cancellation command);

    record Request(String workflow_id, String step_id, String type, String action, Map<String,Object> params) {}
    record Command(String dispatchId, Long robotId, Request request) {}
    record Cancellation(String dispatchId, Long robotId, String workflowId, String stepId) {}
    record Result(String dispatchId, Long robotId, String workflowId, String stepId,
                  String status, Map<String,Object> output, String error) {}
}
