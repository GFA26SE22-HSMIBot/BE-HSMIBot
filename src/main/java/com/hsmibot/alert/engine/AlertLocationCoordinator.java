package com.hsmibot.alert.engine;

import com.hsmibot.alert.entity.Alert;
import com.hsmibot.alert.entity.AlertLocationSnapshot;
import com.hsmibot.alert.repository.AlertRecipientRepository;
import com.hsmibot.alert.repository.AlertRepository;
import com.hsmibot.common.api.ApiException;
import com.hsmibot.mapping.entity.RobotMap;
import com.hsmibot.mapping.service.ActiveMaps;
import com.hsmibot.mission.execution.MissionExecutionService;
import com.hsmibot.mission.repository.MissionRepository;
import com.hsmibot.navigation.LocalizationService;
import com.hsmibot.realtime.HouseRealtimePublisher;
import com.hsmibot.robot.service.RobotTelemetryService;
import com.hsmibot.workflow.mqtt.MqttSettings;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

/** Enriches committed alerts independently of their delivery and evidence processing. */
@Service
public class AlertLocationCoordinator {
    static final Duration EVENT_WINDOW = Duration.ofSeconds(6);
    private static final Logger log = LoggerFactory.getLogger(AlertLocationCoordinator.class);

    private record Request(String id, Long houseId, Long mapId, String mapKey, String mapHash,
                           Instant eventAt, Instant sentAt) {}

    private final Map<Long, Request> requests = new LinkedHashMap<>();
    private final AlertRepository alerts;
    private final AlertRecipientRepository recipients;
    private final RobotTelemetryService telemetry;
    private final MissionRepository missions;
    private final LocalizationService operations;
    private final ActiveMaps maps;
    private final ZoneResolverService zones;
    private final PoseHistoryService poses;
    private final HouseRealtimePublisher realtime;
    private final Clock clock;
    private final MqttSettings mqtt;

    public AlertLocationCoordinator(AlertRepository alerts, AlertRecipientRepository recipients,
                                    RobotTelemetryService telemetry, MissionRepository missions,
                                    LocalizationService operations, ActiveMaps maps, ZoneResolverService zones,
                                    PoseHistoryService poses,
                                    HouseRealtimePublisher realtime, Clock clock,
                                    MqttSettings mqtt) {
        this.alerts = alerts;
        this.recipients = recipients;
        this.telemetry = telemetry;
        this.missions = missions;
        this.operations = operations;
        this.maps = maps;
        this.zones = zones;
        this.poses = poses;
        this.realtime = realtime;
        this.clock = clock;
        this.mqtt = mqtt;
    }

    @Scheduled(fixedDelay = 1000)
    @Transactional
    public void enrichPendingAlerts() {
        var pending = alerts.findByLocationStatusOrderByObservationTimestampAscAlertIdAsc("PENDING", PageRequest.of(0, 256));
        var byRobot = pending.stream().collect(Collectors.groupingBy(Alert::getRobotId));
        requests.keySet().removeIf(robot -> !byRobot.containsKey(robot) && operations.find(requests.get(robot).id())
                .map(view -> !"SENT".equals(view.status())).orElse(true));
        byRobot.forEach(this::enrich);
    }

