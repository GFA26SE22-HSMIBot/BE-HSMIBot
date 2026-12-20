package com.hsmibot.alert.engine;

import com.hsmibot.mission.entity.Mission;
import com.hsmibot.mission.repository.MissionRepository;
import com.hsmibot.mission.route.MissionEndpointTracking;
import com.hsmibot.workflow.mqtt.MqttSettings;
import com.hsmibot.workflow.mqtt.MqttContract;
import tools.jackson.databind.json.JsonMapper;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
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
    private final CurrentZoneTracker tracker = mock(CurrentZoneTracker.class);
    private final MissionEndpointTracking endpoints = mock(MissionEndpointTracking.class);
    private final MqttSettings mqtt = new MqttSettings();
    private final AlertLocationResolver resolver = new AlertLocationResolver(mqtt, missions, poses, zones, tracker, endpoints,
            new MqttContract(JsonMapper.builder().build()),
            new AlertEngineSettings(true, null, null, null, null, 2.0, 256, null), Clock.fixed(at, ZoneOffset.UTC));

    AlertLocationResolverTest() {
        mqtt.setEnabled(true);
        mqtt.setRobotDatabaseId(9L);
    }

    @Test
    void idleCaptureWaitsForFallbackWhenCapturePoseIsMissing() {
        when(missions.atCapture(eq(9L), any(), anyList(), any())).thenReturn(List.of());
        var location = resolver.atCapture(10L, 9L, at);
        assertThat(location.locationSource()).isEqualTo(AlertLocationResolver.IDLE_SCAN_PENDING);
        verify(poses).nearest(9L, at);
        verifyNoInteractions(zones, tracker);
    }

    @Test
    void missionCaptureUsesTheRecordedZone() {
        var mission = new Mission();
        mission.setMissionId(24L);
        var startedAt = at.minusSeconds(5);
        mission.setStartedAt(LocalDateTime.ofInstant(startedAt, ZoneOffset.UTC));
        when(missions.atCapture(eq(9L), any(), anyList(), any())).thenReturn(List.of(mission));
        var expected = new LocationResolution(17L, "1", null, "Kitchen", null, null, null, at,
                "RESOLVED", "MISSION_ZONE", null);
        when(tracker.atCapture(9L, 10L, 24L, at)).thenReturn(expected);
        assertThat(resolver.atCapture(10L, 9L, at)).isSameAs(expected);
        verify(poses).nearest(9L, at, startedAt);
        verifyNoInteractions(zones);
    }

    @Test
    void missionCapturePrefersTheVerifiedCapturePointBeforeTrackedZone() {
        var mission = new Mission();
        mission.setMissionId(24L);
        var start = at.minusSeconds(5);
        mission.setStartedAt(LocalDateTime.ofInstant(start, ZoneOffset.UTC));
        when(missions.atCapture(eq(9L), any(), anyList(), any())).thenReturn(List.of(mission));
        var pose = new PoseHistoryService.PoseSample(at.minusMillis(500), 17L, "home",
                1, 2, 0, true, "a".repeat(64));
        var expected = new LocationResolution(17L, "1", null, "Kitchen", null, null, null,
                pose.at(), "RESOLVED", "POSE_ZONE", null);
        when(poses.nearest(9L, at, start)).thenReturn(Optional.of(pose));
        when(zones.resolve(10L, 9L, at, pose)).thenReturn(expected);

        assertThat(resolver.atCapture(10L, 9L, at)).isSameAs(expected);
        verifyNoInteractions(tracker);

        mission.setContextJson("{\"missionMap\":{\"key\":\"other\",\"sha256\":\"" + "b".repeat(64) + "\"}}");
        assertThat(resolver.atCapture(10L, 9L, at).locationSource()).isEqualTo(AlertLocationResolver.MISSION_ZONE_PENDING);
        verify(zones, times(1)).resolve(10L, 9L, at, pose);
    }

    @Test
    void missionZoneStaysUnknownWhenThereIsNoVerifiedHistory() {
        var mission = new Mission();
        mission.setStartedAt(LocalDateTime.ofInstant(at.minusSeconds(5), ZoneOffset.UTC));
        when(missions.atCapture(eq(9L), any(), anyList(), any())).thenReturn(List.of(mission));

        var location = resolver.atCapture(10L, 9L, at);
        assertThat(location.locationStatus()).isEqualTo("UNKNOWN");
        assertThat(location.locationSource()).isEqualTo(AlertLocationResolver.MISSION_ZONE_PENDING);
        assertThat(location.positionX()).isNull();
    }

    @Test
    void anOldEndpointDoesNotAssignAnAlertToItsZone() {
        var mission = new Mission();
        mission.setMissionId(24L);
        mission.setStartedAt(LocalDateTime.ofInstant(at.minusSeconds(180), ZoneOffset.UTC));
        when(missions.atCapture(eq(9L), any(), anyList(), any())).thenReturn(List.of(mission));
        var old = new MissionEndpointTracking.Confirmation(1, 30L, 11L, "Hallway", at.minusSeconds(130));
        when(endpoints.atCapture(mission, at)).thenReturn(Optional.of(new MissionEndpointTracking.Capture(17L, old)));

        assertThat(resolver.atCapture(10L, 9L, at).locationSource()).isEqualTo(AlertLocationResolver.MISSION_ZONE_PENDING);
        verifyNoInteractions(zones);
    }
}
