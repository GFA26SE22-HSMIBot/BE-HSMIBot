package com.hsmibot.alert.engine;

import com.hsmibot.alert.entity.Alert;
import com.hsmibot.alert.entity.AlertRecipient;
import com.hsmibot.alert.repository.AlertRecipientRepository;
import com.hsmibot.alert.repository.AlertRepository;
import com.hsmibot.house.entity.House;
import com.hsmibot.mapping.entity.Zone;
import com.hsmibot.mapping.entity.RobotMap;
import com.hsmibot.mapping.service.ActiveMaps;
import com.hsmibot.navigation.LocalizationService;
import com.hsmibot.navigation.NavigationDtos.LocalizationRequestView;
import com.hsmibot.robot.service.RobotTelemetryService;
import tools.jackson.databind.json.JsonMapper;
import com.hsmibot.realtime.HouseRealtimePublisher;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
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
    private final AlertLocationResolver resolver = mock(AlertLocationResolver.class);
    private final LocalizationService operations = mock(LocalizationService.class);
    private final RobotTelemetryService telemetry = mock(RobotTelemetryService.class);
    private final ActiveMaps maps = mock(ActiveMaps.class);
    private final HouseRealtimePublisher realtime = mock(HouseRealtimePublisher.class);
    private final AlertLocationCoordinator service = new AlertLocationCoordinator(alerts, recipients, zones, resolver,
            realtime, Clock.fixed(NOW, ZoneOffset.UTC),
            new AlertEngineSettings(true, null, null, null, null, 2.0, 256, null),
            operations, telemetry, maps);

    @Test
    void enrichesExistingAlertAndRecipientWhenCapturePoseBecomesAvailable() {
        var alert = alert(NOW.minusSeconds(16));
        var recipient = new AlertRecipient();
        when(recipients.findByAlertAlertId(1L)).thenReturn(List.of(recipient));

        when(resolver.retention(null)).thenReturn(java.time.Duration.ofSeconds(60));
        when(resolver.retry(alert, 10L, alert.getObservationTimestamp()))
                .thenReturn(LocationResolution.unknown(null));
        service.enrichPendingAlerts();
        assertThat(alert.getLocationStatus()).isEqualTo("PENDING");
        verifyNoInteractions(realtime);

        Instant at = alert.getObservationTimestamp();
        var pose = new PoseHistoryService.PoseSample(at.minusMillis(500), 20L, "home", 1, 2, 0, true);
        var zone = new Zone();
        zone.setZoneId(29L);
        zone.setZoneName("Kitchen");
        when(resolver.retry(alert, 10L, at))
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
        when(resolver.retention(null)).thenReturn(java.time.Duration.ofSeconds(60));
        service.enrichPendingAlerts();
        assertThat(alert.getLocationStatus()).isEqualTo("UNKNOWN");
        verifyNoInteractions(operations, recipients);
    }

    @Test
    void idleAlertWithoutCaptureTelemetryCanUseASharedStationaryScan() {
        var alert = alert(NOW.minusSeconds(16));
        alert.setLocationSource(AlertLocationResolver.IDLE_SCAN_PENDING);
        var second = alert(NOW.minusSeconds(2));
        second.setAlertId(2L);
        second.setLocationSource(AlertLocationResolver.IDLE_SCAN_PENDING);
        when(resolver.retention(AlertLocationResolver.IDLE_SCAN_PENDING)).thenReturn(Duration.ofSeconds(60));
        when(resolver.captureMissionId(any(Alert.class))).thenReturn(null);
        when(resolver.retry(any(Alert.class), eq(10L), any(Instant.class)))
                .thenReturn(LocationResolution.unknown(null));
        when(alerts.findByLocationStatusOrderByObservationTimestampAscAlertIdAsc(eq("PENDING"), any()))
                .thenReturn(List.of(alert))
                .thenReturn(List.of(alert, second));
        var map = new RobotMap();
        map.setMapId(20L);
        map.setStatus("READY");
        map.setRobotMapKey("home");
        map.setImageSha256("a".repeat(64));
        when(maps.find(10L)).thenReturn(Optional.of(map));
        when(telemetry.recentlyOnline(1L)).thenReturn(true);
        when(operations.locateAlert(10L, 1L, alert.getObservationTimestamp())).thenReturn(
                new LocalizationRequestView("scan", "AUTO_LOCALIZE", "SENT", null, NOW, null));

        service.enrichPendingAlerts();
        assertThat(alert.getLocationStatus()).isEqualTo("PENDING");

        var zone = new Zone();
        zone.setZoneName("Kitchen");
        zone.setZoneId(29L);
        var data = JsonMapper.builder().build().createObjectNode()
                .put("mapKey", "home").put("mapSha256", map.getImageSha256()).put("source", "SCAN_MATCHING")
                .put("localizedAt", NOW.toString()).put("x", 1).put("y", -1).put("yaw", 0);
        when(operations.find("scan")).thenReturn(Optional.of(new LocalizationRequestView(
                "scan", "AUTO_LOCALIZE", "ACCEPTED", "ALERT_LOCATION_RESOLVED", NOW, NOW)));
        when(operations.alertLocationResult("scan")).thenReturn(Optional.of(data));
        when(zones.resolveOnMap(map, 10L, 1L, 1, -1, 0, NOW, "SCAN_MATCHING")).thenReturn(
                new LocationResolution(20L, "1", zone, "Kitchen", null, null, null, NOW,
                        "RESOLVED", "SCAN_MATCHING", null));

        service.enrichPendingAlerts();

        assertThat(alert.getLocationSource()).isEqualTo("SCAN_MATCHING");
        assertThat(alert.getZoneNameSnapshot()).isEqualTo("Kitchen");
        assertThat(second.getZoneNameSnapshot()).isEqualTo("Kitchen");
        verify(operations).locateAlert(anyLong(), anyLong(), any());
        verify(realtime).alertUpdated(alert, 10L, "CRITICAL", "CRITICAL", "LOCATION");
    }

    @Test
    void scanWindowDoesNotExpireAnAlertThatCanStillFindCaptureTelemetry() {
        var alert = alert(NOW.minusSeconds(21));
        alert.setLocationSource(AlertLocationResolver.IDLE_SCAN_PENDING);
        when(resolver.retention(AlertLocationResolver.IDLE_SCAN_PENDING)).thenReturn(Duration.ofSeconds(60));
        when(resolver.retry(alert, 10L, alert.getObservationTimestamp())).thenReturn(LocationResolution.unknown(null));
        when(telemetry.recentlyOnline(1L)).thenReturn(true);
        service.enrichPendingAlerts();
        assertThat(alert.getLocationStatus()).isEqualTo("PENDING");
        verifyNoInteractions(operations);
    }

    @Test
    void stationaryPreparationResultCanResolveAlertsOnlyInThatMission() {
        var alert = alert(NOW.minusSeconds(4));
        alert.setLocationSource(AlertLocationResolver.MISSION_ZONE_PENDING);
        var other = alert(NOW.minusSeconds(3));
        other.setAlertId(2L);
        other.setLocationSource(AlertLocationResolver.MISSION_ZONE_PENDING);
        when(alerts.findByLocationStatusOrderByObservationTimestampAscAlertIdAsc(eq("PENDING"), any()))
                .thenReturn(List.of(alert, other));
        when(resolver.retention(AlertLocationResolver.MISSION_ZONE_PENDING)).thenReturn(Duration.ofSeconds(120));
        when(resolver.retry(any(Alert.class), eq(10L), any(Instant.class))).thenReturn(LocationResolution.unknown(null));
        when(resolver.captureMissionId(alert)).thenReturn(217L);
        when(resolver.captureMissionId(other)).thenReturn(218L);
        when(telemetry.localizingMissionId(1L)).thenReturn(217L);
        when(telemetry.recentlyOnline(1L)).thenReturn(true);

        var map = new RobotMap();
        map.setMapId(20L);
        map.setStatus("READY");
        map.setRobotMapKey("home");
        map.setImageSha256("a".repeat(64));
        when(maps.find(10L)).thenReturn(Optional.of(map));
        when(resolver.matchesCaptureMap(alert, map)).thenReturn(true);
        when(operations.locateAlertDuringPreparation(10L, 1L, alert.getObservationTimestamp())).thenReturn(
                new LocalizationRequestView("scan", "AUTO_LOCALIZE", "SENT", null, NOW, null));
        service.enrichPendingAlerts();

        var details = JsonMapper.builder().build().createObjectNode()
                .put("mapKey", "home").put("mapSha256", map.getImageSha256()).put("source", "AMCL")
                .put("localizedAt", NOW.toString()).put("x", 1).put("y", -1).put("yaw", 0);
        when(operations.find("scan")).thenReturn(Optional.of(new LocalizationRequestView(
                "scan", "AUTO_LOCALIZE", "ACCEPTED", "ALERT_LOCATION_RESOLVED", NOW, NOW)));
        when(operations.alertLocationResult("scan")).thenReturn(Optional.of(details));
        var zone = new Zone();
        zone.setZoneId(29L);
        zone.setZoneName("Kitchen");
        when(zones.resolveOnMap(map, 10L, 1L, 1, -1, 0, NOW, "AMCL")).thenReturn(
                new LocationResolution(20L, "1", zone, "Kitchen", java.math.BigDecimal.ONE, null, null, NOW,
                        "RESOLVED", "AMCL", null));
        service.enrichPendingAlerts();

        assertThat(alert.getLocationStatus()).isEqualTo("RESOLVED");
        assertThat(alert.getPositionX()).isEqualByComparingTo("1");
        assertThat(other.getLocationStatus()).isEqualTo("PENDING");
        verify(operations, never()).locateAlert(anyLong(), anyLong(), any());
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
