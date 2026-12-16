package com.hsmibot.alert.engine;

import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Bounded in-memory pose ring per robot for capture-time zone resolution.
 * Thread-safe; samples older than retention are dropped on write/read.
 */
@Service
public class PoseHistoryService {
    public record PoseSample(Instant at, Long mapId, String mapKey, double x, double y, double yaw,
                             boolean localizationReady) {}

    private final AlertEngineSettings settings;
    private final Map<Long, Deque<PoseSample>> rings = new ConcurrentHashMap<>();

    public PoseHistoryService(AlertEngineSettings settings) {
        this.settings = settings;
    }

    public void record(Long robotId, PoseSample sample) {
        if (robotId == null || sample == null || sample.at() == null) return;
        Deque<PoseSample> ring = rings.computeIfAbsent(robotId, id -> new ArrayDeque<>());
        synchronized (ring) {
            prune(ring, sample.at());
            // A fresh telemetry packet can still carry a pose older than the last one.
            // Preserve newer samples and replace an equal-time sample with its latest readiness.
            if (!ring.isEmpty() && ring.peekLast().at().isAfter(sample.at())) return;
            if (!ring.isEmpty() && ring.peekLast().at().equals(sample.at())) ring.removeLast();
            ring.addLast(sample);
            while (ring.size() > Math.max(8, settings.getPoseHistoryCapacity())) {
                ring.removeFirst();
            }
        }
    }

    public Optional<PoseSample> nearest(Long robotId, Instant observationAt) {
        if (robotId == null || observationAt == null) return Optional.empty();
        Deque<PoseSample> ring = rings.get(robotId);
        if (ring == null) return Optional.empty();
        synchronized (ring) {
            prune(ring, observationAt);
            PoseSample best = null;
            PoseSample lastAtCapture = null;
            long bestDelta = Long.MAX_VALUE;
            long maxGapMs = settings.getMaxPoseInterpolationGap().toMillis();
            for (PoseSample sample : ring) {
                if (sample.at().isAfter(observationAt)) break;
                lastAtCapture = sample;
                long delta = Math.abs(sample.at().toEpochMilli() - observationAt.toEpochMilli());
                if (delta <= maxGapMs && delta < bestDelta) {
                    best = sample;
                    bestDelta = delta;
                }
            }
            if (best == null && lastAtCapture != null && lastAtCapture.localizationReady()
                    && !observationAt.isAfter(Instant.now())
                    && !lastAtCapture.at().plus(settings.getPoseMaxAge()).isBefore(observationAt)) {
                best = lastAtCapture;
            }
            if (best == null) return Optional.empty();
            long ageVsNow = Math.abs(Instant.now().toEpochMilli() - best.at().toEpochMilli());
            if (ageVsNow > settings.getPoseHistoryRetention().toMillis()) return Optional.empty();
            return Optional.of(best);
        }
    }

    private void prune(Deque<PoseSample> ring, Instant now) {
        Instant cutoff = now.minus(settings.getPoseHistoryRetention());
        while (!ring.isEmpty() && ring.peekFirst().at().isBefore(cutoff)) {
            ring.removeFirst();
        }
    }
}
