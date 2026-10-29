package com.hsmibot.workflow.mqtt;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * Accelerates a committed cancel; it is not the safety mechanism. Renewal has already stopped,
 * so the Robot's two-second lease still stops motion if every CANCEL publication is lost.
 * Volatile by design: a restarted Backend never renews, so nothing needs to be resumed.
 */
@Component
public class MqttCancelPublisher {
    static final long WINDOW_NANOS = TimeUnit.SECONDS.toNanos(10);
    static final long INTERVAL_NANOS = TimeUnit.MILLISECONDS.toNanos(500);
    public static final long EXPIRY_SECONDS = 10;
    private static final Logger log = LoggerFactory.getLogger(MqttCancelPublisher.class);
    private record Pending(String payload, long until, long next) {}
    private final MqttSettings settings;
    private final ObjectProvider<MqttWire> wires;
    private final Map<Long, Pending> pending = new ConcurrentHashMap<>();

    public MqttCancelPublisher(MqttSettings settings, ObjectProvider<MqttWire> wires) {
        this.settings = settings; this.wires = wires;
    }

    /** Registers publication for after the caller's transaction commits; rollback publishes nothing. */
    public void afterCommit(Long commandId, String payload) {
        Runnable add = () -> { long now = System.nanoTime(); pending.put(commandId, new Pending(payload, now + WINDOW_NANOS, now)); };
        if (!TransactionSynchronizationManager.isSynchronizationActive()) { add.run(); return; }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCommit() { add.run(); }
        });
    }
    public void resolved(Long commandId) { pending.remove(commandId); }
    public boolean pending(Long commandId) { return pending.containsKey(commandId); }

    @Scheduled(fixedDelay = 100)
    public void drain() {
        if (pending.isEmpty()) return;
        var wire = wires.getIfAvailable();
        long now = System.nanoTime();
        for (var entry : pending.entrySet()) {
            var p = entry.getValue();
            if (now - p.until() >= 0) { pending.remove(entry.getKey(), p); continue; }
            if (now - p.next() < 0 || wire == null || !wire.ready()) continue;
            try {
                wire.publish(settings.cancels(), p.payload(), EXPIRY_SECONDS);
                pending.replace(entry.getKey(), p, new Pending(p.payload(), p.until(), now + INTERVAL_NANOS));
            } catch (RuntimeException e) {
                log.warn("MQTT cancel {} publication deferred ({})", entry.getKey(), e.getClass().getSimpleName());
            }
        }
    }
}
