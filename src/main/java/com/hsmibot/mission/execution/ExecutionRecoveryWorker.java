package com.hsmibot.mission.execution;

import lombok.RequiredArgsConstructor;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.beans.factory.annotation.Value;

/** Single executor instance only. No replay or forced reservation expiry. */
@Component @RequiredArgsConstructor
public class ExecutionRecoveryWorker {
    private final MissionExecutionService execution;
    @Value("${app.workflow.recovery-enabled:true}") private boolean enabled;
    @EventListener(ApplicationReadyEvent.class)
    public void restart() { if(enabled)for(var id:execution.unresolvedDispatchIds())execution.recover(id,true); }
    @Scheduled(fixedDelayString="${app.workflow.timeout-scan-ms:5000}",initialDelayString="${app.workflow.timeout-scan-ms:5000}")
    public void timeouts() { if(enabled)for(var id:execution.unresolvedDispatchIds())execution.recover(id,false); }
}
