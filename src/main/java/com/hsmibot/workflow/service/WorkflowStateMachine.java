package com.hsmibot.workflow.service;

import com.hsmibot.common.api.ApiException;
import com.hsmibot.workflow.domain.RunStatus;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import java.util.*;

@Component
public class WorkflowStateMachine {
    private static final Map<String, Set<String>> STEP = Map.of(
        "CREATED", Set.of("QUEUED", "SKIPPED", "CANCELED"), "QUEUED", Set.of("DISPATCHED", "SKIPPED", "CANCELED"),
        "DISPATCHED", Set.of("RUNNING", "SUCCEEDED", "FAILED", "CANCELED", "RECONCILING"),
        "RUNNING", Set.of("SUCCEEDED", "FAILED", "CANCELED", "RECONCILING"),
        "RECONCILING", Set.of("RUNNING", "SUCCEEDED", "FAILED", "CANCELED"));
    public void step(String from, String to) { if (Objects.equals(from,to)) return; if (!STEP.getOrDefault(from, Set.of()).contains(to)) throw new ApiException(HttpStatus.CONFLICT,"INVALID_STEP_TRANSITION","Không thể chuyển Step Run từ "+from+" sang "+to+"."); }
    private static final Map<String, Set<String>> WORKFLOW = Map.of(
        "CREATED", Set.of("QUEUED", "CANCELED"),
        "QUEUED", Set.of("RUNNING", "CANCELED", "RECONCILING"),
        "RUNNING", Set.of("SUCCEEDED", "FAILED", "CANCELED", "RECONCILING"),
        "RECONCILING", Set.of("RUNNING", "SUCCEEDED", "FAILED", "CANCELED"));
    private static final Map<String, Set<String>> TASK = Map.of(
        "QUEUED", Set.of("RUNNING", "SUCCEEDED", "FAILED", "CANCELED", "SKIPPED"),
        "RUNNING", Set.of("SUCCEEDED", "FAILED", "CANCELED"));
    public void workflow(String from, String to) { if (Objects.equals(from,to)) return; if (!WORKFLOW.getOrDefault(from, Set.of()).contains(to)) throw new ApiException(HttpStatus.CONFLICT,"INVALID_WORKFLOW_TRANSITION","Không thể chuyển Workflow Run từ "+from+" sang "+to+"."); }
    public void task(String from, String to) { if (Objects.equals(from,to)) return; if (!TASK.getOrDefault(from, Set.of()).contains(to)) throw new ApiException(HttpStatus.CONFLICT,"INVALID_TASK_TRANSITION","Không thể chuyển Task Run từ "+from+" sang "+to+"."); }
}
