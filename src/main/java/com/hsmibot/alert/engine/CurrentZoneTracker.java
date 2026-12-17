package com.hsmibot.alert.engine;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.hsmibot.mission.execution.MissionExecutionService;
import com.hsmibot.mission.execution.MissionWindowChanged;
import com.hsmibot.mission.repository.MissionRepository;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;

/** Keeps contiguous zone intervals from the existing telemetry worker. Reads are bounded by the Mission window. */
@Component
class CurrentZoneTracker {
    static final String SOURCE = "MISSION_ZONE";
    private record MissionKey(Long robotId, Long missionId) {}
    private record Interval(Long houseId, LocationResolution location, Instant through) {}
    private record Session(MissionWindowChanged window, NavigableMap<Instant, Interval> intervals) {
        Session(MissionWindowChanged window) {
            this(window, new TreeMap<>());
        }
    }

    private final AlertEngineSettings settings;
    private final MissionRepository missions;
    private final Map<Long, Optional<Session>> active = new ConcurrentHashMap<>();
    private final Cache<MissionKey, Session> completed;

    CurrentZoneTracker(AlertEngineSettings settings, MissionRepository missions) {
        this.settings = settings;
        this.missions = missions;
        completed = Caffeine.newBuilder().maximumSize(256).expireAfterWrite(settings.getZoneHistoryRetention()).build();
    }

    @TransactionalEventListener
    void missionWindowChanged(MissionWindowChanged window) {
        active.compute(window.robotId(), (id, existing) -> {
            if (window.completedAt() == null) return Optional.of(new Session(window));
            if (existing == null || existing.isEmpty()) return Optional.empty();
            var session = existing.get();
            if (!session.window().missionId().equals(window.missionId())) return existing;
            synchronized (session.intervals()) {
                completed.put(new MissionKey(id, window.missionId()), new Session(window, session.intervals()));
            }
            return Optional.empty();
        });
    }

    void record(Long robotId, Long houseId, Instant at, LocationResolution location) {
        // Recover once on the first usable sample after a Backend restart. Mission events own subsequent changes.
        var current = houseId == null ? active.getOrDefault(robotId, Optional.empty())
                : active.computeIfAbsent(robotId, id -> missions
                        .findFirstByRobotRobotIdAndStatusInOrderByCreatedAtAscMissionIdAsc(id, MissionExecutionService.EXECUTING)
                        .filter(mission -> mission.getStartedAt() != null)
                        .map(mission -> new Session(new MissionWindowChanged(id, mission.getMissionId(),
                                mission.getStartedAt().toInstant(ZoneOffset.UTC), null))));
        if (current.isEmpty() || at.isBefore(current.get().window().startedAt())) return;
        var session = current.get();
        var intervals = session.intervals();
        synchronized (intervals) {
            var ended = completed.getIfPresent(new MissionKey(robotId, session.window().missionId()));
            if (ended != null && at.isAfter(ended.window().completedAt())) return;
            var latest = intervals.lastEntry();
            if (latest != null && at.isBefore(latest.getValue().through())) return;
            if (location == null && latest == null) return;
            var next = location != null ? new Interval(houseId, location, at)
                    : unavailable(robotId, latest.getValue().houseId(), at);
            if (latest != null && sameZone(latest.getValue(), next)
                    && !at.isAfter(latest.getValue().through().plus(settings.getMaxPoseInterpolationGap()))) {
                intervals.put(latest.getKey(), next);
            } else {
                intervals.put(at, next);
            }
            while (intervals.size() > settings.getPoseHistoryCapacity()) intervals.pollFirstEntry();
        }
    }

    LocationResolution atCapture(Long robotId, Long houseId, Long missionId, Instant at) {
        var session = active.getOrDefault(robotId, Optional.empty())
                .filter(current -> missionId.equals(current.window().missionId()))
                .orElseGet(() -> completed.getIfPresent(new MissionKey(robotId, missionId)));
        if (session == null || session.window().completedAt() != null && at.isAfter(session.window().completedAt())) return null;
        var intervals = session.intervals();
        synchronized (intervals) {
            var entry = intervals.floorEntry(at);
            if (entry == null) return null;
            var interval = entry.getValue();
            if (!Objects.equals(houseId, interval.houseId())
                    || interval.through().plus(settings.getMaxPoseInterpolationGap()).isBefore(at)) return null;
            var location = interval.location();
            Instant verifiedAt = interval.through().isAfter(at) ? at : interval.through();
            return new LocationResolution(location.mapId(), location.mapVersion(), location.zone(),
                    location.zoneNameSnapshot(), null, null, null, verifiedAt,
                    location.locationStatus(), location.locationSource(), location.correlationKey());
        }
    }

    private static Interval unavailable(Long robotId, Long houseId, Instant at) {
        return new Interval(houseId, new LocationResolution(null, null, null, null, null, null, null, null,
                "UNKNOWN", SOURCE, ZoneResolverService.correlationKey(houseId, robotId, null)), at);
    }

    void discardLayout(Long houseId) {
        for (var session : active.values()) session.ifPresent(value -> discardLayout(value, houseId));
        for (var session : completed.asMap().values()) discardLayout(session, houseId);
    }

    private static void discardLayout(Session session, Long houseId) {
        synchronized (session.intervals()) {
            session.intervals().entrySet().removeIf(entry -> houseId.equals(entry.getValue().houseId()));
        }
    }

    private static boolean sameZone(Interval first, Interval second) {
        if (!Objects.equals(first.houseId(), second.houseId())) return false;
        var a = first.location();
        var b = second.location();
        return Objects.equals(a.mapId(), b.mapId())
                && Objects.equals(a.mapVersion(), b.mapVersion())
                && Objects.equals(a.correlationKey(), b.correlationKey())
                && Objects.equals(a.zoneNameSnapshot(), b.zoneNameSnapshot())
                && Objects.equals(a.locationStatus(), b.locationStatus());
    }
}
