package com.hsmibot.mission.execution;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Hardware I/O is deliberately outside database transactions. */
@Service @RequiredArgsConstructor
public class WorkflowExecutor {
    private final MissionExecutionService execution;
    private final RobotExecutionPort port;
    public void start(Long accountId,Long missionId) { send(execution.start(accountId,missionId)); }
    public void accept(RobotExecutionPort.Result result) { send(execution.result(result)); }
    public void cancel(Long accountId,Long missionId,String reason) {
        var command=execution.cancel(accountId,missionId,reason);
        if(command==null)return;
        requireOutsideTransaction();
        try { port.cancel(command); }
        catch(RuntimeException e) { execution.cancelDelivery(command.dispatchId(),false,"Adapter did not confirm delivery");return; }
        execution.cancelDelivery(command.dispatchId(),true,null);
    }
    private void send(RobotExecutionPort.Command command) {
        if(command==null)return;
        requireOutsideTransaction();
        try { port.dispatch(command); }
        catch(RuntimeException e) { execution.delivery(command.dispatchId(),false,"Adapter did not confirm delivery");return; }
        execution.delivery(command.dispatchId(),true,null);
    }
    private void requireOutsideTransaction() {
        if(TransactionSynchronizationManager.isActualTransactionActive())throw new IllegalStateException("Robot I/O must execute outside a database transaction");
    }
}
