package com.hsmibot.alert.engine;

public record AlertEngineResult(
        Long alertId,
        String severity,
        boolean created,
        boolean escalated,
        boolean duplicateObservation,
        boolean suppressedNotification,
        String locationStatus,
        String zoneNameSnapshot
) {}
