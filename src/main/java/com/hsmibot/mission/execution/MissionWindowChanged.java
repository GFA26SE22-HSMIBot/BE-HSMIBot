package com.hsmibot.mission.execution;

import java.time.Instant;

public record MissionWindowChanged(Long robotId, Long missionId, Instant startedAt, Instant completedAt) {}
