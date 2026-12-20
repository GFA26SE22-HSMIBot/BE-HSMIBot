package com.hsmibot.alert.engine;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.hsmibot.alert.entity.Alert;
import com.hsmibot.alert.entity.AlertLocationSnapshot;
import com.hsmibot.alert.repository.AlertRecipientRepository;
import com.hsmibot.alert.repository.AlertRepository;
import com.hsmibot.common.api.ApiException;
import com.hsmibot.mapping.entity.RobotMap;
import com.hsmibot.mapping.service.ActiveMaps;
import com.hsmibot.navigation.LocalizationService;
import com.hsmibot.robot.service.RobotTelemetryService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import com.hsmibot.realtime.HouseRealtimePublisher;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

/** Updates already delivered alerts with capture-time telemetry or a stationary scan match. */
@Service
public class AlertLocationCoordinator {
    private static final Duration SCAN_WINDOW = Duration.ofSeconds(20);
    private static final Logger log = LoggerFactory.getLogger(AlertLocationCoordinator.class);

    private record ScanRequest(String id, Long houseId, Long mapId, String mapKey, String mapHash,
                               Long missionId, boolean preparing, Instant eventAt, Instant sentAt) {}

    private final Map<Long, ScanRequest> scans = new HashMap<>();
    private final Cache<Long, Boolean> scanAttempts = Caffeine.newBuilder()
            .maximumSize(4096).expireAfterWrite(SCAN_WINDOW).build();
    private final AlertRepository alerts;
    private final AlertRecipientRepository recipients;
    private final ZoneResolverService zones;
    private final AlertLocationResolver resolver;
    private final HouseRealtimePublisher realtime;
    private final Clock clock;
    private final AlertEngineSettings settings;
    private final LocalizationService operations;
    private final RobotTelemetryService telemetry;
    private final ActiveMaps maps;

    public AlertLocationCoordinator(AlertRepository alerts, AlertRecipientRepository recipients,
                                    ZoneResolverService zones, AlertLocationResolver resolver,
                                    HouseRealtimePublisher realtime, Clock clock, AlertEngineSettings settings,
                                    LocalizationService operations, RobotTelemetryService telemetry, ActiveMaps maps) {
        this.alerts = alerts;
        this.recipients = recipients;
        this.zones = zones;
        this.resolver = resolver;
        this.realtime = realtime;
        this.clock = clock;
        this.settings = settings;
        this.operations = operations;
        this.telemetry = telemetry;
        this.maps = maps;
    }

    @Scheduled(fixedDelay = 1000)
    @Transactional
    public void enrichPendingAlerts() {
        var pending = alerts.findByLocationStatusOrderByObservationTimestampAscAlertIdAsc("PENDING", PageRequest.of(0, 256));
        var now = clock.instant();
        for (Alert alert : pending) {
            if (!"PENDING".equals(alert.getLocationStatus())) continue;
            Instant at = alert.getObservationTimestamp();
            Long houseId = alert.getHouse().getHouseId();
            if (at == null || at.isBefore(now.minus(resolver.retention(alert.getLocationSource())))
                    || at.isAfter(now.plus(settings.getMaxPoseInterpolationGap()))) {
                expire(alert);
                continue;
            }
            var location = resolver.retry(alert, houseId, at);
            if (!"UNKNOWN".equals(location.locationStatus())) {
                update(alert, houseId, location);
            }
        }
        var candidates = pending.stream()
                .filter(alert -> "PENDING".equals(alert.getLocationStatus()) && alert.getRobotId() != null
                        && AlertLocationResolver.usesRobotOperation(alert))
                .collect(Collectors.groupingBy(Alert::getRobotId));
        scans.keySet().retainAll(candidates.keySet());
        candidates.forEach((robotId, robotAlerts) -> enrichFromScan(robotId, robotAlerts, now));
    }

