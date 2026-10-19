package com.hsmibot.workflow;

import com.hsmibot.robot.entity.Robot;
import com.hsmibot.workflow.entity.*;
import com.hsmibot.workflow.repository.*;
import com.hsmibot.workflow.service.*;
import org.junit.jupiter.api.Test;
import java.util.Optional;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class WorkflowGraphServiceTest {
    @Test
    void firstStepIsQueuedAndRobotCommandIsCreatedOnlyWhenActivated() {
        var stepRuns = mock(StepRunRepository.class);
        var taskSteps = mock(TaskStepRepository.class);
        var commands = mock(GatewayCommandRepository.class);
        var taskRuns = mock(TaskRunRepository.class);
        var runs = mock(WorkflowRunRepository.class);
        var events = mock(WorkflowEventService.class);
        var step = step("CREATED", "MOVE_TO_POINT");
        var service = new WorkflowGraphService(stepRuns, taskSteps, commands, taskRuns, runs,
                new CapabilityRegistry(), new WorkflowStateMachine(), events);

        service.activateFirst(step);

        assertEquals("QUEUED", step.getStatus());
        verify(commands).save(any(GatewayCommand.class));
        verify(stepRuns).save(step);
    }

    private StepRun step(String status, String action) {
        var robot = new Robot(); robot.setRobotId(7L);
        var workflow = new Workflow(); workflow.setWorkflowId(3L);
        var run = new WorkflowRun(); run.setRunId(9L); run.setWorkflow(workflow); run.setRobot(robot); run.setStatus("QUEUED");
        var task = new WorkflowTask(); task.setWorkflowTaskId(4L); task.setWorkflow(workflow); task.setSequenceNo(1);
        var taskRun = new TaskRun(); taskRun.setTaskRunId(5L); taskRun.setWorkflowRun(run); taskRun.setWorkflowTask(task); taskRun.setStatus("QUEUED");
        var taskStep = new TaskStep(); taskStep.setTaskStepId(6L); taskStep.setWorkflowTask(task); taskStep.setStepName("move"); taskStep.setAction(action); taskStep.setStepType("NAVIGATE"); taskStep.setTimeoutSeconds(30);
        var result = new StepRun(); result.setStepRunId(8L); result.setTaskRun(taskRun); result.setTaskStep(taskStep); result.setAction(action); result.setStatus(status); result.setIdempotencyKey("run:9:step:6"); result.setInputData("{}");
        return result;
    }
}
