package com.hsmibot.workflow.mqtt;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@Component
@ConditionalOnProperty(name="app.robot.mqtt.enabled",havingValue="true")
public class MqttOutbox {
    private static final Logger log=LoggerFactory.getLogger(MqttOutbox.class);
    private final MqttCommandService service;
    private final MqttWire wire;
    private final MqttSettings settings;
    @org.springframework.beans.factory.annotation.Value("${app.robot.mqtt.outbox-diagnostics-enabled:false}")
    private boolean diagnosticsEnabled;
    public MqttOutbox(MqttCommandService service,MqttWire wire,MqttSettings settings) {
        this.service=service; this.wire=wire; this.settings=settings;
    }
    @Scheduled(fixedDelayString="${app.robot.mqtt.scan-delay-ms:1000}", scheduler="missionOutboxScheduler")
    @org.springframework.transaction.annotation.Transactional(propagation=org.springframework.transaction.annotation.Propagation.NEVER)
    public void drain() {
        long pollStarted=System.nanoTime();
        if (diagnosticsEnabled) log.info("mission_outbox_poll_started startedAtEpochMs={}",System.currentTimeMillis());
        boolean connected=wire.ready();
        long readyAt=System.nanoTime();
        var pending=service.pending();
        long queriedAt=System.nanoTime();
        if (diagnosticsEnabled) log.info("mission_outbox_query_completed connected={} readyMs={} queryMs={} pendingMissions={}",
            connected,elapsedMs(pollStarted,readyAt),elapsedMs(readyAt,queriedAt),pending.size());
        for (Long missionId:pending) {
            long prepareStarted=System.nanoTime();
            try {
                var publication=service.prepare(missionId,connected); // database commit before any network I/O
                if (diagnosticsEnabled) log.info("mission_outbox_prepare missionId={} connected={} hasPublication={} prepareMs={}",
                    missionId,connected,publication!=null,elapsedMs(prepareStarted,System.nanoTime()));
                if (publication!=null) {
                    long ageMs=publication.firstCreatedAt()==null?-1:Math.max(0,
                        java.time.Duration.between(publication.firstCreatedAt(),java.time.LocalDateTime.now(java.time.Clock.systemUTC())).toMillis());
                    long publishStarted=System.nanoTime();
                    wire.publish(settings.commands(),publication.payload(),publication.expirySeconds());
                    log.info("mission_outbox_timing missionId={} firstCommandId={} attempt={} commandAgeAtPublishMs={} publishEnqueueMs={} publishedAtEpochMs={}",
                        missionId,publication.firstCommandId(),publication.highestAttempt(),ageMs,
                        java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-publishStarted),System.currentTimeMillis());
                }
            } catch (RuntimeException e) {
                // Do not log credentials or arbitrary exception text. Retry the committed rows.
                log.warn("MQTT mission {} delivery deferred ({})",missionId,e.getClass().getSimpleName());
            }
        }
        if (diagnosticsEnabled) log.info("mission_outbox_poll_completed pendingMissions={} totalMs={}",
            pending.size(),elapsedMs(pollStarted,System.nanoTime()));
    }
    private static long elapsedMs(long start,long end){return java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(end-start);}
}
