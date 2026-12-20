package com.hsmibot.alert.engine;

import com.hsmibot.alert.entity.Alert;
import com.hsmibot.mapping.entity.RobotMap;
import com.hsmibot.mission.entity.Mission;
import com.hsmibot.mission.execution.MissionExecutionService;
import com.hsmibot.mission.repository.MissionRepository;
import com.hsmibot.mission.repository.MissionStepRepository;
import com.hsmibot.mission.route.RoutePlans;
import com.hsmibot.mission.route.RoutePlan;
import tools.jackson.core.JacksonException;
import com.hsmibot.robot.service.RobotTelemetryService;
import tools.jackson.databind.json.JsonMapper;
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
import java.util.Set;

/** Selects the source of an alert's position at the time it was captured. */
@Service
public class AlertLocationResolver {
    static final String IDLE_SCAN_PENDING = "IDLE_SCAN_PENDING";
    static final String MISSION_ZONE_PENDING = "MISSION_ZONE_PENDING";

    private final MqttSettings mqtt;
    private final MissionRepository missions;
    private final PoseHistoryService poses;
    private final ZoneResolverService zones;
    private static final Duration MISSION_EVIDENCE_WINDOW = Duration.ofSeconds(3);
    private static final Set<String> MOTION = Set.of("MOVE_TO_POINT", "DOCK", "PATROL_ZONE", "FOLLOW_WALL");

    private final MissionStepRepository steps;
    private final RobotTelemetryService telemetry;
    private final JsonMapper json;
    private final MqttContract contract;
    private final AlertEngineSettings settings;
    private final Clock clock;

    AlertLocationResolver(MqttSettings mqtt, MissionRepository missions, PoseHistoryService poses,
                          ZoneResolverService zones, MissionStepRepository steps, RobotTelemetryService telemetry,
                          JsonMapper json, MqttContract contract,
                          AlertEngineSettings settings, Clock clock) {
        this.mqtt = mqtt;
        this.missions = missions;
        this.poses = poses;
        this.zones = zones;
        this.steps = steps;
        this.telemetry = telemetry;
        this.json = json;
        this.contract = contract;
        this.settings = settings;
        this.clock = clock;
    }

    LocationResolution atCapture(Long houseId, Long robotId, Instant at) {
        if (!mqtt.isEnabled() || !Objects.equals(mqtt.getRobotDatabaseId(), robotId)) {
            return fromTelemetry(houseId, robotId, at);
        }
        return resolveCapture(houseId, robotId, at, missionAt(robotId, at));
    }

    private Mission missionAt(Long robotId, Instant at) {
        return missions.atCapture(robotId, LocalDateTime.ofInstant(at, ZoneOffset.UTC),
                MissionExecutionService.EXECUTING, PageRequest.of(0, 1)).stream().findFirst().orElse(null);
    }

    private LocationResolution resolveCapture(Long houseId, Long robotId, Instant at, Mission mission) {
        if (mission == null) {
            var location = fromTelemetry(houseId, robotId, at);
            return "UNKNOWN".equals(location.locationStatus()) ? pending(houseId, robotId, IDLE_SCAN_PENDING) : location;
        }
        if (covers(mission, at)) {
            var map = contract.missionMap(mission);
            var pose = poses.nearest(robotId, at, mission.getStartedAt().toInstant(ZoneOffset.UTC)).orElse(null);
            if (pose != null && matchesMap(map, pose.mapKey(), pose.mapHash())) {
                var location = resolvePose(houseId, robotId, at, pose);
                if (!"UNKNOWN".equals(location.locationStatus())) return location;
            }
            if (telemetry.localizingMission(robotId, mission.getMissionId())) {
                return pending(houseId, robotId, MISSION_ZONE_PENDING);
            }
            var estimate = missionEstimate(houseId, robotId, at, mission, map);
            if (estimate != null) return estimate;
        }
        return LocationResolution.unknown(ZoneResolverService.correlationKey(houseId, robotId, null));
    }

