package com.hsmibot.media.service;

import com.hsmibot.alert.entity.Alert;
import com.hsmibot.common.api.ApiException;
import com.hsmibot.house.entity.House;
import com.hsmibot.media.entity.Media;
import com.hsmibot.mission.entity.Mission;
import com.hsmibot.mission.entity.MissionEvent;
import com.hsmibot.robot.entity.Robot;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class MediaOwnershipValidatorTest {
    @Test void matchingEventMissionAndHouseAccepted() {
        var media=mock(Media.class);var event=mock(MissionEvent.class);var mission=mock(Mission.class);
        var robot=mock(Robot.class);var house=mock(House.class);
        when(media.getMissionEvent()).thenReturn(event);when(event.getRobot()).thenReturn(robot);
        when(event.getMission()).thenReturn(mission);when(mission.getRobot()).thenReturn(robot);
        when(robot.getRobotId()).thenReturn(7L);when(robot.getHouse()).thenReturn(house);when(house.getHouseId()).thenReturn(4L);
        assertThat(MediaOwnershipValidator.requireRobotHouse(media,7)).isEqualTo(4L);
    }
    @Test void conflictingEventAndMissionRobotRejected() {
        var media=mock(Media.class);var event=mock(MissionEvent.class);var mission=mock(Mission.class);
        var first=mock(Robot.class);var second=mock(Robot.class);
        when(media.getMissionEvent()).thenReturn(event);when(event.getRobot()).thenReturn(first);
        when(event.getMission()).thenReturn(mission);when(mission.getRobot()).thenReturn(second);
        when(first.getRobotId()).thenReturn(7L);when(second.getRobotId()).thenReturn(8L);
        assertThatThrownBy(()->MediaOwnershipValidator.requireRobotHouse(media,7)).isInstanceOfSatisfying(ApiException.class,
                e->assertThat(e.code()).isEqualTo("MEDIA_ASSOCIATION_INVALID"));
    }
    @Test void alertHouseMismatchRejected() {
        var media=mock(Media.class);var alert=mock(Alert.class);var event=mock(MissionEvent.class);
        var robot=mock(Robot.class);var robotHouse=mock(House.class);var alertHouse=mock(House.class);
        when(media.getAlert()).thenReturn(alert);when(alert.getMissionEvent()).thenReturn(event);when(event.getRobot()).thenReturn(robot);
        when(robot.getRobotId()).thenReturn(7L);when(robot.getHouse()).thenReturn(robotHouse);when(robotHouse.getHouseId()).thenReturn(4L);
        when(alert.getHouse()).thenReturn(alertHouse);when(alertHouse.getHouseId()).thenReturn(5L);
        assertThatThrownBy(()->MediaOwnershipValidator.requireRobotHouse(media,7)).isInstanceOfSatisfying(ApiException.class,
                e->assertThat(e.code()).isEqualTo("MEDIA_ASSOCIATION_INVALID"));
    }
    @Test void eventAndStepBelongingToDifferentMissionsAreRejected() {
        var media=mock(Media.class); var event=mock(MissionEvent.class);
        var eventMission=mock(Mission.class); var stepMission=mock(Mission.class);
        var step=mock(com.hsmibot.mission.entity.MissionStep.class);
        var task=mock(com.hsmibot.mission.entity.MissionTask.class);
        when(media.getMissionEvent()).thenReturn(event); when(event.getMission()).thenReturn(eventMission);
        when(event.getMissionStep()).thenReturn(step); when(step.getMissionTask()).thenReturn(task);
        when(task.getMission()).thenReturn(stepMission); when(eventMission.getMissionId()).thenReturn(1L);
        when(stepMission.getMissionId()).thenReturn(2L);
        assertThatThrownBy(()->MediaOwnershipValidator.requireRobotHouse(media,7)).isInstanceOfSatisfying(ApiException.class,
                e->assertThat(e.code()).isEqualTo("MEDIA_ASSOCIATION_INVALID"));
    }
}
