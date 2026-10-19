package com.hsmibot.workflow;
import com.hsmibot.common.api.ApiException; import com.hsmibot.workflow.service.WorkflowStateMachine; import org.junit.jupiter.api.Test; import static org.junit.jupiter.api.Assertions.*;
class WorkflowStateMachineTest { private final WorkflowStateMachine machine=new WorkflowStateMachine();
 @Test void acceptsAckProgression(){machine.step("QUEUED","DISPATCHED");machine.step("DISPATCHED","RUNNING");machine.step("RUNNING","SUCCEEDED");}
 @Test void rejectsTerminalRetry(){assertThrows(ApiException.class,()->machine.step("SUCCEEDED","RUNNING"));}
 @Test void acceptsWorkflowLifecycle(){machine.workflow("QUEUED","RUNNING");machine.workflow("RUNNING","RECONCILING");machine.workflow("RECONCILING","SUCCEEDED");}
 @Test void rejectsSkippingWorkflowExecution(){assertThrows(ApiException.class,()->machine.workflow("QUEUED","SUCCEEDED"));}
 @Test void acceptsTaskLifecycle(){machine.task("QUEUED","RUNNING");machine.task("RUNNING","SUCCEEDED");}
}
