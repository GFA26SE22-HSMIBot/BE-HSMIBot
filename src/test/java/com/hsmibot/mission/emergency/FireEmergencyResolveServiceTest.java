package com.hsmibot.mission.emergency;

import com.hsmibot.alert.entity.Alert;
import com.hsmibot.alert.repository.AlertRepository;
import com.hsmibot.common.api.ApiException;
import com.hsmibot.house.entity.House;
import com.hsmibot.house.entity.HouseMember;
import com.hsmibot.house.service.HouseAccess;
import com.hsmibot.mission.entity.Mission;
import com.hsmibot.mission.execution.MissionExecutionService;
import com.hsmibot.mission.repository.MissionRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.json.JsonMapper;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class FireEmergencyResolveServiceTest {
    @Mock AlertRepository alerts;
    @Mock HouseAccess houseAccess;
    @Mock FireEmergencyResumeService resume;
    @Mock MissionRepository missions;
    @Mock MissionExecutionService execution;

    private final JsonMapper json = new JsonMapper();
    private FireEmergencyResolveService resolveService;

    @BeforeEach
    void setup() {
        resolveService = new FireEmergencyResolveService(alerts, houseAccess, resume);
        lenient().doAnswer(inv -> new HouseMember()).when(houseAccess).owner(anyLong(), anyLong());
    }

    @Test
    void resolveRequiresOwner() {
        Alert alert = fireAlert(1L, 10L, 5L);
        when(alerts.findById(1L)).thenReturn(Optional.of(alert));
        doThrow(new ApiException(org.springframework.http.HttpStatus.FORBIDDEN, "HOUSE_OWNER_REQUIRED", "x"))
                .when(houseAccess).owner(99L, 10L);
        assertThatThrownBy(() -> resolveService.resolveFire(99L, 1L)).isInstanceOf(ApiException.class);
    }

    @Test
    void duplicateResolveStillCallsResumeWithDedupFlag() {
        Alert alert = fireAlert(1L, 10L, 5L);
        alert.setStatus("RESOLVED");
        when(alerts.findById(1L)).thenReturn(Optional.of(alert));
        when(resume.afterFireResolved(alert, true))
                .thenReturn(new FireEmergencyResumeService.ResumeOutcome("RESUME_ALREADY_DISPATCHED", null, 7L));
        resolveService.resolveFire(1L, 1L);
        verify(alerts, never()).save(any());
        verify(resume).afterFireResolved(alert, true);
    }

    @Test
    void resolveMarksAlertResolved() {
        Alert resolved = fireAlert(1L, 10L, 5L);
        when(alerts.findById(1L)).thenReturn(Optional.of(resolved));
        when(resume.afterFireResolved(any(), eq(false)))
                .thenReturn(new FireEmergencyResumeService.ResumeOutcome("RESUME_DISPATCHED", null, 7L));
        var alert = resolveService.resolveFire(1L, 1L);
        assertThat(alert.getStatus()).isEqualTo("RESOLVED");
        verify(resume).afterFireResolved(any(), eq(false));
    }

    @Test
    void checkpointPreservedWhenBlocking() {
        Mission m = pausedMission(7L);
        Map<String, Object> root = EmergencyContexts.root(json, m);
        assertThat(root.get("steps")).isNotNull();
        assertThat(EmergencyContexts.emergency(root).get("checkpoint")).isNotNull();
    }

    private static Alert fireAlert(Long id, Long houseId, Long robotId) {
        Alert a = new Alert();
        a.setAlertId(id);
        a.setAlertType("FIRE_DETECTED");
        a.setHasAiFire(true);
        a.setStatus("OPEN");
        a.setRobotId(robotId);
        House h = new House();
        h.setHouseId(houseId);
        a.setHouse(h);
        return a;
    }

    private static Mission pausedMission(Long missionId) {
        Mission m = new Mission();
        m.setMissionId(missionId);
        m.setStatus("PAUSED");
        var emergency = new LinkedHashMap<String, Object>();
        emergency.put("phase", EmergencyContexts.PHASE_PAUSED);
        emergency.put("sessionId", "s1");
        emergency.put("checkpoint", Map.of("legIndex", 1, "completedStops", 1, "waypointCount", 3, "phase", "NAVIGATING"));
        var root = new LinkedHashMap<String, Object>();
        root.put("emergency", emergency);
        root.put("steps", Map.of("x", "y"));
        m.setContextJson(new JsonMapper().writeValueAsString(root));
        var robot = new com.hsmibot.robot.entity.Robot();
        robot.setRobotId(5L);
        var house = new House();
        house.setHouseId(10L);
        robot.setHouse(house);
        m.setRobot(robot);
        return m;
    }
}