    private void enrich(Long robotId, List<Alert> pending) {
        pending = pending.stream().filter(alert -> !resolveFromTelemetry(alert)).toList();
        if (pending.isEmpty()) return;
        Long houseId = pending.getFirst().getHouse().getHouseId();
        RobotMap map = maps.find(houseId).orElse(null);
        var request = requests.get(robotId);
        if (request != null) {
            var outcome = operations.find(request.id()).orElse(null);
            if (outcome != null && "SENT".equals(outcome.status())) return;
            requests.remove(robotId);
            var data = operations.alertLocationResult(request.id()).orElse(null);
            Instant observed = outcome == null ? null : outcome.observedAt();
            Instant localizedAt = data == null ? null : Instant.parse(data.path("localizedAt").asText());
            boolean valid = data != null && observed != null && !observed.isBefore(request.sentAt().minusSeconds(1))
                    && !observed.isAfter(request.sentAt().plusSeconds(10))
                    && !localizedAt.isBefore(request.eventAt()) && !localizedAt.isAfter(observed)
                    && map != null && request.houseId().equals(houseId) && request.mapId().equals(map.getMapId())
                    && Objects.equals(request.mapHash(), map.getImageSha256())
                    && Objects.equals(request.mapKey(), map.getRobotMapKey())
                    && request.mapHash().equals(data.path("mapSha256").asText())
                    && request.mapKey().equals(data.path("mapKey").asText());
            LocationResolution resolved = valid ? zones.resolveOnMap(map, houseId, robotId, data.path("x").asDouble(),
                    data.path("y").asDouble(), data.path("yaw").asDouble(), localizedAt, data.path("source").asText()) : null;
            Instant through = valid ? localizedAt : observed == null ? request.sentAt() : observed;
            log.info("Alert location fallback robotId={} requestId={} result={} code={} verified={}",
                    robotId, request.id(), outcome == null ? "MISSING" : outcome.status(),
                    outcome == null ? null : outcome.code(), valid);
            for (Alert alert : pending) {
                if (houseId.equals(alert.getHouse().getHouseId())
                        && alert.getObservationTimestamp() != null
                        && !alert.getObservationTimestamp().isBefore(request.eventAt())
                        && !alert.getObservationTimestamp().isAfter(through)) update(alert, resolved);
            }
            return;
        }
        Instant now = clock.instant();
        var preparingMission = telemetry.localizingMissionId(robotId);
        boolean preparing = preparingMission != null && preparingMission > 0;
        boolean canRequest = mqtt.isEnabled() && telemetry.recentlyOnline(robotId)
                && map != null && "READY".equals(map.getStatus()) && map.getRobotMapKey() != null
                && maps.imageSha256(map) != null
                && (preparing || !missions.existsByRobotRobotIdAndStatusIn(robotId, MissionExecutionService.EXECUTING));
        for (Alert alert : pending) {
            Instant eventAt = alert.getObservationTimestamp();
            if (!houseId.equals(alert.getHouse().getHouseId()) || eventAt == null || eventAt.isBefore(now.minus(EVENT_WINDOW))
                    || eventAt.isAfter(now)) {
                update(alert, null);
                continue;
            }
            if (!canRequest || awaitingZone(alert)) continue;
            try {
                var operation = preparing ? operations.locateAlertDuringPreparation(houseId, robotId, eventAt)
                        : operations.locateAlert(houseId, robotId, eventAt);
                requests.put(robotId, new Request(operation.requestId(), houseId, map.getMapId(),
                        map.getRobotMapKey(), map.getImageSha256(), eventAt, operation.sentAt()));
                log.info("Alert location fallback requested robotId={} alertId={} requestId={}",
                        robotId, alert.getAlertId(), operation.requestId());
            } catch (ApiException e) {
                log.debug("Alert location fallback deferred robotId={} alertId={} reason={}",
                        robotId, alert.getAlertId(), e.code());
            }
            return;
        }
    }

    private boolean resolveFromTelemetry(Alert alert) {
        var at = alert.getObservationTimestamp();
        var pose = poses.nearest(alert.getRobotId(), at).orElse(null);
        if (pose == null) return false;
        var location = zones.resolve(alert.getHouse().getHouseId(), alert.getRobotId(), at, pose);
        if ("UNKNOWN".equals(location.locationStatus()) && !"POSE_OUTSIDE_ZONE".equals(location.locationSource())) return false;
        update(alert, location);
        return true;
    }

    private boolean awaitingZone(Alert alert) {
        return poses.nearest(alert.getRobotId(), alert.getObservationTimestamp())
                .filter(pose -> pose.localizationReady() && pose.mapId() == null && pose.zone() == null).isPresent();
    }

    private void update(Alert alert, LocationResolution location) {
        if (location == null) {
            alert.setLocationStatus("UNKNOWN");
            alert.setLocationSource("NONE");
        } else {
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
            var snapshot = AlertLocationSnapshot.from(alert);
            recipients.findByAlertAlertId(alert.getAlertId()).forEach(row -> row.setLocationSnapshot(snapshot));
        }
        realtime.alertUpdated(alert, alert.getHouse().getHouseId(), alert.getSeverity(), alert.getSeverity(), "LOCATION");
    }
}
