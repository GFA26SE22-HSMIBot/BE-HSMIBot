package com.hsmibot.workflow.service;

import com.hsmibot.common.api.ApiException;
import com.hsmibot.workflow.domain.RunStatus;
import com.hsmibot.workflow.entity.*;
import com.hsmibot.workflow.repository.*;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.LocalDateTime;
import java.util.*;

/** Activates exactly one next step and creates a robot command only at activation time. */
@Service
public class WorkflowGraphService {
    private final StepRunRepository stepRuns;
    private final TaskStepRepository taskSteps;
    private final GatewayCommandRepository commands;
    private final TaskRunRepository taskRuns;
    private final WorkflowRunRepository runs;
    private final CapabilityRegistry registry;
    private final WorkflowStateMachine machine;
    private final WorkflowEventService events;

    public WorkflowGraphService(StepRunRepository stepRuns, TaskStepRepository taskSteps,
                                GatewayCommandRepository commands, TaskRunRepository taskRuns, WorkflowRunRepository runs, CapabilityRegistry registry,
                                WorkflowStateMachine machine, WorkflowEventService events) {
        this.stepRuns = stepRuns; this.taskSteps = taskSteps; this.commands = commands;
        this.taskRuns = taskRuns; this.runs = runs; this.registry = registry; this.machine = machine; this.events = events;
    }

    private com.hsmibot.workflow.mqtt.MqttRouting mqttRouting;
    @org.springframework.beans.factory.annotation.Autowired
    void setMqttRouting(com.hsmibot.workflow.mqtt.MqttRouting routing) { this.mqttRouting = routing; }

    public void validateTransport(com.hsmibot.robot.entity.Robot robot, List<TaskStep> definitions) {
        if (mqttRouting != null) mqttRouting.validate(robot, definitions);
    }

    @Transactional
    public void activateFirst(StepRun step) { activate(step); }

    @Transactional
    public void activateAfter(StepRun completed, String branchTarget) {
        if (!"SUCCEEDED".equals(completed.getStatus())) return;
        TaskStep target = branchTarget == null || branchTarget.isBlank()
                ? nextStep(completed.getTaskStep()) : resolveTarget(completed, branchTarget);
        if (target == null) { refresh(completed); return; }
        List<StepRun> runSteps = stepRuns.findByTaskRunWorkflowRunRunIdOrderByCreatedAtAsc(completed.getTaskRun().getWorkflowRun().getRunId());
        if (branchTarget != null && !branchTarget.isBlank()) skipStepsBefore(runSteps, completed, target);
        StepRun next = runSteps.stream()
                .filter(s -> s.getTaskStep().getTaskStepId().equals(target.getTaskStepId()))
                .findFirst().orElseThrow(() -> error(409, "WORKFLOW_GRAPH_TARGET_NOT_IN_RUN", "Nhánh trỏ tới step không thuộc run hiện tại."));
        activate(next);
        refresh(completed);
    }

    private void skipStepsBefore(List<StepRun> runSteps, StepRun source, TaskStep target) {
        for (StepRun candidate : runSteps) {
            if (!RunStatus.Step.CREATED.name().equals(candidate.getStatus()) || candidate.getTaskStep().getTaskStepId().equals(target.getTaskStepId())) continue;
            if (compare(candidate.getTaskStep(), target) < 0) {
                machine.step(candidate.getStatus(), RunStatus.Step.SKIPPED.name()); candidate.setStatus(RunStatus.Step.SKIPPED.name());
                stepRuns.save(candidate); events.record(candidate.getTaskRun().getWorkflowRun(), candidate.getTaskRun(), candidate, "STEP_STATUS_CHANGED", "CREATED", "SKIPPED");
            }
        }
    }

    private int compare(TaskStep a, TaskStep b) {
        int task = Integer.compare(a.getWorkflowTask().getSequenceNo(), b.getWorkflowTask().getSequenceNo());
        return task != 0 ? task : Integer.compare(a.getSequenceNo(), b.getSequenceNo());
    }

    @Transactional
    public void finishResult(StepRun source) {
        if ("SUCCEEDED".equals(source.getStatus())) activateAfter(source, null);
        else refresh(source);
    }

