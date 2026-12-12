package com.hsmibot.alert.engine;

import com.hsmibot.mapping.entity.Zone;
import com.hsmibot.mapping.service.ActiveMaps;
import com.hsmibot.mission.entity.Mission;
import com.hsmibot.mission.entity.MissionStep;
import com.hsmibot.mission.repository.MissionStepRepository;
import com.hsmibot.robot.service.RobotTelemetryService;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** Uses the Mission's registered map and marks route-derived zones as estimates. */
@Service
class MissionAlertLocation {
    private static final Duration MAX_GAP = Duration.ofSeconds(3);
    private static final Set<String> MOTION = Set.of("MOVE_TO_POINT", "DOCK", "PATROL_ZONE", "FOLLOW_WALL");
    private final MissionStepRepository steps;
    private final RobotTelemetryService telemetry;
    private final ActiveMaps maps;
    private final ZoneResolverService zones;
    private final JsonMapper json;

    MissionAlertLocation(MissionStepRepository steps, RobotTelemetryService telemetry, ActiveMaps maps,
                         ZoneResolverService zones, JsonMapper json) {
        this.steps = steps;
        this.telemetry = telemetry;
        this.maps = maps;
        this.zones = zones;
        this.json = json;
    }

    Zone estimate(Mission mission, Long houseId, Instant at) {
        if (mission.getRoutePlan() == null || mission.getStartedAt() == null
                || at.isBefore(mission.getStartedAt().toInstant(ZoneOffset.UTC))) return null;
        JsonNode route = json.valueToTree(mission.getRoutePlan());
        var map = maps.find(houseId).orElse(null);
        var status = telemetry.liveStatus(mission.getRobot().getRobotId());
        if (map == null || !route.path("mapId").isIntegralNumber() || route.path("mapId").asLong() != map.getMapId() || status == null
                || status.mode() == null || !status.mode().live()
                || !"NAVIGATION".equals(status.mode().mode())
                || !Objects.equals(map.getRobotMapKey(), status.mode().activeMap())
                || map.getImageSha256() == null || !map.getImageSha256().equals(status.mode().activeMapSha256())) return null;
        if (status.plan() != null) {
            Instant planAt = status.lastSeenAt().minusMillis(status.plan().ageMs());
            return !planAt.isAfter(at) && Duration.between(planAt, at).compareTo(MAX_GAP) <= 0
                    ? zones.routeZone(map.getMapId(), status.plan().points()) : null;
        }
        if (status.navigation() == null || status.navigation().armed()
                || Duration.between(status.lastSeenAt(), at).abs().compareTo(MAX_GAP) > 0) return null;

        List<MissionStep> ordered = steps.ordered(mission.getMissionId());
        for (MissionStep step : ordered.reversed()) {
            if (step.getAction() == null || !MOTION.contains(step.getAction()) || step.getStartedAt() == null
                    || step.getStartedAt().toInstant(ZoneOffset.UTC).isAfter(at)) continue;
            if (!"COMPLETED".equals(step.getStatus()) || step.getCompletedAt() == null
                    || "PATROL_ZONE".equals(step.getAction()) || "FOLLOW_WALL".equals(step.getAction())) return null;
            Instant completed = step.getCompletedAt().toInstant(ZoneOffset.UTC);
            if (completed.isAfter(at) || Duration.between(completed, at).compareTo(MAX_GAP) > 0) return null;
            for (JsonNode target : route.path("targets")) {
                if (target.path("missionStepId").asLong() == step.getMissionStepId()
                        && target.path("x").isNumber() && target.path("y").isNumber() && target.path("yaw").isNumber()) {
                    return zones.resolveOnMap(map, houseId, mission.getRobot().getRobotId(),
                            target.path("x").asDouble(), target.path("y").asDouble(), target.path("yaw").asDouble(),
                            completed, "MISSION_ESTIMATE").zone();
                }
            }
            return null;
        }
        return null;
    }
}
