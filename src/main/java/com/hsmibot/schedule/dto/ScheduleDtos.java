package com.hsmibot.schedule.dto;
import io.swagger.v3.oas.annotations.media.Schema; import jakarta.validation.constraints.*; import java.time.LocalDateTime;
public final class ScheduleDtos { private ScheduleDtos(){}
 @Schema(name="ScheduleWrite") public record Write(
  @NotBlank @Size(max=120) @Schema(description="Tên lịch",example="Patrol buổi sáng") String name,
  @Size(max=2000) @Schema(description="Mô tả",example="Chạy workflow tuần tra") String description,
  @Schema(description="Workflow version ACTIVE thuộc House",example="12") Long workflowId,
  @Schema(description="Chỉ FIXED. Bỏ trống cũng lưu FIXED với Robot duy nhất của House",example="FIXED",defaultValue="FIXED") String robotSelection,
  @Schema(description="Robot của House. Bỏ trống thì dùng Robot duy nhất",example="21") Long robotId,
  @Schema(description="CRON hoặc INTERVAL",example="CRON") String scheduleType,
  @Schema(description="Spring cron 6 trường, theo timezone đã chọn",example="0 0 7 * * *") String cronExpression,
  @Min(1) @Max(604800) @Schema(description="Khoảng lặp bằng giây khi scheduleType=INTERVAL",example="3600") Integer repeatInterval,
  @Schema(description="IANA ZoneId; mặc định Asia/Ho_Chi_Minh",example="Asia/Ho_Chi_Minh") String timezone,
  @Schema(description="Mốc bắt đầu theo timezone, lưu nội bộ UTC",example="2026-10-22T07:00:00") LocalDateTime startAt,
  @Schema(description="Mốc kết thúc theo timezone",example="2026-12-31T23:59:59") LocalDateTime endAt,
  @Schema(description="Bật lịch ngay sau khi tạo",example="true") Boolean enabled,
  @Schema(description="SKIP hoặc FIRE_NOW khi backend trễ lịch",example="SKIP") String misfirePolicy,
  @Min(0) @Max(20) @Schema(description="Số lần retry khi kích hoạt lỗi. Thời gian chờ Robot bận tính riêng.",example="3") Integer maxRetries,
  @Min(0) @Max(300) @Schema(description="Số giây tối đa được chạy muộn khi Robot bận; 0 bỏ lượt ngay. Chờ tối đa đến lượt kế tiếp hoặc hết lịch, tùy mốc nào đến trước.",example="300",defaultValue="0") Integer busyDelaySeconds) {
    public Write(String name,String description,Long workflowId,String robotSelection,Long robotId,String scheduleType,
                 String cronExpression,Integer repeatInterval,String timezone,LocalDateTime startAt,LocalDateTime endAt,
                 Boolean enabled,String misfirePolicy,Integer maxRetries) {
      this(name,description,workflowId,robotSelection,robotId,scheduleType,cronExpression,repeatInterval,timezone,
           startAt,endAt,enabled,misfirePolicy,maxRetries,null);
    }
  }
 @Schema(name="ScheduleResponse") public record View(Long scheduleId,Long houseId,Long workflowId,Long robotId,String name,String description,String scheduleType,String robotSelection,String timezone,LocalDateTime startAt,LocalDateTime endAt,Integer repeatInterval,String cronExpression,Boolean enabled,String status,String misfirePolicy,Integer maxRetries,Integer retryCount,LocalDateTime nextRunAt,LocalDateTime lastRunAt,
  @Schema(description="Lý do của lượt hiện tại hoặc gần nhất. ROBOT_BUSY_DEFERRED nghĩa là đang đợi Robot rảnh.") String lastError,
  @Schema(description="Số giây tối đa chờ Robot rảnh, 0 là bỏ qua.",example="300") int busyDelaySeconds) {}
 @Schema(name="ScheduleExecutionResponse") public record Execution(Long executionId,Long scheduleId,LocalDateTime scheduledAt,Long missionId,String idempotencyKey,String status,int attempt,String errorMessage,LocalDateTime createdAt,LocalDateTime completedAt) {}

 @Schema(name="ScheduleDurationEstimate") public record DurationEstimate(
  @Schema(description="Số lượt hoàn tất hợp lệ gần nhất của đúng Robot và phiên bản kịch bản.",example="20") int sampleCount,
  @Schema(description="Thời gian trung bình, làm tròn lên theo giây; null khi chưa có mẫu.",example="420",nullable=true) Long averageSeconds,
  @Schema(description="Mốc 90% theo phương pháp nearest-rank; null khi có dưới 10 mẫu.",example="480",nullable=true) Long p90Seconds,
  @Schema(description="HISTORY khi có đủ mẫu, FALLBACK khi dùng mức dự phòng.",example="HISTORY",allowableValues={"HISTORY","FALLBACK"}) String source,
  @Schema(description="Số giây đệm khi xếp lịch.",example="60") int bufferSeconds,
  @Schema(description="Khoảng cách tối thiểu sau giờ bắt đầu của kịch bản này, tính theo giây gồm cả thời gian đệm.",example="540") long reservationSeconds) {}
}
