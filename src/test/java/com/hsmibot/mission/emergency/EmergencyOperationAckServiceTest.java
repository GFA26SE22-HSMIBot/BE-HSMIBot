package com.hsmibot.mission.emergency;

import com.hsmibot.mission.entity.Mission;
import com.hsmibot.mission.execution.MissionExecutionService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class EmergencyOperationAckServiceTest {
    @Mock MissionExecutionService execution;
    @Mock ObjectProvider<FireEmergencyRetreatService> retreatProvider;
    @Mock FireEmergencyRetreatService retreat;
    private EmergencyOperationAckService service;
    private final JsonMapper json = JsonMapper.builder().build();

    @BeforeEach
    void setUp() {
        service = new EmergencyOperationAckService(execution, json, retreatProvider);
    }

    @Test
    void safeSelectedAckMergesContextAndPublishesRetreat() {
        Mission m = new Mission();
        m.setMissionId(9L);
        m.setContextJson("""
                {"steps":{"1":"ok"},"emergency":{"sessionId":"sess-1","phase":"PAUSED_EMERGENCY",
                "houseId":1,"robotId":5,"checkpoint":{"legIndex":2,"completedStops":2}}}
                """);
        when(execution.lock(9L)).thenReturn(m);
        when(retreatProvider.getIfAvailable()).thenReturn(retreat);

        ObjectNode ack = json.createObjectNode();
        ack.put("operation", "EMERGENCY_SELECT_SAFE");
        ack.put("status", "SAFE_SELECTED");
        ack.putObject("detail")
                .put("sessionId", "sess-1")
                .put("missionId", 9L)
                .put("status", "SAFE_SELECTED")
                .put("selectedSafeEndpointId", 42L);

        service.acceptAck(ack);

        var emergency = EmergencyContexts.emergency(EmergencyContexts.root(json, m));
        assertThat(emergency.get("phase")).isEqualTo(EmergencyContexts.PHASE_RETREATING);
        assertThat(((Number) emergency.get("selectedSafeEndpointId")).longValue()).isEqualTo(42L);
        assertThat(EmergencyContexts.root(json, m)).containsKey("steps");
        verify(retreat).publishRetreat(eq(1L), eq(5L), eq(9L), eq("sess-1"), eq(42L));
    }

    @Test
    void retreatSucceededAckSetsAtSafeWithoutClearingSiblingContext() {
        Mission m = new Mission();
        m.setMissionId(9L);
        m.setContextJson("""
                {"steps":{"1":"ok"},"emergency":{"sessionId":"sess-1","phase":"RETREATING",
                "houseId":1,"robotId":5,"checkpoint":{"legIndex":2}}}
                """);
        when(execution.lock(9L)).thenReturn(m);

        ObjectNode ack = json.createObjectNode();
        ack.put("operation", "EMERGENCY_RETREAT");
        ack.put("status", "RETREAT_SUCCEEDED");
        ack.putObject("detail")
                .put("sessionId", "sess-1")
                .put("missionId", 9L)
                .put("status", "RETREAT_SUCCEEDED")
                .put("selectedSafeEndpointId", 42L);

        service.acceptAck(ack);

        var root = EmergencyContexts.root(json, m);
        assertThat(root).containsKey("steps");
        assertThat(EmergencyContexts.emergency(root).get("phase")).isEqualTo(EmergencyContexts.PHASE_AT_SAFE);
        verifyNoInteractions(retreat);
    }
}