    private void refresh(StepRun source) {
        WorkflowRun run = source.getTaskRun().getWorkflowRun();
        for (TaskRun task : taskRuns.findByWorkflowRunRunIdOrderBySequenceNoAsc(run.getRunId())) {
            List<StepRun> ss = stepRuns.findByTaskRunTaskRunIdOrderByCreatedAtAsc(task.getTaskRunId());
            String next = task.getStatus();
            if (ss.stream().anyMatch(s -> Set.of("QUEUED", "DISPATCHED", "RUNNING").contains(s.getStatus()))) next = "RUNNING";
            else if (ss.stream().allMatch(s -> Set.of("SUCCEEDED", "SKIPPED").contains(s.getStatus()))) next = "SUCCEEDED";
            else if (ss.stream().anyMatch(s -> "FAILED".equals(s.getStatus()))) next = "FAILED";
            if (!Objects.equals(next, task.getStatus())) { machine.task(task.getStatus(), next); String from = task.getStatus(); task.setStatus(next); taskRuns.save(task); events.record(run, task, source, "TASK_STATUS_CHANGED", from, next); }
        }
        List<TaskRun> ts = taskRuns.findByWorkflowRunRunIdOrderBySequenceNoAsc(run.getRunId());
        String nextRun = run.getStatus();
        if (ts.stream().anyMatch(t -> "RUNNING".equals(t.getStatus()))) nextRun = "RUNNING";
        else if (ts.stream().allMatch(t -> Set.of("SUCCEEDED", "SKIPPED").contains(t.getStatus()))) nextRun = "SUCCEEDED";
        else if (ts.stream().anyMatch(t -> "FAILED".equals(t.getStatus()))) nextRun = "FAILED";
        if (!Objects.equals(nextRun, run.getStatus())) { machine.workflow(run.getStatus(), nextRun); String from = run.getStatus(); run.setStatus(nextRun); if (Set.of("SUCCEEDED", "FAILED").contains(nextRun)) run.setCompletedAt(LocalDateTime.now()); runs.save(run); events.record(run, null, source, "RUN_STATUS_CHANGED", from, nextRun); }
    }

    private void activate(StepRun step) {
        if (!RunStatus.Step.CREATED.name().equals(step.getStatus())) return;
        machine.step(step.getStatus(), RunStatus.Step.QUEUED.name());
        LocalDateTime now = LocalDateTime.now();
        step.setStatus(RunStatus.Step.QUEUED.name()); step.setQueuedAt(now); stepRuns.save(step);
        events.record(step.getTaskRun().getWorkflowRun(), step.getTaskRun(), step, "STEP_STATUS_CHANGED", "CREATED", "QUEUED");
        boolean mqtt = mqttRouting != null && mqttRouting.routes(step, taskSteps.findByWorkflowTaskWorkflowWorkflowIdOrderByWorkflowTaskSequenceNoAscSequenceNoAsc(step.getTaskRun().getWorkflowRun().getWorkflow().getWorkflowId()));
        if (mqtt || !registry.isBackendOwned(step.getAction())) {
            GatewayCommand c = new GatewayCommand(); c.setRobot(step.getTaskRun().getWorkflowRun().getRobot());
            c.setTransport(mqtt ? "MQTT" : "HTTP"); c.setStepRun(step); c.setCommandKey(step.getIdempotencyKey()); c.setAction(step.getAction());
            c.setPayload(step.getInputData() == null ? "{}" : step.getInputData()); c.setStatus("QUEUED"); c.setAttempts(0);
            c.setCreatedAt(now); Integer timeout = step.getTaskStep().getTimeoutSeconds();
            c.setExpiresAt(now.plusSeconds(timeout == null ? 300 : timeout)); commands.save(c);
        }
    }

    private TaskStep nextStep(TaskStep current) {
        List<TaskStep> inTask = taskSteps.findByWorkflowTaskWorkflowTaskIdOrderBySequenceNoAsc(current.getWorkflowTask().getWorkflowTaskId());
        for (int i = 0; i < inTask.size(); i++) if (inTask.get(i).getTaskStepId().equals(current.getTaskStepId()))
            return i + 1 < inTask.size() ? inTask.get(i + 1) : nextTaskFirst(current.getWorkflowTask());
        return null;
    }

    private TaskStep nextTaskFirst(WorkflowTask current) {
        List<TaskStep> all = taskSteps.findByWorkflowTaskWorkflowWorkflowIdOrderByWorkflowTaskSequenceNoAscSequenceNoAsc(current.getWorkflow().getWorkflowId());
        return all.stream().filter(s -> s.getWorkflowTask().getSequenceNo() > current.getSequenceNo())
                .min(Comparator.comparing((TaskStep s) -> s.getWorkflowTask().getSequenceNo()).thenComparing(TaskStep::getSequenceNo)).orElse(null);
    }

    private TaskStep resolveTarget(StepRun source, String value) {
        List<TaskStep> all = taskSteps.findByWorkflowTaskWorkflowWorkflowIdOrderByWorkflowTaskSequenceNoAscSequenceNoAsc(source.getTaskRun().getWorkflowRun().getWorkflow().getWorkflowId());
        List<TaskStep> matches = all.stream().filter(s -> value.equals(String.valueOf(s.getTaskStepId())) || value.equals(s.getStepName()) || value.equals(String.valueOf(s.getSequenceNo()))).toList();
        if (matches.size() != 1) throw error(400, "WORKFLOW_BRANCH_TARGET_INVALID", "Branch target phải là taskStepId, stepName hoặc sequenceNo duy nhất trong workflow.");
        return matches.get(0);
    }

    private ApiException error(int status, String code, String message) { return new ApiException(HttpStatus.valueOf(status), code, message); }
}
