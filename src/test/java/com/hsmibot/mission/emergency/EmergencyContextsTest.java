package com.hsmibot.mission.emergency;

import com.hsmibot.mission.entity.Mission;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import java.util.LinkedHashMap;
import java.util.Map;
import static org.assertj.core.api.Assertions.assertThat;

class EmergencyContextsTest {
    private final JsonMapper json = new JsonMapper();

    @Test
    void putEmergencyPreservesSiblingSteps() {
        var m = new Mission();
        m.setContextJson("{\"steps\":{\"11\":\"{\\\"ok\\\":true}\"},\"other\":\"keep\"}");
        var emergency = new LinkedHashMap<String, Object>();
        emergency.put("sessionId", "s1");
        emergency.put("phase", EmergencyContexts.PHASE_PAUSING);
        EmergencyContexts.putEmergency(json, m, emergency);
        Map<String, Object> root = EmergencyContexts.root(json, m);
        assertThat(root.get("other")).isEqualTo("keep");
        assertThat(root.get("steps")).isInstanceOf(Map.class);
        assertThat(EmergencyContexts.emergency(root).get("sessionId")).isEqualTo("s1");
        assertThat(EmergencyContexts.active(EmergencyContexts.emergency(root))).isTrue();
    }

    @Test
    void duplicateActivePhasesStayActiveUntilCleared() {
        var emergency = new LinkedHashMap<String, Object>();
        emergency.put("phase", EmergencyContexts.PHASE_PAUSED);
        assertThat(EmergencyContexts.active(emergency)).isTrue();
        emergency.put("phase", "RESOLVED");
        assertThat(EmergencyContexts.active(emergency)).isFalse();
    }
}