    private void enrichFromScan(Long robotId, List<Alert> pending, Instant now) {
        var request = scans.get(robotId);
        if (request != null) {
            var outcome = operations.find(request.id()).orElse(null);
            if (outcome != null && "SENT".equals(outcome.status())) return;
            scans.remove(robotId);
            var activeMap = maps.find(request.houseId()).orElse(null);
            var data = operations.alertLocationResult(request.id()).orElse(null);
            Instant observed = outcome == null ? null : outcome.observedAt();
            if (data != null && outcome != null && "ACCEPTED".equals(outcome.status())
                    && observed != null && !observed.isBefore(request.sentAt().minusSeconds(1))
                    && !observed.isAfter(request.sentAt().plusSeconds(10))
                    && sameMap(request, activeMap)
                    && request.mapKey().equals(data.path("mapKey").asText())
                    && request.mapHash().equals(data.path("mapSha256").asText())) {
                Instant localizedAt = Instant.parse(data.path("localizedAt").asText());
                String source = data.path("source").asText();
                boolean verifiedSource = "SCAN_MATCHING".equals(source) || request.preparing() && "AMCL".equals(source);
                if (verifiedSource && !localizedAt.isBefore(request.eventAt()) && !localizedAt.isAfter(observed)) {
                    var location = zones.resolveOnMap(activeMap, request.houseId(), robotId,
                            data.path("x").asDouble(), data.path("y").asDouble(), data.path("yaw").asDouble(),
                            localizedAt, source);
                    for (Alert alert : pending) {
                        if (covered(alert, request, localizedAt)
                                && Objects.equals(request.missionId(), resolver.captureMissionId(alert))
                                && (request.missionId() == null || resolver.matchesCaptureMap(alert, activeMap))
                                && !"UNKNOWN".equals(location.locationStatus())) {
                            update(alert, request.houseId(), location);
                        }
                    }
                }
            }
        }

        if (!telemetry.recentlyOnline(robotId)) return;
        Long preparingMission = telemetry.localizingMissionId(robotId);
        for (Alert alert : pending) {
            if (!"PENDING".equals(alert.getLocationStatus()) || scanAttempts.getIfPresent(alert.getAlertId()) != null) continue;
            Instant at = alert.getObservationTimestamp();
            if (at.isBefore(now.minus(SCAN_WINDOW)) || at.isAfter(now)) continue;
            Long missionId = resolver.captureMissionId(alert);
            if (missionId == null && AlertLocationResolver.MISSION_ZONE_PENDING.equals(alert.getLocationSource())) continue;
            boolean preparing = preparingMission != null && preparingMission > 0;
            if (preparing ? !preparingMission.equals(missionId) : missionId != null) continue;
            // Allow the normal telemetry interval to arrive before requesting an independent scan.
            if (!preparing && at.plus(settings.getMaxPoseInterpolationGap()).isAfter(now)) continue;
            Long houseId = alert.getHouse().getHouseId();
            var map = maps.find(houseId).orElse(null);
            if (map == null || !"READY".equals(map.getStatus()) || map.getRobotMapKey() == null
                    || map.getImageSha256() == null || (missionId != null && !resolver.matchesCaptureMap(alert, map))) continue;
            try {
                var operation = preparing ? operations.locateAlertDuringPreparation(houseId, robotId, at)
                        : operations.locateAlert(houseId, robotId, at);
                scans.put(robotId, new ScanRequest(operation.requestId(), houseId, map.getMapId(),
                        map.getRobotMapKey(), map.getImageSha256(), missionId, preparing, at, operation.sentAt()));
                scanAttempts.put(alert.getAlertId(), true);
            } catch (ApiException e) {
                log.debug("Alert location deferred robotId={} alertId={} reason={}", robotId,
                        alert.getAlertId(), e.code());
            }
            return;
        }
    }

    private static boolean sameMap(ScanRequest request, RobotMap map) {
        return map != null && "READY".equals(map.getStatus()) && request.mapId().equals(map.getMapId())
                && Objects.equals(request.mapKey(), map.getRobotMapKey())
                && Objects.equals(request.mapHash(), map.getImageSha256());
    }

    private static boolean covered(Alert alert, ScanRequest request, Instant through) {
        Instant at = alert.getObservationTimestamp();
        return request.houseId().equals(alert.getHouse().getHouseId()) && at != null
                && !at.isBefore(request.eventAt()) && !at.isAfter(through);
    }

    private void expire(Alert alert) {
        alert.setLocationStatus("UNKNOWN");
        alert.setLocationSource("NONE");
        realtime.alertUpdated(alert, alert.getHouse().getHouseId(), alert.getSeverity(), alert.getSeverity(), "LOCATION");
    }

    private void update(Alert alert, Long houseId, LocationResolution location) {
        if (!"PENDING".equals(alert.getLocationStatus())) return;
        AlertLocationResolver.apply(alert, location);
        alert.setLocationResolvedAt(clock.instant());
        String unknownPrefix = AlertEngineService.zonePrefix("UNKNOWN", null);
        String message = alert.getMessage() == null ? "" : alert.getMessage();
        if (message.startsWith(unknownPrefix)) alert.setMessage(message.substring(unknownPrefix.length()));
        if (location.zone() != null && location.zoneNameSnapshot() != null) {
            alert.setMessage(AlertEngineService.zonePrefix(location.locationStatus(), location.zoneNameSnapshot())
                    + (alert.getMessage() == null ? "" : alert.getMessage()));
        }
        var snapshot = AlertLocationSnapshot.from(alert);
        recipients.findByAlertAlertId(alert.getAlertId()).forEach(row -> row.setLocationSnapshot(snapshot));
        realtime.alertUpdated(alert, houseId, alert.getSeverity(), alert.getSeverity(), "LOCATION");
    }
}
