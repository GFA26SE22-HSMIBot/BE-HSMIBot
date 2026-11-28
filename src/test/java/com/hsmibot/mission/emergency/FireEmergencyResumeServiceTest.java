package com.hsmibot.mission.emergency;

import com.hsmibot.alert.entity.Alert;
import com.hsmibot.alert.repository.AlertRepository;
import com.hsmibot.house.entity.House;
import com.hsmibot.mission.entity.Mission;
import com.hsmibot.mission.execution.MissionExecutionService;
import com.hsmibot.mission.repository.MissionRepository;
import com.hsmibot.navigation.LocalizationService;
import com.hsmibot.workflow.mqtt.MqttSettings;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import tools.jackson.databind.json.JsonMapper;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class FireEmergencyResumeServiceTest {
    @Mock AlertRepository alerts;
    @Mock MissionRepository missions;
    @Mock MissionExecutionService execution;
    @Mock LocalizationService operations;
    @Mock EmergencyMotionGuard guard;
    @Mock MqttSettings mqtt;

    private final JsonMapper json = new JsonMapper();
    private FireEmergencyResumeService service;

    @BeforeEach
    void setup() {
        service = new FireEmergencyResumeService(alerts, null, missions, execution, operations, guard, mqtt, json, null);
        when(mqtt.isEnabled()).thenReturn(false);
    }

    @Test
    void resumeBlockedWhenOpenFireRemainsInHouse() {
        Alert resolved = alert(1L, 10L, 5L);
        Alert open = alert(2L, 10L, 5L);
        open.setStatus("OPEN");
        when(alerts.findOpenFireEmergencyByRobotId(5L)).thenReturn(List.of(open));
        Mission m = paused(7L);
        when(missions.findFirstByRobotRobotIdAndStatusOrderByCreatedAtAscMissionIdAsc(5L, "PAUSED"))
                .thenReturn(Optional.of(m));
        when(execution.lock(7L)).thenReturn(m);
        var out = service.afterFireResolved(resolved, false);
        assertThat(out.code()).isEqualTo("RESUME_BLOCKED");
        assertThat(EmergencyContexts.emergency(EmergencyContexts.root(json, m)).get("phase"))
                .isEqualTo(EmergencyContexts.PHASE_RESUME_BLOCKED);
    }

    private static Alert alert(Long id, Long houseId, Long robotId) {
        Alert a = new Alert();
        a.setAlertId(id);
        a.setRobotId(robotId);
        a.setHasAiFire(true);
        a.setAlertType("FIRE_DETECTED");
        House h = new House();
        h.setHouseId(houseId);
        a.setHouse(h);
        return a;
    }

    private static Mission paused(Long id) {
        Mission m = new Mission();
        m.setMissionId(id);
        m.setStatus("PAUSED");
        var emergency = new LinkedHashMap<String, Object>();
        emergency.put("phase", EmergencyContexts.PHASE_PAUSED);
        emergency.put("sessionId", "s");
        emergency.put("checkpoint", Map.of("legIndex", 0, "completedStops", 0, "waypointCount", 1, "phase", "NAVIGATING"));
        var root = new LinkedHashMap<String, Object>();
        root.put("emergency", emergency);
        root.put("steps", Map.of("a", "b"));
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