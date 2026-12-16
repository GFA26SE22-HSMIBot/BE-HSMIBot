package com.hsmibot.alert.engine;

import com.hsmibot.alert.entity.Alert;
import com.hsmibot.alert.repository.AlertRecipientRepository;
import com.hsmibot.alert.repository.AlertRepository;
import com.hsmibot.house.entity.House;
import com.hsmibot.mapping.entity.RobotMap;
import com.hsmibot.mapping.service.ActiveMaps;
import com.hsmibot.mission.repository.MissionRepository;
import com.hsmibot.navigation.LocalizationService;
import com.hsmibot.navigation.NavigationDtos.LocalizationRequestView;
import com.hsmibot.realtime.HouseRealtimePublisher;
import com.hsmibot.robot.service.RobotTelemetryService;
import com.hsmibot.workflow.mqtt.MqttSettings;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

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
    private final RobotTelemetryService telemetry = mock(RobotTelemetryService.class);
    private final MissionRepository missions = mock(MissionRepository.class);
    private final LocalizationService operations = mock(LocalizationService.class);
    private final ActiveMaps maps = mock(ActiveMaps.class);
    private final ZoneResolverService zones = mock(ZoneResolverService.class);
    private final PoseHistoryService poses = mock(PoseHistoryService.class);
    private final HouseRealtimePublisher realtime = mock(HouseRealtimePublisher.class);

    @Test
    void pendingAlertsShareAnOperationAndOnlyEventsCoveredByTheResultAreUpdated() {
        var older = alert(1L, NOW.minusSeconds(1));
        var during = alert(2L, NOW.plusMillis(100));
        var later = alert(3L, NOW.plusSeconds(3));
        var map = setup(older);
        var service = service();
        when(operations.locateAlert(10L, 1L, older.getObservationTimestamp())).thenReturn(
                new LocalizationRequestView("request", "AUTO_LOCALIZE", "SENT", null, NOW, null));
        service.enrichPendingAlerts();
        assertThat(older.getLocationStatus()).isEqualTo("PENDING");

        Instant observedAt = NOW.plusSeconds(1);
        Instant localizedAt = NOW.plusMillis(200);
        var result = JsonMapper.builder().build().createObjectNode().put("mapKey", "home")
                .put("mapSha256", map.getImageSha256()).put("x", 1).put("y", 2).put("yaw", 0)
                .put("source", "SCAN_MATCHING").put("localizedAt", localizedAt.toString());
        when(operations.find("request")).thenReturn(Optional.of(new LocalizationRequestView(
                "request", "AUTO_LOCALIZE", "ACCEPTED", "ALERT_LOCATION_RESOLVED", NOW, observedAt)));
        when(operations.alertLocationResult("request")).thenReturn(Optional.of(result));
        when(zones.resolveOnMap(map, 10L, 1L, 1, 2, 0, localizedAt, "SCAN_MATCHING"))
                .thenReturn(new LocationResolution(20L, "1", null, "Bếp", null, null, null, localizedAt, "RESOLVED", "SCAN_MATCHING", null));
        when(alerts.findByLocationStatusOrderByObservationTimestampAscAlertIdAsc(eq("PENDING"), any()))
                .thenReturn(List.of(older, during, later));
        service.enrichPendingAlerts();

        assertThat(List.of(older, during)).allSatisfy(alert -> {
            assertThat(alert.getLocationStatus()).isEqualTo("RESOLVED");
            assertThat(alert.getZoneNameSnapshot()).isEqualTo("Bếp");
            verify(realtime).alertUpdated(eq(alert), eq(10L), any(), any(), eq("LOCATION"));
        });
        assertThat(later.getLocationStatus()).isEqualTo("PENDING");
        verify(operations).locateAlert(anyLong(), anyLong(), any());
    }

    @Test
    void executingMissionCanUseLateTelemetryWithoutPublishingAnOperation() {
        var alert = alert(1L, NOW.minusSeconds(1));
        setup(alert);
        when(missions.existsByRobotRobotIdAndStatusIn(eq(1L), any())).thenReturn(true);
        var service = service();
        service.enrichPendingAlerts();
        assertThat(alert.getLocationStatus()).isEqualTo("PENDING");

        Instant at = alert.getObservationTimestamp();
        var pose = new PoseHistoryService.PoseSample(at, 20L, "home", 1, 2, 0, true);
        when(poses.nearest(1L, at)).thenReturn(Optional.of(pose));
        when(zones.resolve(10L, 1L, at, pose))
                .thenReturn(new LocationResolution(20L, "1", null, "Bếp", null, null, null, at, "RESOLVED", "POSE_ZONE", null));
        service.enrichPendingAlerts();
        assertThat(alert.getLocationStatus()).isEqualTo("RESOLVED");
        assertThat(alert.getLocationSource()).isEqualTo("POSE_ZONE");
        verifyNoInteractions(operations);
    }

    @Test
    void missingPoseExpiresWhileRobotIsBusy() {
        var alert = alert(1L, NOW.minusSeconds(7));
        setup(alert);
        when(missions.existsByRobotRobotIdAndStatusIn(eq(1L), any())).thenReturn(true);
        service().enrichPendingAlerts();
        assertThat(alert.getLocationStatus()).isEqualTo("UNKNOWN");
        verifyNoInteractions(operations);
    }

    @Test
    void telemetryCanResolveAnAlertWhileFallbackIsStillInFlight() {
        Instant at = NOW.minusSeconds(1);
        var alert = alert(1L, at);
        setup(alert);
        var sent = new LocalizationRequestView("request", "AUTO_LOCALIZE", "SENT", null, NOW, null);
        when(operations.locateAlert(10L, 1L, at)).thenReturn(sent);
        when(operations.find("request")).thenReturn(Optional.of(sent));
        var service = service();
        service.enrichPendingAlerts();

        var pose = new PoseHistoryService.PoseSample(at, 20L, "home", 1, 2, 0, true);
        when(poses.nearest(1L, at)).thenReturn(Optional.of(pose));
        when(zones.resolve(10L, 1L, at, pose))
                .thenReturn(new LocationResolution(20L, "1", null, "Bếp", null, null, null, at, "RESOLVED", "POSE_ZONE", null));

        service.enrichPendingAlerts();

        assertThat(alert.getLocationSource()).isEqualTo("POSE_ZONE");
        verify(operations).locateAlert(anyLong(), anyLong(), any());
        verify(operations, never()).alertLocationResult(anyString());
    }

    @Test
    void anAlertCanReuseThePreparingMissionPoseAfterTheMissionStarts() {
        var alert = alert(1L, NOW.minusSeconds(1));
        var map = setup(alert);
        var coordinator = service();
        when(telemetry.localizingMissionId(1L)).thenReturn(5L);
        when(missions.existsByRobotRobotIdAndStatusIn(eq(1L), any())).thenReturn(true);
        when(operations.locateAlertDuringPreparation(10L, 1L, alert.getObservationTimestamp())).thenReturn(
                new LocalizationRequestView("request", "AUTO_LOCALIZE", "SENT", null, NOW, null));
        coordinator.enrichPendingAlerts();
        assertThat(alert.getLocationStatus()).isEqualTo("PENDING");

        when(telemetry.localizingMissionId(1L)).thenReturn(null);
        var result = JsonMapper.builder().build().createObjectNode().put("mapKey", "home")
                .put("mapSha256", map.getImageSha256()).put("x", 1).put("y", 2).put("yaw", 0)
                .put("source", "AMCL").put("localizedAt", NOW.toString());
        when(operations.find("request")).thenReturn(Optional.of(new LocalizationRequestView(
                "request", "AUTO_LOCALIZE", "ACCEPTED", "ALERT_LOCATION_RESOLVED", NOW, NOW.plusSeconds(1))));
        when(operations.alertLocationResult("request")).thenReturn(Optional.of(result));
        when(zones.resolveOnMap(map, 10L, 1L, 1, 2, 0, NOW, "AMCL"))
                .thenReturn(new LocationResolution(20L, "1", null, "Kitchen", null, null, null, NOW, "RESOLVED", "AMCL", null));
        coordinator.enrichPendingAlerts();

        assertThat(alert.getLocationStatus()).isEqualTo("RESOLVED");
        verify(operations, never()).locateAlert(anyLong(), anyLong(), any());
    }

    private AlertLocationCoordinator service() {
        var mqtt = new MqttSettings();
        mqtt.setEnabled(true);
        return new AlertLocationCoordinator(alerts, mock(AlertRecipientRepository.class), telemetry, missions,
                operations, maps, zones, poses, realtime, Clock.fixed(NOW, ZoneOffset.UTC), mqtt);
    }

    private RobotMap setup(Alert alert) {
        var map = new RobotMap();
        map.setMapId(20L);
        map.setStatus("READY");
        map.setRobotMapKey("home");
        map.setImageSha256("a".repeat(64));
        when(maps.find(10L)).thenReturn(Optional.of(map));
        when(maps.imageSha256(map)).thenReturn(map.getImageSha256());
        when(telemetry.recentlyOnline(1L)).thenReturn(true);
        when(alerts.findByLocationStatusOrderByObservationTimestampAscAlertIdAsc(eq("PENDING"), any()))
                .thenReturn(List.of(alert));
        return map;
    }

    private static Alert alert(Long id, Instant at) {
        var alert = new Alert();
        var house = new House();
        house.setHouseId(10L);
        alert.setHouse(house);
        alert.setAlertId(id);
        alert.setRobotId(1L);
        alert.setLocationStatus("PENDING");
        alert.setObservationTimestamp(at);
        return alert;
    }
}
