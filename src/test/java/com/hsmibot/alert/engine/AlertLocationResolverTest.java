package com.hsmibot.alert.engine;

import com.hsmibot.mapping.entity.RobotMap;
import com.hsmibot.mapping.entity.Zone;
import com.hsmibot.mission.entity.Mission;
import com.hsmibot.mission.repository.MissionRepository;
import com.hsmibot.workflow.mqtt.MqttSettings;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class AlertLocationResolverTest {
    private final Instant at = Instant.parse("2026-12-17T08:17:28Z");
    private final MissionRepository missions = mock(MissionRepository.class);
    private final PoseHistoryService poses = mock(PoseHistoryService.class);
    private final ZoneResolverService zones = mock(ZoneResolverService.class);
    private final MissionAlertLocation route = mock(MissionAlertLocation.class);
    private final MqttSettings mqtt = new MqttSettings();
    private final AlertLocationResolver resolver = new AlertLocationResolver(mqtt, missions, poses, zones, route);

    AlertLocationResolverTest() {
        mqtt.setEnabled(true);
        mqtt.setRobotDatabaseId(9L);
    }

    @Test
    void idleCaptureRequiresFreshScanEvenIfTheOldPoseWasReady() {
        when(missions.atCapture(eq(9L), any(), anyList(), any())).thenReturn(List.of());
        var location = resolver.atCapture(10L, 9L, at);
        assertThat(location.locationSource()).isEqualTo(AlertLocationResolver.IDLE_SCAN_PENDING);
        verifyNoInteractions(poses, zones, route);
    }

    @Test
    void missionCaptureUsesTheRecordedPose() {
        when(missions.atCapture(eq(9L), any(), anyList(), any())).thenReturn(List.of(new Mission()));
        var pose = new PoseHistoryService.PoseSample(at.minusMillis(500), 17L, "home", 1, -1, 0, true);
        when(poses.nearest(9L, at)).thenReturn(Optional.of(pose));
        var expected = new LocationResolution(17L, "1", null, "Kitchen", null, null, null, pose.at(),
                "RESOLVED", "POSE_ZONE", null);
        when(zones.resolve(10L, 9L, at, pose)).thenReturn(expected);
        assertThat(resolver.atCapture(10L, 9L, at)).isSameAs(expected);
        verifyNoInteractions(route);
    }

    @Test
    void missionRouteRemainsAnEstimateWhenThereIsNoPose() {
        var mission = new Mission();
        when(missions.atCapture(eq(9L), any(), anyList(), any())).thenReturn(List.of(mission));
        when(zones.resolve(10L, 9L, at, null)).thenReturn(LocationResolution.unknown("unknown"));
        var map = new RobotMap();
        map.setMapId(17L);
        var zone = new Zone();
        zone.setMap(map);
        zone.setZoneName("Kitchen");
        when(route.estimate(mission, 10L, at)).thenReturn(zone);

        var location = resolver.atCapture(10L, 9L, at);
        assertThat(location.locationStatus()).isEqualTo("ESTIMATED");
        assertThat(location.locationSource()).isEqualTo("MISSION_ESTIMATE");
        assertThat(location.positionX()).isNull();
    }
}
