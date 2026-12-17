package com.hsmibot.alert.engine;

import com.hsmibot.mission.execution.MissionExecutionService;
import com.hsmibot.mission.repository.MissionRepository;
import com.hsmibot.workflow.mqtt.MqttSettings;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Objects;

/** Selects the source of an alert's position at the time it was captured. */
@Service
class AlertLocationResolver {
    static final String IDLE_SCAN_PENDING = "IDLE_SCAN_PENDING";

    private final MqttSettings mqtt;
    private final MissionRepository missions;
    private final PoseHistoryService poses;
    private final ZoneResolverService zones;
    private final MissionAlertLocation missionLocation;

    AlertLocationResolver(MqttSettings mqtt, MissionRepository missions, PoseHistoryService poses,
                          ZoneResolverService zones, MissionAlertLocation missionLocation) {
        this.mqtt = mqtt;
        this.missions = missions;
        this.poses = poses;
        this.zones = zones;
        this.missionLocation = missionLocation;
    }

    LocationResolution atCapture(Long houseId, Long robotId, Instant at) {
        if (!mqtt.isEnabled() || !Objects.equals(mqtt.getRobotDatabaseId(), robotId)) {
            return fromTelemetry(houseId, robotId, at, false);
        }
        var mission = missions.atCapture(robotId, LocalDateTime.ofInstant(at, ZoneOffset.UTC),
                MissionExecutionService.EXECUTING, PageRequest.of(0, 1)).stream().findFirst().orElse(null);
        if (mission == null) {
            return new LocationResolution(null, null, null, null, null, null, null, null,
                    "UNKNOWN", IDLE_SCAN_PENDING, "fire:" + houseId + ":" + robotId + ":unknown");
        }
        var location = fromTelemetry(houseId, robotId, at, false);
        if (!"UNKNOWN".equals(location.locationStatus())) return location;

        var zone = missionLocation.estimate(mission, houseId, at);
        if (zone == null) return location;
        return new LocationResolution(zone.getMap().getMapId(), zone.getMap().getMapVersion(), zone,
                zone.getZoneName(), null, null, null, null, "ESTIMATED", "MISSION_ESTIMATE",
                location.correlationKey());
    }

    LocationResolution fromTelemetry(Long houseId, Long robotId, Instant at, boolean warmZones) {
        var pose = poses.nearest(robotId, at).orElse(null);
        if (pose != null && warmZones) zones.warm(houseId);
        return zones.resolve(houseId, robotId, at, pose);
    }
}
