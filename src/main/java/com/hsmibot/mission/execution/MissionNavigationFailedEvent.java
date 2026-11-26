package com.hsmibot.mission.execution;

/** Published after a Mission settles FAILED with a navigation/obstacle STEP_RESULT error. */
public record MissionNavigationFailedEvent(Long missionId, Long failedStepId, String errorCode) {}
