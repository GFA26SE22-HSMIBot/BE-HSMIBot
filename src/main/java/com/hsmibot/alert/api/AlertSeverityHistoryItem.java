package com.hsmibot.alert.api;

import com.hsmibot.alert.entity.AlertSeverityHistory;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;

@Schema(description = "Một lần thay đổi mức độ nguy hiểm của Alert.")
public record AlertSeverityHistoryItem(
        @Schema(example = "WARNING") String previousSeverity,
        @Schema(example = "CRITICAL") String newSeverity,
        @Schema(example = "Nâng cấp: SMOKE_SENSOR — AI lửa + khói") String reason,
        @Schema(example = "SMOKE_SENSOR") String sourceType,
        @Schema(example = "2026-11-27T14:30:08Z") Instant changedAt
) {
    public static AlertSeverityHistoryItem from(AlertSeverityHistory row) {
        return new AlertSeverityHistoryItem(
                row.getPreviousSeverity(), row.getNewSeverity(), row.getReason(),
                row.getSourceType(), row.getChangedAt());
    }
}