    private LocationResolution missionEstimate(Long houseId, Long robotId, Instant at, Mission mission,
                                                JsonNode expectedMap) {
        RoutePlan route;
        try {
            route = RoutePlans.of(json, mission).orElse(null);
        } catch (JacksonException | IllegalArgumentException incompatibleRoute) {
            // An older route snapshot can omit fields needed to estimate the alert location.
            return null;
        }
        var status = telemetry.liveStatus(robotId);
        if (route == null || !Objects.equals(route.missionId(), mission.getMissionId())
                || status == null || status.mode() == null || !status.mode().live()
                || !"NAVIGATION".equals(status.mode().mode()) || !"ACTIVE".equals(status.mode().state())
                || !matchesMap(expectedMap, status.mode().activeMap(), status.mode().activeMapSha256())) return null;

        Instant start = mission.getStartedAt().toInstant(ZoneOffset.UTC);
        var navigationPlan = status.plan();
        if (navigationPlan != null && "map".equals(navigationPlan.frameId()) && status.sentAt() != null) {
            Instant planAt = status.sentAt().minusMillis(navigationPlan.ageMs());
            if (!planAt.isBefore(start) && recentAtCapture(planAt, at) && navigationPlan.points().size() >= 2) {
                var estimate = zones.estimateFromRoute(houseId, robotId, route.mapId(), status.mode(),
                        navigationPlan.points(), planAt);
                if (estimate != null) return estimate;
            }
        }

        if (status.navigation() == null || status.navigation().armed() || status.sentAt() == null
                || Duration.between(status.sentAt(), at).abs().compareTo(MISSION_EVIDENCE_WINDOW) > 0) return null;
        for (var step : steps.ordered(mission.getMissionId()).reversed()) {
            if (step.getAction() == null || !MOTION.contains(step.getAction()) || step.getStartedAt() == null
                    || step.getStartedAt().toInstant(ZoneOffset.UTC).isAfter(at)) continue;
            if (!"COMPLETED".equals(step.getStatus()) || step.getCompletedAt() == null
                    || "PATROL_ZONE".equals(step.getAction()) || "FOLLOW_WALL".equals(step.getAction())) return null;
            Instant completed = step.getCompletedAt().toInstant(ZoneOffset.UTC);
            if (completed.isBefore(start) || !recentAtCapture(completed, at)) return null;
            if (route.targets() == null) return null;
            var destinations = route.targets().stream()
                    .filter(target -> Objects.equals(step.getMissionStepId(), target.missionStepId())).toList();
            if (destinations.size() != 1) return null;
            var destination = destinations.getFirst();
            return zones.estimateFromDestination(houseId, robotId, route.mapId(), status.mode(),
                    destination.x(), destination.y(), completed);
        }
        return null;
    }

    private static boolean recentAtCapture(Instant sampleAt, Instant eventAt) {
        return !sampleAt.isAfter(eventAt) && !sampleAt.plus(MISSION_EVIDENCE_WINDOW).isBefore(eventAt);
    }

    private static boolean covers(Mission mission, Instant at) {
        return mission != null && mission.getMissionId() != null && mission.getStartedAt() != null
                && !at.isBefore(mission.getStartedAt().toInstant(ZoneOffset.UTC))
                && (mission.getCompletedAt() == null || !at.isAfter(mission.getCompletedAt().toInstant(ZoneOffset.UTC)));
    }

    private static LocationResolution pending(Long houseId, Long robotId, String source) {
        return new LocationResolution(null, null, null, null, null, null, null, null, "UNKNOWN",
                source, ZoneResolverService.correlationKey(houseId, robotId, null));
    }

    LocationResolution retry(Alert alert, Long houseId, Instant at) {
        if (!usesRobotOperation(alert)) return fromTelemetry(houseId, alert.getRobotId(), at);
        var mission = captureMission(alert, at);
        if (MISSION_ZONE_PENDING.equals(alert.getLocationSource())) {
            if (!covers(mission, at)) return pending(houseId, alert.getRobotId(), MISSION_ZONE_PENDING);
            var pose = poses.nearest(alert.getRobotId(), at, mission.getStartedAt().toInstant(ZoneOffset.UTC)).orElse(null);
            return pose != null && matchesMap(contract.missionMap(mission), pose.mapKey(), pose.mapHash())
                    ? resolvePose(houseId, alert.getRobotId(), at, pose)
                    : pending(houseId, alert.getRobotId(), MISSION_ZONE_PENDING);
        }
        return resolveCapture(houseId, alert.getRobotId(), at, mission);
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
        var location = mission == null ? atCapture(houseId, robotId, at) : resolveCapture(houseId, robotId, at, mission);
        initialize(alert, robotId, at, location);
    }

    void initialize(Alert alert, Long robotId, Instant at, LocationResolution location) {
        alert.setRobotId(robotId);
        alert.setFirstDetectedAt(at);
        alert.setLastDetectedAt(at);
        alert.setObservationTimestamp(at);
        apply(alert, location);
        var now = clock.instant();
        if (!"UNKNOWN".equals(location.locationStatus())) alert.setLocationResolvedAt(now);
        if ((IDLE_SCAN_PENDING.equals(location.locationSource()) || MISSION_ZONE_PENDING.equals(location.locationSource())
                || "POSE_ZONE_PENDING".equals(location.locationSource()))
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
        alert.setLocationMapHash(location.mapHash());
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

    LocationResolution fromTelemetry(Long houseId, Long robotId, Instant at) {
        var pose = poses.nearest(robotId, at).orElse(null);
        return resolvePose(houseId, robotId, at, pose);
    }

    private LocationResolution resolvePose(Long houseId, Long robotId, Instant at,
                                           PoseHistoryService.PoseSample pose) {
        if (pose == null) return LocationResolution.unknown(ZoneResolverService.correlationKey(houseId, robotId, null));
        zones.warm(houseId);
        return zones.resolve(houseId, robotId, at, pose);
    }
}
