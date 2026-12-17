package com.hsmibot.navigation;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.*;
import java.time.Instant;
import java.time.LocalDateTime;

public final class NavigationDtos {
 private NavigationDtos(){}
 @Schema(name="DirectGoalRequest",description="Đích điều hướng chọn trên Map READY của House; frame map, mét/radian")
 public record DirectGoalRequest(
   @NotNull @Positive @Schema(description="Map READY hiện tại của House",example="101",requiredMode=Schema.RequiredMode.REQUIRED) Long mapId,
   @NotNull @Schema(description="Mét, frame map; originX <= x < originX + width*resolution",example="1.25",requiredMode=Schema.RequiredMode.REQUIRED) Double x,
   @NotNull @Schema(description="Mét, frame map; originY <= y < originY + height*resolution",example="-0.5",requiredMode=Schema.RequiredMode.REQUIRED) Double y,
   @NotNull @Schema(description="Radian, hữu hạn; Backend chuẩn hóa về [-π, π]",example="1.5708",requiredMode=Schema.RequiredMode.REQUIRED) Double yaw,
   @Min(1) @Max(600) @Schema(description="Hạn thực thi Nav2 tính từ lúc Robot nhận goal, 1..600 giây; mặc định 600",example="600") Integer timeoutSeconds,
   @DecimalMin(value="0",inclusive=false) @DecimalMax("0.25") @Schema(description="Tốc độ tối đa (0, 0.25] m/s; mặc định theo cấu hình House",example="0.1") Double maxSpeed){}
 @Schema(name="DirectGoalView",description="Direct Goal là Mission một bước NAVIGATE/MOVE_TO_POINT; goalStatus suy ra từ missionStatus")
 public record DirectGoalView(
   @Schema(example="900") Long missionId,@Schema(example="10") Long houseId,@Schema(example="3") Long robotId,@Schema(example="101") Long mapId,
   @Schema(example="1.25") double x,@Schema(example="-0.5") double y,@Schema(description="Radian đã chuẩn hóa",example="1.5708") double yaw,
   @Schema(allowableValues={"QUEUED","RUNNING","CANCEL_REQUESTED","RECONCILING","COMPLETED","FAILED","CANCELLED"},example="RUNNING") String missionStatus,
   @Schema(description="RECONCILING: chưa rõ kết quả vật lý; hủy không bao giờ báo SUCCEEDED",allowableValues={"PENDING","RUNNING","CANCELING","RECONCILING","SUCCEEDED","FAILED","CANCELED"},example="RUNNING") String goalStatus,
   @Schema(description="Mã lỗi Robot của step khi là mã chữ hoa, ví dụ NAVIGATION_EXECUTION_TIMEOUT, NAV2_EXECUTION_FAILED, CANCELED_BY_BACKEND",nullable=true) String errorCode,
   @Schema(description="Thông điệp lỗi/lý do hủy của Mission",nullable=true) String errorMessage,
   @Schema(description="UTC") LocalDateTime createdAt,@Schema(description="UTC",nullable=true) LocalDateTime startedAt,@Schema(description="UTC",nullable=true) LocalDateTime completedAt){}
 @Schema(name="DirectGoalResponse",description="Envelope Direct Goal")
 public record DirectGoalResponse(DirectGoalView data){}

 @Schema(name="InitialPoseRequest",description="Pose khởi tạo cho AMCL trên Map READY của House; frame map")
 public record InitialPoseRequest(
   @NotNull @Positive @Schema(description="Map READY hiện tại của House",example="101",requiredMode=Schema.RequiredMode.REQUIRED) Long mapId,
   @NotNull @Schema(description="Mét, frame map, trong raster Map",example="1.2",requiredMode=Schema.RequiredMode.REQUIRED) Double x,
   @NotNull @Schema(description="Mét, frame map, trong raster Map",example="-0.4",requiredMode=Schema.RequiredMode.REQUIRED) Double y,
   @NotNull @Schema(description="Radian, hữu hạn; chuẩn hóa về [-π, π]",example="0.0",requiredMode=Schema.RequiredMode.REQUIRED) Double yaw,
   @Schema(description="Lưu làm START của map đang dùng trên Robot (chỉ khi Robot bật START ghi được); mặc định false",example="false") Boolean saveAsStart){}
 @Schema(name="LocalizationRequestView",description="Yêu cầu OPERATION trong bộ nhớ (giới hạn); EXPIRED khi không có ACK sau 15 giây")
 public record LocalizationRequestView(
   @Schema(description="UUID chữ thường",example="3f0c2a8e-6b1d-4c1e-9a55-0d7f1d7f6a01") String requestId,
   @Schema(allowableValues={"SET_INITIAL_POSE","CONFIRM_LOCALIZATION","AUTO_LOCALIZE","START_MAPPING","STOP_MAPPING","SAVE_MAP","APPLY_MAP","ROLLBACK_MAP","RESTART_GATEWAY"},example="SET_INITIAL_POSE") String operation,
   @Schema(allowableValues={"SENT","ACCEPTED","REJECTED","EXPIRED"},example="SENT") String status,
   @Schema(description="Mã status của OPERATION_ACK; null khi chưa có ACK",example="INITIAL_POSE_PUBLISHED",nullable=true) String code,
   @Schema(description="Thời điểm Backend gửi (UTC)") Instant sentAt,
   @Schema(description="observedAt do Robot báo trong ACK (UTC)",nullable=true) Instant observedAt){}
 @Schema(name="LocalizationRequestResponse",description="Envelope yêu cầu localization")
 public record LocalizationRequestResponse(LocalizationRequestView data){}
}
