package com.hsmibot.alert.engine;

import com.hsmibot.alert.entity.Alert;
import com.hsmibot.mapping.entity.RobotMap;
import com.hsmibot.mission.entity.Mission;
import com.hsmibot.mission.execution.MissionExecutionService;
import com.hsmibot.mission.repository.MissionRepository;
import com.hsmibot.mission.route.MissionEndpointTracking;
import com.hsmibot.workflow.mqtt.MqttSettings;
import com.hsmibot.workflow.mqtt.MqttContract;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;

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
    private final MissionEndpointTracking endpoints;
    private final MqttContract contract;
    private final AlertEngineSettings settings;
    private final Clock clock;

    AlertLocationResolver(MqttSettings mqtt, MissionRepository missions, PoseHistoryService poses,
                          ZoneResolverService zones, CurrentZoneTracker tracker, MissionEndpointTracking endpoints, MqttContract contract,
                          AlertEngineSettings settings, Clock clock) {
        this.mqtt = mqtt;
        this.missions = missions;
        this.poses = poses;
        this.zones = zones;
        this.tracker = tracker;
        this.endpoints = endpoints;
        this.contract = contract;
        this.settings = settings;
        this.clock = clock;
    }

    LocationResolution atCapture(Long houseId, Long robotId, Instant at) {
        if (!mqtt.isEnabled() || !Objects.equals(mqtt.getRobotDatabaseId(), robotId)) {
            return fromTelemetry(houseId, robotId, at, false);
        }
        return resolveCapture(houseId, robotId, at, missionAt(robotId, at), false);
    }

    private Mission missionAt(Long robotId, Instant at) {
        return missions.atCapture(robotId, LocalDateTime.ofInstant(at, ZoneOffset.UTC),
                MissionExecutionService.EXECUTING, PageRequest.of(0, 1)).stream().findFirst().orElse(null);
    }

    private LocationResolution resolveCapture(Long houseId, Long robotId, Instant at, Mission mission, boolean warmZones) {
        if (mission == null) {
            var location = fromTelemetry(houseId, robotId, at, warmZones);
            return "UNKNOWN".equals(location.locationStatus()) ? pending(houseId, robotId, IDLE_SCAN_PENDING) : location;
        }
        if (covers(mission, at)) {
            var map = contract.missionMap(mission);
            var pose = poses.nearest(robotId, at, mission.getStartedAt().toInstant(ZoneOffset.UTC)).orElse(null);
            if (pose != null && matchesMap(map, pose.mapKey(), pose.mapHash())) {
                var location = resolvePose(houseId, robotId, at, warmZones, pose);
                if (!"UNKNOWN".equals(location.locationStatus())) return location;
            }
            var tracked = tracker.atCapture(robotId, houseId, mission.getMissionId(), at);
            if (tracked != null && !"UNKNOWN".equals(tracked.locationStatus())
                    && (map == null || zones.matchesCachedMap(houseId, tracked.mapId(),
                        map.path("key").asText(), map.path("sha256").asText()))) return tracked;
            var endpoint = endpoints.atCapture(mission, at).orElse(null);
            if (endpoint != null && !endpoint.confirmation().confirmedAt().isBefore(at.minus(settings.getZoneHistoryRetention()))) {
                var location = zones.resolveConfirmedEndpoint(houseId, robotId, endpoint,
                        map == null ? null : map.path("key").asText(),
                        map == null ? null : map.path("sha256").asText());
                if (location != null) return location;
            }
        }
        return pending(houseId, robotId, MISSION_ZONE_PENDING);
    }

    private static boolean covers(Mission mission, Instant at) {
        return mission.getMissionId() != null && mission.getStartedAt() != null
                && !at.isBefore(mission.getStartedAt().toInstant(ZoneOffset.UTC))
                && (mission.getCompletedAt() == null || !at.isAfter(mission.getCompletedAt().toInstant(ZoneOffset.UTC)));
    }

    private static LocationResolution pending(Long houseId, Long robotId, String source) {
        return new LocationResolution(null, null, null, null, null, null, null, null, "UNKNOWN",
                source, ZoneResolverService.correlationKey(houseId, robotId, null));
    }

    LocationResolution retry(Alert alert, Long houseId, Instant at) {
        if (!usesRobotOperation(alert)) return fromTelemetry(houseId, alert.getRobotId(), at, true);
        var mission = captureMission(alert, at);
        if (mission == null && MISSION_ZONE_PENDING.equals(alert.getLocationSource())) {
            return pending(houseId, alert.getRobotId(), MISSION_ZONE_PENDING);
        }
        return resolveCapture(houseId, alert.getRobotId(), at, mission, true);
    }

    static boolean usesRobotOperation(Alert alert) {
        return IDLE_SCAN_PENDING.equals(alert.getLocationSource()) || MISSION_ZONE_PENDING.equals(alert.getLocationSource());
    }

    Long captureMissionId(Alert alert) {
        var at = alert.getObservationTimestamp();
        var mission = captureMission(alert, at);
        return mission != null && covers(mission, at) ? mission.getMissionId() : null;
    }

    boolean matchesCaptureMap(Alert alert, RobotMap map) {
        var at = alert.getObservationTimestamp();
        var mission = captureMission(alert, at);
        return mission != null && covers(mission, at)
                && matchesMap(contract.missionMap(mission), map.getRobotMapKey(), map.getImageSha256());
    }

    private static boolean matchesMap(JsonNode expected, String key, String hash) {
        return expected == null || expected.path("key").asText().equals(key) && expected.path("sha256").asText().equals(hash);
    }

    private Mission captureMission(Alert alert, Instant at) {
        return alert.getMissionEvent() == null ? missionAt(alert.getRobotId(), at) : alert.getMissionEvent().getMission();
    }

    public void initialize(Alert alert, Long houseId, Long robotId, Instant at, Mission mission) {
        var location = mission == null ? atCapture(houseId, robotId, at) : resolveCapture(houseId, robotId, at, mission, false);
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
        alert.setPositionX(location.positionX());
        alert.setPositionY(location.positionY());
        alert.setRobotYaw(location.robotYaw());
        alert.setPoseTimestamp(location.poseTimestamp());
        alert.setLocationStatus(location.locationStatus());
        alert.setLocationSource(location.locationSource());
        alert.setCorrelationKey(location.correlationKey());
    }

    LocationResolution fromTelemetry(Long houseId, Long robotId, Instant at, boolean warmZones) {
        var pose = poses.nearest(robotId, at).orElse(null);
        return resolvePose(houseId, robotId, at, warmZones, pose);
    }

    private LocationResolution resolvePose(Long houseId, Long robotId, Instant at, boolean warmZones,
                                           PoseHistoryService.PoseSample pose) {
        if (pose == null) return LocationResolution.unknown(ZoneResolverService.correlationKey(houseId, robotId, null));
        if (warmZones) zones.warm(houseId);
        return zones.resolve(houseId, robotId, at, pose);
    }
}
