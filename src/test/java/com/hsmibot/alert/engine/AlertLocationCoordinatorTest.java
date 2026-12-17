package com.hsmibot.alert.engine;

import com.hsmibot.alert.entity.Alert;
import com.hsmibot.alert.entity.AlertRecipient;
import com.hsmibot.alert.repository.AlertRecipientRepository;
import com.hsmibot.alert.repository.AlertRepository;
import com.hsmibot.house.entity.House;
import com.hsmibot.mapping.entity.Zone;
import com.hsmibot.realtime.HouseRealtimePublisher;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class AlertLocationCoordinatorTest {
    private static final Instant NOW = Instant.parse("2026-12-12T10:25:32Z");
    private final AlertRepository alerts = mock(AlertRepository.class);
    private final AlertRecipientRepository recipients = mock(AlertRecipientRepository.class);
    private final ZoneResolverService zones = mock(ZoneResolverService.class);
    private final PoseHistoryService poses = mock(PoseHistoryService.class);
    private final HouseRealtimePublisher realtime = mock(HouseRealtimePublisher.class);
    private final AlertLocationCoordinator service = new AlertLocationCoordinator(alerts, recipients, zones, poses,
            realtime, Clock.fixed(NOW, ZoneOffset.UTC),
            new AlertEngineSettings(true, null, null, null, null, 2.0, 256, null));

    @Test
    void enrichesExistingAlertAndRecipientWhenCapturePoseBecomesAvailable() {
        var alert = alert(NOW.minusSeconds(16));
        var recipient = new AlertRecipient();
        when(recipients.findByAlertAlertId(1L)).thenReturn(List.of(recipient));

        service.enrichPendingAlerts();
        assertThat(alert.getLocationStatus()).isEqualTo("PENDING");
        verifyNoInteractions(realtime);

        Instant at = alert.getObservationTimestamp();
        var pose = new PoseHistoryService.PoseSample(at.minusMillis(500), 20L, "home", 1, 2, 0, true);
        var zone = new Zone();
        zone.setZoneId(29L);
        zone.setZoneName("Kitchen");
        when(poses.nearest(1L, at)).thenReturn(Optional.of(pose));
        when(zones.resolve(10L, 1L, at, pose))
                .thenReturn(new LocationResolution(20L, "1", zone, "Kitchen", null, null, null,
                        pose.at(), "RESOLVED", "POSE_ZONE", "fire:10:1:zone:29"));

        service.enrichPendingAlerts();

        assertThat(alert.getLocationStatus()).isEqualTo("RESOLVED");
        assertThat(alert.getZone()).isSameAs(zone);
        assertThat(alert.getMessage()).isEqualTo(AlertEngineService.zonePrefix("RESOLVED", "Kitchen") + "Fire");
        assertThat(recipient.getLocationSnapshot().getZoneId()).isEqualTo(29L);
        verify(realtime).alertUpdated(alert, 10L, "CRITICAL", "CRITICAL", "LOCATION");
        verifyNoMoreInteractions(realtime);
        verify(recipients, never()).save(any());
    }

    @Test
    void missingPoseExpiresWhenCaptureLeavesHistory() {
        var alert = alert(NOW.minusSeconds(61));
        service.enrichPendingAlerts();
        assertThat(alert.getLocationStatus()).isEqualTo("UNKNOWN");
        verifyNoInteractions(poses, recipients);
    }

    private Alert alert(Instant at) {
        var alert = new Alert();
        var house = new House();
        house.setHouseId(10L);
        alert.setHouse(house);
        alert.setAlertId(1L);
        alert.setRobotId(1L);
        alert.setSeverity("CRITICAL");
        alert.setMessage(AlertEngineService.zonePrefix("UNKNOWN", null) + "Fire");
        alert.setLocationStatus("PENDING");
        alert.setObservationTimestamp(at);
        when(alerts.findByLocationStatusOrderByObservationTimestampAscAlertIdAsc(eq("PENDING"), any()))
                .thenReturn(List.of(alert));
        return alert;
    }
}
