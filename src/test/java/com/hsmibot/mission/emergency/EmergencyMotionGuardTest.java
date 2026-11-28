package com.hsmibot.mission.emergency;

import com.hsmibot.alert.entity.Alert;
import com.hsmibot.alert.entity.AlertSeverityHistory;
import com.hsmibot.alert.repository.AlertRepository;
import com.hsmibot.alert.repository.AlertSeverityHistoryRepository;
import com.hsmibot.mission.repository.MissionRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.json.JsonMapper;
import java.util.List;
import java.util.Optional;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class EmergencyMotionGuardTest {
    @Mock AlertRepository alerts;
    @Mock AlertSeverityHistoryRepository history;
    @Mock MissionRepository missions;
    private EmergencyMotionGuard guard;

    @BeforeEach
    void setUp() {
        guard = new EmergencyMotionGuard(alerts, history, missions, JsonMapper.builder().build());
    }

    @Test
    void motionLockedWhenOpenFireWithoutMission() {
        when(missions.existsByRobotRobotIdAndStatusIn(eq(5L), any())).thenReturn(false);
        Alert open = new Alert();
        open.setAlertId(99L);
        when(alerts.findOpenFireEmergencyByRobotId(5L)).thenReturn(List.of(open));
        assertThat(guard.motionLocked(5L)).isTrue();
        assertThat(guard.hasOpenFireForRobot(5L)).isTrue();
    }

    @Test
    void motionUnlockedWhenNoMissionAndNoOpenFire() {
        when(missions.existsByRobotRobotIdAndStatusIn(eq(5L), any())).thenReturn(false);
        when(alerts.findOpenFireEmergencyByRobotId(5L)).thenReturn(List.of());
        assertThat(guard.motionLocked(5L)).isFalse();
    }

    @Test
    void recordNoMissionSessionPersistsSeverityHistoryAndIsIdempotent() {
        Alert alert = new Alert();
        alert.setAlertId(7L);
        alert.setSeverity("HIGH");
        when(alerts.findById(7L)).thenReturn(Optional.of(alert));
        when(history.findByAlertAlertIdOrderByChangedAtAsc(7L)).thenReturn(List.of());
        when(history.save(any())).thenAnswer(inv -> inv.getArgument(0));

        String first = guard.recordNoMissionSession(7L, 5L, 1L);
        assertThat(first).isNotBlank();

        ArgumentCaptor<AlertSeverityHistory> cap = ArgumentCaptor.forClass(AlertSeverityHistory.class);
        verify(history).save(cap.capture());
        assertThat(cap.getValue().getSourceType()).isEqualTo(EmergencyMotionGuard.SOURCE_EMERGENCY_SESSION);
        assertThat(cap.getValue().getObservationKey()).isEqualTo(first);
        assertThat(cap.getValue().getReason()).contains("\"noMission\":true");

        AlertSeverityHistory existing = new AlertSeverityHistory();
        existing.setSourceType(EmergencyMotionGuard.SOURCE_EMERGENCY_SESSION);
        existing.setObservationKey(first);
        when(history.findByAlertAlertIdOrderByChangedAtAsc(7L)).thenReturn(List.of(existing));
        assertThat(guard.recordNoMissionSession(7L, 5L, 1L)).isEqualTo(first);
        verify(history, times(1)).save(any());
    }
}
