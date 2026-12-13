package com.hsmibot.mapping.studio;

import com.hsmibot.robot.service.RobotTelemetryService;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.List;

public final class MappingStudioDtos {
    private MappingStudioDtos() {}
    @Schema(name="MapNameRequest",description="Tên map trên Robot: ^[a-z][a-z0-9_]{2,47}$")
    public record MapNameRequest(
            @NotNull @Schema(description="3..48 ký tự, chữ thường/số/gạch dưới, bắt đầu bằng chữ",example="home_20261110",requiredMode=Schema.RequiredMode.REQUIRED) String name) {}
    @Schema(name="StartMappingRequest",description="Tuỳ chọn cách lái khi bắt đầu Mapping; body rỗng hoặc thiếu = MANUAL")
    public record StartMappingRequest(
            @Schema(description="AUTO = Robot tự quét frontier (khóa Teleop tay); MANUAL = điều khiển tay như cũ",
                    allowableValues={"AUTO","MANUAL"},example="AUTO",nullable=true) String driveMode) {}
    @Schema(name="MappingPreviewMeta",description="Metadata ảnh xem trước gần nhất (chỉ trong bộ nhớ)")
    public record PreviewMeta(
            @Schema(description="sequence do Gateway gửi, tăng dần",example="42") long sequence,
            @Schema(description="Mét/pixel",example="0.05") double resolution,
            @Schema(description="Gốc X (mét)",example="-10.0") double originX,
            @Schema(description="Gốc Y (mét)",example="-10.0") double originY,
            @Schema(example="384") int width,
            @Schema(example="384") int height,
            @Schema(description="Thời điểm Backend nhận (UTC)") Instant receivedAt,
            @Schema(description="Tuổi theo đồng hồ Backend (ms)",example="1200") long ageMs) {}
    @Schema(name="MappingHouseMapRef",description="Map đang dùng (Active Map) của House")
    public record HouseMapRef(
            @Schema(example="101") Long mapId,
            @Schema(description="map_id trên Robot",example="map_apartment_20261104") String robotMapKey,
            @Schema(allowableValues={"READY","INACTIVE"},example="READY") String status,
            @Schema(description="SHA-256 PGM; null khi chưa biết",nullable=true) String imageSha256) {}
    @Schema(name="MappingStatusView",description="Trạng thái Mapping Studio của Robot")
    public record StatusView(
            @Schema(example="3") Long robotId,
            @Schema(description="telemetry mode mới nhất; null khi Robot cũ không gửi khóa mode",nullable=true) RobotTelemetryService.Mode mode,
            @Schema(description="null khi chưa nhận preview nào kể từ khi Backend khởi động",nullable=true) PreviewMeta preview,
            @Schema(description="Active Map của House; null khi chưa có",nullable=true) HouseMapRef houseMap,
            @Schema(description="true khi telemetry mode còn mới báo activeMap khác robotMapKey, hoặc activeMapSha256 khác imageSha256 (khi cả hai đều biết), của Active Map READY",example="false") boolean mapMismatch) {}
    @Schema(name="MappingStatusResponse",description="Envelope trạng thái Mapping")
    public record StatusResponse(StatusView data) {}
    @Schema(name="SavedMapView",description="Bundle SAVE_MAP Gateway đã tải lên (tối đa 3 mỗi Robot, chỉ trong bộ nhớ)")
    public record SavedMapView(
            @Schema(example="home_20261110") String name,
            @Schema(example="384") int width,
            @Schema(example="384") int height,
            @Schema(example="0.05") double resolution,
            @Schema(example="-10.0") double originX,
            @Schema(example="-10.0") double originY,
            @Schema(description="UTC") Instant receivedAt) {}
    @Schema(name="SavedMapListResponse",description="Envelope danh sách bundle đã lưu, mới nhất trước")
    public record SavedMapListResponse(List<SavedMapView> data) {}
}
