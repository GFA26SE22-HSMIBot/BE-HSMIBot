package com.hsmibot.schedule.dto;
import io.swagger.v3.oas.annotations.media.Schema; import jakarta.validation.constraints.*; import java.time.LocalDateTime;
public final class ScheduleDtos { private ScheduleDtos(){}
 @Schema(name="ScheduleWrite") public record Write(
  @NotBlank @Size(max=120) @Schema(description="Tên lịch",example="Patrol buổi sáng") String name,
  @Size(max=2000) @Schema(description="Mô tả",example="Chạy workflow tuần tra") String description,
  @Schema(description="Workflow version ACTIVE thuộc House; dùng workflowId hoặc bindingId",example="12") Long workflowId,
  @Schema(description="Binding workflow thuộc House; dùng workflowId hoặc bindingId",example="7") Long bindingId,
  @Schema(description="FIXED hoặc ANY_ONLINE",example="FIXED",defaultValue="ANY_ONLINE") String robotSelection,
  @Schema(description="Robot bắt buộc khi robotSelection=FIXED",example="21") Long robotId,
  @Schema(description="CRON hoặc INTERVAL",example="CRON") String scheduleType,
  @Schema(description="Spring cron 6 trường, theo timezone đã chọn",example="0 0 7 * * *") String cronExpression,
  @Min(1) @Max(604800) @Schema(description="Khoảng lặp bằng giây khi scheduleType=INTERVAL",example="3600") Integer repeatInterval,
  @Schema(description="IANA ZoneId; mặc định Asia/Ho_Chi_Minh",example="Asia/Ho_Chi_Minh") String timezone,
  @Schema(description="Mốc bắt đầu theo timezone, lưu nội bộ UTC",example="2026-10-22T07:00:00") LocalDateTime startAt,
  @Schema(description="Mốc kết thúc theo timezone",example="2026-12-31T23:59:59") LocalDateTime endAt,
  @Schema(description="Bật lịch ngay sau khi tạo",example="true") Boolean enabled,
  @Schema(description="SKIP hoặc FIRE_NOW khi backend trễ lịch",example="SKIP") String misfirePolicy,
  @Min(0) @Max(20) @Schema(description="Số lần retry khi không thể tạo run",example="3") Integer maxRetries) {}
 @Schema(name="ScheduleResponse") public record View(Long scheduleId,Long houseId,Long workflowId,Long bindingId,Long robotId,String name,String description,String scheduleType,String robotSelection,String timezone,LocalDateTime startAt,LocalDateTime endAt,Integer repeatInterval,String cronExpression,Boolean enabled,String status,String misfirePolicy,Integer maxRetries,Integer retryCount,LocalDateTime nextRunAt,LocalDateTime lastRunAt,String lastError) {}
 @Schema(name="ScheduleExecutionResponse") public record Execution(Long executionId,Long scheduleId,LocalDateTime scheduledAt,Long workflowRunId,String idempotencyKey,String status,int attempt,String errorMessage,LocalDateTime createdAt,LocalDateTime completedAt) {}
}
