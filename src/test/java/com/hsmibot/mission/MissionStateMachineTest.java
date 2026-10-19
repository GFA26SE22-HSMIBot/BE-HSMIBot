package com.hsmibot.mission;

import com.hsmibot.mission.entity.MissionStatus;
import com.hsmibot.mission.service.MissionStateMachine;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MissionStateMachineTest {
    private final MissionStateMachine machine = new MissionStateMachine();
    @Test void acceptsNormalLifecycle() {
        assertDoesNotThrow(() -> machine.require("QUEUED", MissionStatus.RUNNING));
        assertDoesNotThrow(() -> machine.require("RUNNING", MissionStatus.RECONCILING));
        assertDoesNotThrow(() -> machine.require("RECONCILING", MissionStatus.RUNNING));
        assertDoesNotThrow(() -> machine.require("RUNNING", MissionStatus.COMPLETED));
    }
    @Test void rejectsTerminalAndBackwardTransitions() {
        assertThrows(RuntimeException.class, () -> machine.require("COMPLETED", MissionStatus.RUNNING));
        assertThrows(RuntimeException.class, () -> machine.require("QUEUED", MissionStatus.COMPLETED));
        assertThrows(RuntimeException.class, () -> machine.require("RUNNING", MissionStatus.QUEUED));
    }
}
