package com.hsmibot.alert.engine;

import com.hsmibot.mission.entity.Mission;
import com.hsmibot.mission.repository.MissionRepository;
import com.hsmibot.workflow.mqtt.MqttSettings;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class AlertLocationResolverTest {
    private final Instant at = Instant.parse("2026-12-17T08:17:28Z");
    private final MissionRepository missions = mock(MissionRepository.class);
    private final PoseHistoryService poses = mock(PoseHistoryService.class);
    private final ZoneResolverService zones = mock(ZoneResolverService.class);
    private final CurrentZoneTracker tracker = mock(CurrentZoneTracker.class);
    private final MqttSettings mqtt = new MqttSettings();
    private final AlertLocationResolver resolver = new AlertLocationResolver(mqtt, missions, poses, zones, tracker,
            new AlertEngineSettings(true, null, null, null, null, 2.0, 256, null), Clock.fixed(at, ZoneOffset.UTC));

    AlertLocationResolverTest() {
        mqtt.setEnabled(true);
        mqtt.setRobotDatabaseId(9L);
    }

    @Test
    void idleCaptureRequiresFreshScanEvenIfTheOldPoseWasReady() {
        when(missions.atCapture(eq(9L), any(), anyList(), any())).thenReturn(List.of());
        var location = resolver.atCapture(10L, 9L, at);
        assertThat(location.locationSource()).isEqualTo(AlertLocationResolver.IDLE_SCAN_PENDING);
        verifyNoInteractions(poses, zones, tracker);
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
        verifyNoInteractions(poses, zones);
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
}
