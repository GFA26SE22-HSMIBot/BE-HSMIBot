package com.hsmibot.mission.api;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.time.LocalDateTime;

public final class MissionDtos {
    private MissionDtos() {}
    public record Create(@NotNull @Schema(example="7") Long robotId,
                         @NotBlank @Size(max=255) @Schema(example="Tuần tra tầng một") String name,
                         @NotBlank @Size(max=64) @Schema(example="PATROL") String type,
                         @Min(0) @Max(100) @Schema(example="5") Integer priority,
                         @Size(max=64) @Schema(example="MANUAL") String triggerType,
                         BigDecimal targetX, BigDecimal targetY) {}
    public record Event(@NotBlank @Size(max=128) @Schema(description="Khóa chống ghi trùng từ robot", example="robot-7-event-0001") String idempotencyKey,
                        @NotBlank @Size(max=64) @Schema(example="WAYPOINT_REACHED") String eventType,
                        @Size(max=32) String severity, @Size(max=64) String source,
                        @Size(max=255) String title, @Size(max=10000) String description,
                        BigDecimal positionX, BigDecimal positionY, Long zoneId,
                        @NotNull @Schema(format="date-time", example="2026-10-17T10:15:30") LocalDateTime occurredAt,
                        @Size(max=10000) String eventData) {}
    @Schema(description="Mission và trạng thái hiện tại")
    public record View(Long id, Long houseId, Long robotId, String name, String type, Integer priority,
                       String status, String triggerType, LocalDateTime createdAt, LocalDateTime startedAt,
                       LocalDateTime completedAt, LocalDateTime cancelledAt, String errorMessage) {}
    public record EventView(Long id, Long missionId, Long stepId, String eventType, String severity,
                            String source, String title, String description, BigDecimal positionX,
                            BigDecimal positionY, Long zoneId, LocalDateTime occurredAt, String idempotencyKey) {}
    public record HistoryView(Long id, Long missionId, String fromStatus, String toStatus, String reason,
                              String source, Long changedByAccountId, LocalDateTime occurredAt, LocalDateTime createdAt) {}
}
