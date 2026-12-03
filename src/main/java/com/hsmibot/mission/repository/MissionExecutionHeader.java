package com.hsmibot.mission.repository;

/** Lightweight scalar projection of a Mission header when full JSONB snapshot is omitted. */
public record MissionExecutionHeader(Long missionId, Long houseId, String status, String contextJson) {}
