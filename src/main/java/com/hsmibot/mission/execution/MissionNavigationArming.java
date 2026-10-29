package com.hsmibot.mission.execution;

import com.hsmibot.workflow.mqtt.NavigationLease;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.time.Instant;

/**
 * Arms a navigation step that follows a Robot result. Arming runs after that result commits, on the lease's
 * single-threaded scheduler, so it never interleaves with a renewal tick or holds Mission locks inside the lease monitor.
 */
@Component
public class MissionNavigationArming {
    private static final Logger log=LoggerFactory.getLogger(MissionNavigationArming.class);
    private final TaskScheduler scheduler;
    private final ObjectProvider<NavigationLease> lease;
    private final ObjectProvider<MissionExecutionService> execution;

    public MissionNavigationArming(@Qualifier("navigationScheduler") TaskScheduler scheduler,
            ObjectProvider<NavigationLease> lease, ObjectProvider<MissionExecutionService> execution) {
        this.scheduler=scheduler; this.lease=lease; this.execution=execution;
    }
    public void afterCommit(Long missionId, Long commandId, int timeoutSeconds) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCommit() { scheduler.schedule(() -> arm(missionId, commandId, timeoutSeconds), Instant.now()); }
        });
    }
    void arm(Long missionId, Long commandId, int timeoutSeconds) {
        lease.getObject().stopMission(missionId); // the previous step's renewal ended with its committed result
        try { execution.getObject().armQueuedNavigation(missionId, commandId, timeoutSeconds); }
        catch (RuntimeException e) {
            log.warn("Navigation command {} was not armed ({})", commandId, e.getClass().getSimpleName());
            try { execution.getObject().navigationNotArmed(missionId, commandId, "NAVIGATION_NOT_ARMED"); }
            catch (RuntimeException ignored) { log.warn("Navigation command {} left QUEUED; it expires unpublished", commandId); }
        }
    }
}
