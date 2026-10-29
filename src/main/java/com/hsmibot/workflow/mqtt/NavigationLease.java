package com.hsmibot.workflow.mqtt;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.*;
import java.sql.Connection;

/** Volatile execution authority. Restart, disconnect, stalled scheduling and errors cannot resume it. */
@Component
public class NavigationLease {
    private final MqttSettings settings;
    private final MqttCommandService service;
    private final NavigationOwnership ownership;
    private final ObjectProvider<MqttWire> wires;
    private Long command, mission;
    private Connection owner;
    private long lastTick;
    private long deadline;
    private boolean committed;

    public NavigationLease(MqttSettings settings, MqttCommandService service, NavigationOwnership ownership,
            ObjectProvider<MqttWire> wires) {
        this.settings=settings; this.service=service; this.ownership=ownership; this.wires=wires;
    }
    /** Called inside the Mission start transaction; renewal begins only after that commit. */
    public synchronized void start(Long missionId, Long commandId, int timeoutSeconds) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()
                || !settings.navigationAuthorized() || command != null) throw notArmed();
        long duration=java.util.concurrent.TimeUnit.SECONDS.toNanos(timeoutSeconds);
        owner=ownership.acquire(); command=commandId; mission=missionId; committed=false;
        Long reserved=command;
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCommit() {
                synchronized(NavigationLease.this) {
                    if (reserved.equals(command)) {
                        committed=true; lastTick=System.nanoTime(); deadline=lastTick+duration;
                    }
                }
            }
            @Override public void afterCompletion(int status) {
                if (status!=STATUS_COMMITTED) stopCommand(reserved);
            }
        });
    }
    private static com.hsmibot.common.api.ApiException notArmed() {
        return new com.hsmibot.common.api.ApiException(org.springframework.http.HttpStatus.CONFLICT,
                "NAVIGATION_NOT_ARMED", "Navigation cần authority hợp lệ và không có lệnh di chuyển khác đang chạy.");
    }
    public synchronized void stopMission(Long id) { if (id.equals(mission)) release(); }
    public synchronized void stopCommand(Long id) { if (id.equals(command)) release(); }
    synchronized boolean active() { return command != null; }
    private void release() {
        var c=owner; command=null; mission=null; owner=null; committed=false;
        ownership.release(c);
    }
    @Scheduled(fixedDelay=50,scheduler="navigationScheduler")
    public synchronized void tick() {
        if (command==null || !committed) return;
        Long id=command;
        try {
            long now=System.nanoTime();
            if (now>=deadline || now-lastTick>250_000_000L || !settings.navigationAuthorized() || !ownership.healthy(owner))
                throw MqttContract.invalid();
            var wire=wires.getIfAvailable();
            if (wire==null || !wire.ready()) throw MqttContract.invalid();
            var p=service.prepareNavigation(id); // separate transaction commits before publication
            if (p==null) { release(); return; }
            // Slow DB checks cannot turn an old prepared publication into renewed authority.
            long prepared=System.nanoTime();
            if (prepared>=deadline || prepared-now>250_000_000L || !settings.navigationAuthorized()) throw MqttContract.invalid();
            wire.publish(settings.commands(),p.payload(),1);
            lastTick=now;
        } catch (RuntimeException e) {
            release();
            try { service.fenceNavigation(id); } catch (RuntimeException ignored) { }
            org.slf4j.LoggerFactory.getLogger(getClass()).warn("Navigation lease {} fenced; inspect persisted state before any new execution",id);
        }
    }
    @jakarta.annotation.PreDestroy
    public synchronized void close() { release(); }
}
