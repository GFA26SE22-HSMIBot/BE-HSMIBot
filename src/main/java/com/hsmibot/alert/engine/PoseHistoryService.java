package com.hsmibot.alert.engine;

import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.NavigableMap;
import java.util.TreeMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Bounded in-memory pose ring per robot for capture-time zone resolution.
 * Thread-safe; samples older than retention are dropped on write/read.
 */
@Service
public class PoseHistoryService {
    public record ZonePosition(Long mapId, Long zoneId, String zoneName, Instant at) {}

    public record PoseSample(Instant at, Long mapId, String mapKey, double x, double y, double yaw,
                             boolean localizationReady, String mapHash, ZonePosition zone) {
        public PoseSample(Instant at, Long mapId, String mapKey, double x, double y, double yaw,
                          boolean localizationReady) {
            this(at, mapId, mapKey, x, y, yaw, localizationReady, null, null);
        }

        PoseSample withZone(ZonePosition value) {
            return new PoseSample(at, mapId, mapKey, x, y, yaw, localizationReady, mapHash, value);
        }
    }

    private final AlertEngineSettings settings;
    private final Map<Long, NavigableMap<Instant, PoseSample>> rings = new ConcurrentHashMap<>();

    public PoseHistoryService(AlertEngineSettings settings) {
        this.settings = settings;
    }

    public void record(Long robotId, PoseSample sample) {
        if (robotId == null || sample == null || sample.at() == null) return;
        var ring = rings.computeIfAbsent(robotId, id -> new TreeMap<>());
        synchronized (ring) {
            if (!ring.isEmpty() && ring.lastKey().isAfter(sample.at())) return;
            prune(ring, sample.at());
            ring.compute(sample.at(), (at, previous) -> previous != null && previous.zone() != null
                    && previous.withZone(null).equals(sample) ? previous : sample);
            while (ring.size() > Math.max(8, settings.getPoseHistoryCapacity())) ring.pollFirstEntry();
        }
    }

    public void clear(Long robotId) {
        rings.remove(robotId);
    }

    /** Enrich the exact pose still present in the ring. A reset or a newer same-time pose wins. */
    public void recordZone(Long robotId, PoseSample pose, ZonePosition zone) {
        var ring = rings.get(robotId);
        if (ring == null) return;
        synchronized (ring) {
            ring.computeIfPresent(pose.at(), (at, existing) ->
                    existing.withZone(null).equals(pose) ? existing.withZone(zone) : existing);
        }
    }

    public Optional<PoseSample> nearest(Long robotId, Instant observationAt) {
        if (robotId == null || observationAt == null) return Optional.empty();
        var ring = rings.get(robotId);
        if (ring == null) return Optional.empty();
        synchronized (ring) {
            prune(ring, observationAt);
            PoseSample best = null;
            PoseSample lastAtCapture = null;
            long bestDelta = Long.MAX_VALUE;
            long maxGapMs = settings.getMaxPoseInterpolationGap().toMillis();
            for (PoseSample sample : ring.values()) {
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

    private void prune(NavigableMap<Instant, PoseSample> ring, Instant now) {
        ring.headMap(now.minus(settings.getPoseHistoryRetention()), false).clear();
    }
}
