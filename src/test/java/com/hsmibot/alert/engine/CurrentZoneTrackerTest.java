package com.hsmibot.alert.engine;

import com.hsmibot.mission.execution.MissionWindowChanged;
import com.hsmibot.mission.repository.MissionRepository;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

class CurrentZoneTrackerTest {
    private final Instant now = Instant.parse("2026-12-17T10:00:30Z");
    private final Instant start = now.minusSeconds(20);
    private final MissionRepository missions = mock(MissionRepository.class);
    private final CurrentZoneTracker tracker = new CurrentZoneTracker(
            new AlertEngineSettings(true, null, null, null, null, 2, 256, null), missions);

    @Test
    void delayedAlertUsesTheZoneFromItsOwnMissionAndCaptureTime() {
        tracker.missionWindowChanged(new MissionWindowChanged(9L, 21L, start, null));
        record(start.plusSeconds(1), "Living room", "RESOLVED");
        record(start.plusSeconds(2), "Living room", "RESOLVED");
        record(start.plusSeconds(3), null, "TRANSITION");
        record(start.plusSeconds(4), "Kitchen", "RESOLVED");
        tracker.missionWindowChanged(new MissionWindowChanged(9L, 21L, start, start.plusSeconds(5)));
        tracker.missionWindowChanged(new MissionWindowChanged(9L, 22L, start.plusSeconds(6), null));
        record(start.plusSeconds(7), "Hallway", "RESOLVED");

        assertThat(tracker.atCapture(9L, 10L, 21L, start.plusMillis(1500)).zoneNameSnapshot()).isEqualTo("Living room");
        assertThat(tracker.atCapture(9L, 10L, 21L, start.plusSeconds(3)).locationStatus()).isEqualTo("TRANSITION");
        assertThat(tracker.atCapture(9L, 10L, 21L, start.plusSeconds(5)).zoneNameSnapshot()).isEqualTo("Kitchen");
        assertThat(tracker.atCapture(9L, 10L, 22L, start.plusSeconds(5))).isNull();
        assertThat(tracker.atCapture(9L, 11L, 21L, start.plusSeconds(5))).isNull();
        verifyNoInteractions(missions);
    }

    @Test
    void doesNotUseAVerifiedZoneAcrossLossOfLocalizationOrTelemetryGap() {
        tracker.missionWindowChanged(new MissionWindowChanged(9L, 21L, start, null));
        record(start.plusSeconds(1), "Kitchen", "RESOLVED");
        tracker.record(9L, null, start.plusSeconds(2), null);
        record(start.plusSeconds(5), "Kitchen", "RESOLVED");
        record(start.plusSeconds(10), "Kitchen", "RESOLVED");

        assertThat(tracker.atCapture(9L, 10L, 21L, start.plusSeconds(2)).locationStatus()).isEqualTo("UNKNOWN");
        assertThat(tracker.atCapture(9L, 10L, 21L, start.plusSeconds(8))).isNull();
        assertThat(tracker.atCapture(9L, 10L, 21L, start.plusSeconds(10)).zoneNameSnapshot()).isEqualTo("Kitchen");
    }

    private void record(Instant at, String name, String status) {
        tracker.record(9L, 10L, at, new LocationResolution(5L, "1", null, name, null, null, null,
                at, status, "MISSION_ZONE", name));
    }
}
