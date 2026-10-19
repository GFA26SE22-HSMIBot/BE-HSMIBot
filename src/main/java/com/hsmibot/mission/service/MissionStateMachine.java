package com.hsmibot.mission.service;

import com.hsmibot.common.api.ApiException;
import com.hsmibot.mission.entity.MissionStatus;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
public class MissionStateMachine {
    public void require(String current, MissionStatus target) {
        MissionStatus from;
        try { from=MissionStatus.valueOf(current); }
        catch(RuntimeException e) { throw conflict("Trạng thái Mission không hợp lệ"); }
        boolean allowed=switch(target) {
            case RUNNING -> from==MissionStatus.QUEUED || from==MissionStatus.RECONCILING;
            case CANCEL_REQUESTED -> from==MissionStatus.RUNNING || from==MissionStatus.RECONCILING;
            case RECONCILING -> from==MissionStatus.RUNNING || from==MissionStatus.CANCEL_REQUESTED;
            case COMPLETED, FAILED -> from==MissionStatus.RUNNING || from==MissionStatus.CANCEL_REQUESTED || from==MissionStatus.RECONCILING;
            case CANCELLED -> from==MissionStatus.QUEUED || from==MissionStatus.RUNNING || from==MissionStatus.CANCEL_REQUESTED || from==MissionStatus.RECONCILING;
            case QUEUED, PAUSED -> false;
        };
        if(!allowed)throw conflict("Không thể chuyển Mission từ "+from+" sang "+target);
    }
    private ApiException conflict(String message){return new ApiException(HttpStatus.CONFLICT,"MISSION_INVALID_TRANSITION",message);}
}
