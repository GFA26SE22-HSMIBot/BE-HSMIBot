package com.hsmibot.alert.api;

import com.hsmibot.alert.entity.Alert;
import com.hsmibot.mission.entity.MissionEvent;
import com.hsmibot.robot.entity.Robot;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDateTime;

@Schema(description = "Event và robot nguồn của cảnh báo.")
public record AlertEventResponse(
        @Schema(example = "501") Long missionEventId,
        @Schema(example = "INTRUSION") String eventType,
        @Schema(example = "2026-10-17T10:15:30Z") LocalDateTime occurredAt,
        @Schema(example = "41") Long robotId,
        @Schema(example = "Patrol-01") String robotName) {
    public static AlertEventResponse from(Alert alert) {
        MissionEvent event = alert.getMissionEvent();
        if (event == null) return null;
        Robot robot = event.getMission() == null ? null : event.getMission().getRobot();
        return new AlertEventResponse(event.getMissionEventId(), event.getEventType(), event.getOccurredAt(),
                robot == null ? null : robot.getRobotId(), robot == null ? null : robot.getRobotName());
    }
}
