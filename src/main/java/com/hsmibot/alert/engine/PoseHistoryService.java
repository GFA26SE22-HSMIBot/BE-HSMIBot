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
                             boolean localizationReady, String mapHash, String source) {
        public PoseSample(Instant at, Long mapId, String mapKey, double x, double y, double yaw,
                          boolean localizationReady, String mapHash) {
            this(at, mapId, mapKey, x, y, yaw, localizationReady, mapHash, null);
        }
        public PoseSample(Instant at, Long mapId, String mapKey, double x, double y, double yaw,
                          boolean localizationReady) {
            this(at, mapId, mapKey, x, y, yaw, localizationReady, null);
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
            ring.put(sample.at(), sample);
            while (ring.size() > Math.max(8, settings.getPoseHistoryCapacity())) ring.pollFirstEntry();
        }
    }

    /** Keep older capture-time samples, but never reuse a pose across loss of localization or a source change. */
    public void invalidate(Long robotId, Instant at) {
        record(robotId, new PoseSample(at, null, null, 0, 0, 0, false));
    }

    public Optional<PoseSample> nearest(Long robotId, Instant observationAt) {
        return nearest(robotId, observationAt, null);
    }

    Optional<PoseSample> nearest(Long robotId, Instant observationAt, Instant notBefore) {
        if (robotId == null || observationAt == null) return Optional.empty();
        var ring = rings.get(robotId);
        if (ring == null) return Optional.empty();
        synchronized (ring) {
            Instant now = Instant.now();
            prune(ring, now);
            var entry = ring.floorEntry(observationAt);
            if (entry == null || !entry.getValue().localizationReady()
                    || (notBefore != null && entry.getKey().isBefore(notBefore))
                    || entry.getKey().plus(settings.getMaxPoseInterpolationGap()).isBefore(observationAt)) {
                return Optional.empty();
            }
            return Optional.of(entry.getValue());
        }
    }

    private void prune(NavigableMap<Instant, PoseSample> ring, Instant now) {
        ring.headMap(now.minus(settings.getPoseHistoryRetention()), false).clear();
    }
}
