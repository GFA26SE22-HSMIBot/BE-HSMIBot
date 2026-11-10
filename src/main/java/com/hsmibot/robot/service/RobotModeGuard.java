package com.hsmibot.robot.service;

import org.springframework.stereotype.Component;
import static com.hsmibot.house.service.HouseAccess.error;

/**
 * Admission hint from the latest live telemetry {@code mode}. An older Robot without the key, a null
 * sample or stale telemetry is treated as NAVIGATION; the Robot still refuses anything out of mode.
 */
@Component
public class RobotModeGuard {
    private final RobotTelemetryService telemetry;
    public RobotModeGuard(RobotTelemetryService telemetry) { this.telemetry = telemetry; }

    public RobotTelemetryService.Mode current(Long robotId) { return telemetry.liveMode(robotId); }

    /** Navigation work (Mission, Direct Goal, Initial Pose) needs the NAVIGATION launch and no switch in progress. */
    public void requireNavigation(Long robotId) {
        var m = current(robotId);
        if (m != null && ("MAPPING".equals(m.mode()) || "SWITCHING".equals(m.state())))
            throw error(409, "ROBOT_MODE_MAPPING", "Robot đang ở chế độ Mapping hoặc đang chuyển chế độ.");
    }

    /** STOP_MAPPING / SAVE_MAP: rejected only when live telemetry proves the Robot is not mapping. */
    public void requireMapping(Long robotId) {
        var m = current(robotId);
        if (m != null && "SWITCHING".equals(m.state()))
            throw error(409, "ROBOT_MODE_MAPPING", "Robot đang chuyển chế độ.");
        if (m != null && m.mode() != null && !"MAPPING".equals(m.mode()))
            throw error(409, "ROBOT_MODE_NAVIGATION", "Robot đang ở chế độ Navigation.");
    }
}
