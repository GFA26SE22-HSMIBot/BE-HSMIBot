package com.hsmibot.alert.engine;

import com.hsmibot.alert.entity.Alert;
import com.hsmibot.alert.entity.AlertLocationSnapshot;
import com.hsmibot.alert.repository.AlertRecipientRepository;
import com.hsmibot.alert.repository.AlertRepository;
import com.hsmibot.realtime.HouseRealtimePublisher;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;

/** Enriches committed alerts with telemetry captured at the original observation time. */
@Service
public class AlertLocationCoordinator {
    private final AlertRepository alerts;
    private final AlertRecipientRepository recipients;
    private final ZoneResolverService zones;
    private final PoseHistoryService poses;
    private final HouseRealtimePublisher realtime;
    private final Clock clock;
    private final AlertEngineSettings settings;

    public AlertLocationCoordinator(AlertRepository alerts, AlertRecipientRepository recipients,
                                    ZoneResolverService zones, PoseHistoryService poses,
                                    HouseRealtimePublisher realtime, Clock clock, AlertEngineSettings settings) {
        this.alerts = alerts;
        this.recipients = recipients;
        this.zones = zones;
        this.poses = poses;
        this.realtime = realtime;
        this.clock = clock;
        this.settings = settings;
    }

    @Scheduled(fixedDelay = 1000)
    @Transactional
    public void enrichPendingAlerts() {
        var pending = alerts.findByLocationStatusOrderByObservationTimestampAscAlertIdAsc("PENDING", PageRequest.of(0, 256));
        var now = clock.instant();
        var oldest = now.minus(settings.getPoseHistoryRetention());
        var newest = now.plus(settings.getMaxPoseInterpolationGap());
        for (Alert alert : pending) {
            var at = alert.getObservationTimestamp();
            var houseId = alert.getHouse().getHouseId();
            if (at == null || at.isBefore(oldest) || at.isAfter(newest)) {
                alert.setLocationStatus("UNKNOWN");
                realtime.alertUpdated(alert, houseId, alert.getSeverity(), alert.getSeverity(), "LOCATION");
                continue;
            }
            var pose = poses.nearest(alert.getRobotId(), at).orElse(null);
            if (pose == null) continue;
            zones.warm(houseId);
            var location = zones.resolve(houseId, alert.getRobotId(), at, pose);
            if ("RESOLVED".equals(location.locationStatus()) || "POSE_OUTSIDE_ZONE".equals(location.locationSource())) {
                update(alert, houseId, location);
            }
        }
    }

    private void update(Alert alert, Long houseId, LocationResolution location) {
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

        if ("RESOLVED".equals(location.locationStatus())) {
            String unknownPrefix = AlertEngineService.zonePrefix("UNKNOWN", null);
            String message = alert.getMessage() == null ? "" : alert.getMessage();
            if (message.startsWith(unknownPrefix)) message = message.substring(unknownPrefix.length());
            alert.setMessage(AlertEngineService.zonePrefix(location.locationStatus(), location.zoneNameSnapshot()) + message);
            var snapshot = AlertLocationSnapshot.from(alert);
            recipients.findByAlertAlertId(alert.getAlertId()).forEach(row -> row.setLocationSnapshot(snapshot));
        }
        realtime.alertUpdated(alert, houseId, alert.getSeverity(), alert.getSeverity(), "LOCATION");
    }
}
