package com.hsmibot.alert.engine;

import com.hsmibot.alert.entity.Alert;
import com.hsmibot.mission.entity.Mission;
import com.hsmibot.mission.execution.MissionExecutionService;
import com.hsmibot.mission.repository.MissionRepository;
import com.hsmibot.workflow.mqtt.MqttSettings;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Objects;

/** Selects the source of an alert's position at the time it was captured. */
@Service
public class AlertLocationResolver {
    static final String IDLE_SCAN_PENDING = "IDLE_SCAN_PENDING";
    static final String MISSION_ZONE_PENDING = "MISSION_ZONE_PENDING";

    private final MqttSettings mqtt;
    private final MissionRepository missions;
    private final PoseHistoryService poses;
    private final ZoneResolverService zones;
    private final CurrentZoneTracker tracker;
    private final AlertEngineSettings settings;
    private final Clock clock;

    AlertLocationResolver(MqttSettings mqtt, MissionRepository missions, PoseHistoryService poses,
                          ZoneResolverService zones, CurrentZoneTracker tracker, AlertEngineSettings settings, Clock clock) {
        this.mqtt = mqtt;
        this.missions = missions;
        this.poses = poses;
        this.zones = zones;
        this.tracker = tracker;
        this.settings = settings;
        this.clock = clock;
    }

    LocationResolution atCapture(Long houseId, Long robotId, Instant at) {
        if (!mqtt.isEnabled() || !Objects.equals(mqtt.getRobotDatabaseId(), robotId)) {
            return fromTelemetry(houseId, robotId, at, false);
        }
        var mission = missionAt(robotId, at);
        if (mission == null) {
            return new LocationResolution(null, null, null, null, null, null, null, null,
                    "UNKNOWN", IDLE_SCAN_PENDING, "fire:" + houseId + ":" + robotId + ":unknown");
        }
        return duringMission(houseId, robotId, at, mission);
    }

    private Mission missionAt(Long robotId, Instant at) {
        return missions.atCapture(robotId, LocalDateTime.ofInstant(at, ZoneOffset.UTC),
                MissionExecutionService.EXECUTING, PageRequest.of(0, 1)).stream().findFirst().orElse(null);
    }

    private LocationResolution duringMission(Long houseId, Long robotId, Instant at, Mission mission) {
        if (mission != null && mission.getMissionId() != null && mission.getStartedAt() != null
                && !at.isBefore(mission.getStartedAt().toInstant(ZoneOffset.UTC))
                && (mission.getCompletedAt() == null || !at.isAfter(mission.getCompletedAt().toInstant(ZoneOffset.UTC)))) {
            var location = tracker.atCapture(robotId, houseId, mission.getMissionId(), at);
            if (location != null) return location;
        }
        return new LocationResolution(null, null, null, null, null, null, null, null, "UNKNOWN",
                MISSION_ZONE_PENDING, ZoneResolverService.correlationKey(houseId, robotId, null));
    }

    LocationResolution retry(Alert alert, Long houseId, Instant at) {
        if (MISSION_ZONE_PENDING.equals(alert.getLocationSource())) {
            var mission = alert.getMissionEvent() == null ? missionAt(alert.getRobotId(), at) : alert.getMissionEvent().getMission();
            return duringMission(houseId, alert.getRobotId(), at, mission);
        }
        return fromTelemetry(houseId, alert.getRobotId(), at, true);
    }

    public void initialize(Alert alert, Long houseId, Long robotId, Instant at, Mission mission) {
        var location = mission == null ? atCapture(houseId, robotId, at) : duringMission(houseId, robotId, at, mission);
        initialize(alert, robotId, at, location);
    }

    void initialize(Alert alert, Long robotId, Instant at, LocationResolution location) {
        alert.setRobotId(robotId);
        alert.setFirstDetectedAt(at);
        alert.setLastDetectedAt(at);
        alert.setObservationTimestamp(at);
        apply(alert, location);
        var now = clock.instant();
        if ("UNKNOWN".equals(location.locationStatus())
                && !CurrentZoneTracker.SOURCE.equals(location.locationSource())
                && !at.isBefore(now.minus(retention(location.locationSource())))
                && !at.isAfter(now.plus(settings.getMaxPoseInterpolationGap()))) {
            alert.setLocationStatus("PENDING");
        }
    }

    Duration retention(String source) {
        return MISSION_ZONE_PENDING.equals(source) ? settings.getZoneHistoryRetention() : settings.getPoseHistoryRetention();
    }

    static void apply(Alert alert, LocationResolution location) {
        alert.setMapId(location.mapId());
        alert.setMapVersion(location.mapVersion());
        alert.setZone(location.zone());
        alert.setZoneNameSnapshot(location.zoneNameSnapshot());
        alert.setPoseTimestamp(location.poseTimestamp());
        alert.setLocationStatus(location.locationStatus());
        alert.setLocationSource(location.locationSource());
        alert.setCorrelationKey(location.correlationKey());
    }

    LocationResolution fromTelemetry(Long houseId, Long robotId, Instant at, boolean warmZones) {
        var pose = poses.nearest(robotId, at).orElse(null);
        if (pose != null && warmZones) zones.warm(houseId);
        return zones.resolve(houseId, robotId, at, pose);
    }
}
