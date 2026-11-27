package com.hsmibot.alert.engine;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/** One validated AI or sensor reading entering the Alert Engine. */
public record AlertObservation(
        AlertCategory category,
        AlertSourceType sourceType,
        Long robotId,
        Long houseId,
        String observationKey,
        Instant observedAt,
        String alertType,
        String title,
        String message,
        Double confidence,
        BigDecimal observedValue,
        String unit,
        BigDecimal thresholdValue,
        List<Long> mediaIds,
        /** Caller-side episode/cooldown key; used for notification rate-limit, not correlation. */
        String notificationCooldownKey,
        Instant notificationCooldownUntil,
        /** Optional sensor-threshold severity for independent HIGH/CRITICAL (env path). */
        String sensorSeverityHint
) {
    public AlertObservation {
        mediaIds = mediaIds == null ? List.of() : List.copyOf(mediaIds);
        if (observationKey == null || observationKey.isBlank()) {
            throw new IllegalArgumentException("observationKey required");
        }
        if (observedAt == null) throw new IllegalArgumentException("observedAt required");
    }
}
