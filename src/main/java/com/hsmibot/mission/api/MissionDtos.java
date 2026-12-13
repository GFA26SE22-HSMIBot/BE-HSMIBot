package com.hsmibot.mission.api;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.time.LocalDateTime;

public final class MissionDtos {
    private MissionDtos() {}
    @Schema(description="Tạo Mission; Workflow tạo snapshot và Task/Step thực thi. Thiếu adapter trả 503; Mission legacy không Workflow không được Executor chạy")
    public record Create(@NotNull @Schema(description="Robot thuộc House trên đường dẫn", example="7", requiredMode=Schema.RequiredMode.REQUIRED) Long robotId,
                         @NotBlank @Size(max=255) @Schema(description="Tên Mission, tối đa 255 ký tự", example="Tuần tra tầng một", requiredMode=Schema.RequiredMode.REQUIRED) String name,
                         @Size(max=64) @Schema(description="Nguồn kích hoạt tối đa 64 ký tự; mặc định MANUAL; MEMBER chỉ MANUAL", example="MANUAL") String triggerType,
                         @Schema(description="Tọa độ đích X tùy chọn cho OWNER, mét; MEMBER không được ghi đè", example="1.5") BigDecimal targetX, @Schema(description="Tọa độ đích Y tùy chọn cho OWNER, mét; MEMBER không được ghi đè", example="2.5") BigDecimal targetY,
                         @Positive @Schema(description="Workflow thuộc House; bắt buộc với mọi Mission; workflow ACTIVE thuộc cùng House",example="1") Long workflowId) {
        public Create(Long robotId,String name,String triggerType,BigDecimal targetX,BigDecimal targetY){this(robotId,name,triggerType,targetX,targetY,null);}
    }
    @Schema(description="Sự kiện Mission; endpoint dùng JWT tài khoản, chưa xác thực robot Gateway")
    public record Event(@NotBlank @Size(max=128) @Schema(description="Khóa duy nhất toàn hệ thống, tối đa 128 ký tự; gửi lại cùng Mission trả event cũ; khác Mission trả 409", requiredMode=Schema.RequiredMode.REQUIRED, example="robot-7-event-0001") String idempotencyKey,
                        @NotBlank @Size(max=64) @Schema(description="Loại sự kiện, tối đa 64 ký tự", example="WAYPOINT_REACHED", requiredMode=Schema.RequiredMode.REQUIRED) String eventType,
                        @Size(max=32) @Schema(description="Mức độ sự kiện tùy chọn, tối đa 32 ký tự", example="INFO") String severity, @Size(max=64) @Schema(description="Nguồn sự kiện, tối đa 64 ký tự; mặc định ROBOT", example="ROBOT") String source,
                        @Size(max=255) @Schema(description="Tiêu đề tùy chọn, tối đa 255 ký tự") String title, @Size(max=10000) @Schema(description="Mô tả tùy chọn, tối đa 10000 ký tự") String description,
                        @Schema(description="Tọa độ phát hiện X tùy chọn, mét") BigDecimal positionX, @Schema(description="Tọa độ phát hiện Y tùy chọn, mét") BigDecimal positionY, @Schema(description="Zone tùy chọn thuộc cùng House với Robot của Mission") Long zoneId,
                        @NotNull @Schema(description="Thời điểm sự kiện UTC, ISO local date-time không kèm offset", format="date-time", example="2026-10-18T10:15:30", requiredMode=Schema.RequiredMode.REQUIRED) LocalDateTime occurredAt,
                        @Size(max=10000) @Schema(description="Dữ liệu bổ sung dạng chuỗi, tối đa 10000 ký tự; không diễn giải hoặc thực thi") String eventData) {}
    @Schema(description="Mission và trạng thái hiện tại")
    public record View(Long id, Long houseId, Long robotId, String name,
                       String status, String triggerType, LocalDateTime createdAt, LocalDateTime startedAt,
                       LocalDateTime completedAt, LocalDateTime cancelledAt, String errorMessage,
                       @Schema(description="Giai đoạn thực thi hiện tại (ví dụ LOCALIZING khi robot đang định vị đầu mission)", example="LOCALIZING") String executionPhase,
                       @Schema(description="ID tài khoản tạo/yêu cầu Mission; null với Mission chạy theo lịch tự động", example="19") Long requestedByAccountId,
                       @Schema(description="Tên hiển thị người yêu cầu/thực thi Mission trong nhà; null với Mission chạy theo lịch tự động", example="Nguyễn Công Hậu") String requestedByName) {
        public View(Long id, Long houseId, Long robotId, String name, String status, String triggerType,
                    LocalDateTime createdAt, LocalDateTime startedAt, LocalDateTime completedAt,
                    LocalDateTime cancelledAt, String errorMessage) {
            this(id, houseId, robotId, name, status, triggerType, createdAt, startedAt, completedAt,
                    cancelledAt, errorMessage, null, null, null);
        }
        public View(Long id, Long houseId, Long robotId, String name, String status, String triggerType,
                    LocalDateTime createdAt, LocalDateTime startedAt, LocalDateTime completedAt,
                    LocalDateTime cancelledAt, String errorMessage, String executionPhase) {
            this(id, houseId, robotId, name, status, triggerType, createdAt, startedAt, completedAt,
                    cancelledAt, errorMessage, executionPhase, null, null);
        }
        public View(Long id, Long houseId, Long robotId, String name, String status, String triggerType,
                    LocalDateTime createdAt, LocalDateTime startedAt, LocalDateTime completedAt,
                    LocalDateTime cancelledAt, String errorMessage,
                    Long requestedByAccountId, String requestedByName) {
            this(id, houseId, robotId, name, status, triggerType, createdAt, startedAt, completedAt,
                    cancelledAt, errorMessage, null, requestedByAccountId, requestedByName);
        }
    }
    @Schema(description="Sự kiện đã lưu; tọa độ và Zone có thể thiếu")
    public record EventView(Long id, Long missionId, Long stepId, String eventType, String severity,
                            String source, String title, String description, BigDecimal positionX,
                            BigDecimal positionY, Long zoneId, LocalDateTime occurredAt, String idempotencyKey) {}
    @Schema(description="Lịch sử chuyển trạng thái DB, thời gian UTC; không phải xác nhận thực thi robot")
    public record HistoryView(Long id, Long missionId, String fromStatus, String toStatus, String reason,
                              String source, Long changedByAccountId, LocalDateTime occurredAt, LocalDateTime createdAt) {}
    @Schema(description="Envelope chi tiết Mission")
    public record ViewResponse(View data) {}
    @Schema(description="Envelope sự kiện Mission")
    public record EventResponse(EventView data) {}
    @Schema(description="Trang Mission trả trực tiếp, không có envelope data")
    public record MissionPage(java.util.List<View> content, long totalElements, int totalPages, int size, int number,
                              boolean first, boolean last, int numberOfElements, boolean empty) {}
    @Schema(description="Trang lịch sử trả trực tiếp, không có envelope data")
    public record HistoryPage(java.util.List<HistoryView> content, long totalElements, int totalPages, int size, int number,
                              boolean first, boolean last, int numberOfElements, boolean empty) {}
    @Schema(description="Trang sự kiện trả trực tiếp, không có envelope data")
    public record EventPage(java.util.List<EventView> content, long totalElements, int totalPages, int size, int number,
                            boolean first, boolean last, int numberOfElements, boolean empty) {}
}
