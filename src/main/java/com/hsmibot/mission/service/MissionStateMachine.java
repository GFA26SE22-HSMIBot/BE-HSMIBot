package com.hsmibot.mission.service;

import com.hsmibot.common.api.ApiException;
import com.hsmibot.mission.entity.MissionStatus;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
public class MissionStateMachine {
    public void require(String current, MissionStatus target) {
        if (current == null) throw conflict("Mission chưa có trạng thái");
        MissionStatus from;
        try { from = MissionStatus.valueOf(current); } catch (IllegalArgumentException e) { throw conflict("Trạng thái Mission không hợp lệ"); }
        boolean ok = switch (target) {
            case RUNNING -> from == MissionStatus.QUEUED || from == MissionStatus.PAUSED;
            case PAUSED -> from == MissionStatus.RUNNING;
            case COMPLETED, FAILED -> from == MissionStatus.RUNNING;
            case CANCELLED -> from == MissionStatus.QUEUED || from == MissionStatus.RUNNING || from == MissionStatus.PAUSED;
            case QUEUED -> false;
        };
        if (!ok) throw conflict("Không thể chuyển Mission từ " + from + " sang " + target);
    }
    private ApiException conflict(String message) { return new ApiException(HttpStatus.CONFLICT, "MISSION_INVALID_TRANSITION", message); }
}
