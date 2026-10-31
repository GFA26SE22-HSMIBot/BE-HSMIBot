package com.hsmibot.configsync.api;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.*;
import java.time.Instant;

public final class ConfigurationSyncDtos {
    private ConfigurationSyncDtos() {}
    @Schema(description="Trạng thái thật của cấu hình; SAVE chỉ đổi desiredVersion, không gửi Robot.")
    public record Status(
        @Schema(description="Robot trong House",example="9",requiredMode=Schema.RequiredMode.REQUIRED) Long robotId,
        @Schema(description="Map đang gán cho Robot",example="3",requiredMode=Schema.RequiredMode.REQUIRED) Long mapId,
        @Schema(description="Tên hiển thị Map; identity được kiểm tra bằng hash file gốc",example="Classroom demo",requiredMode=Schema.RequiredMode.REQUIRED) String mapName,
        @Schema(description="Version dữ liệu hiện tại ở Backend",example="8",requiredMode=Schema.RequiredMode.REQUIRED) long desiredVersion,
        @Schema(description="Version được Robot xác nhận đã dùng; null nếu chưa có ACK",example="7",nullable=true) Long appliedVersion,
        @Schema(description="Trạng thái hiện tại, APPLIED chỉ khi ACK hợp lệ và version khớp",allowableValues={"PENDING_SYNC","SYNCING","APPLIED","SYNC_FAILED","MAP_MISMATCH","ROBOT_OFFLINE","DEFERRED"},example="PENDING_SYNC",requiredMode=Schema.RequiredMode.REQUIRED) String status,
        @Schema(description="Yêu cầu gần nhất, kể cả terminal",format="uuid",nullable=true) String requestId,
        @Schema(description="Yêu cầu chưa terminal",format="uuid",nullable=true) String pendingRequestId,
        @Schema(description="Trạng thái yêu cầu gần nhất; UI dừng polling khi terminal",example="APPLIED",nullable=true) String requestStatus,
        @Schema(description="Lần ACK APPLIED gần nhất (UTC)",format="date-time",nullable=true) Instant lastSyncAt,
        @Schema(description="Mã lỗi an toàn của lần đồng bộ gần nhất",example="MAP_MISMATCH",nullable=true) String lastSyncError,
        @Schema(description="Có telemetry mới trong cửa sổ online; không phải quyền di chuyển",example="false",requiredMode=Schema.RequiredMode.REQUIRED) boolean robotOnline) {}

    @Schema(description="Yêu cầu thủ công đã lưu; snapshot đóng băng, không chứa file PGM hay credential.")
    public record Pending(
        @Schema(description="Schema của giao thức config sync, tách MQTT Mission v2",example="1",requiredMode=Schema.RequiredMode.REQUIRED) int schemaVersion,
        @Schema(description="ID Robot database",example="9",requiredMode=Schema.RequiredMode.REQUIRED) Long robotId,
        @Schema(description="ID lần bấm Sync Now",format="uuid",example="00000000-0000-4000-8000-000000000081",requiredMode=Schema.RequiredMode.REQUIRED) String requestId,
        @Schema(description="Version đóng băng của yêu cầu",example="8",requiredMode=Schema.RequiredMode.REQUIRED) long configVersion,
        @Schema(description="SHA-256 bytes UTF-8 snapshot tải về",pattern="[a-f0-9]{64}",requiredMode=Schema.RequiredMode.REQUIRED) String snapshotSha256,
        @Schema(description="PENDING_SYNC/DEFERRED/SYNCING; terminal chỉ xuất hiện trong ACK receipt",example="PENDING_SYNC",requiredMode=Schema.RequiredMode.REQUIRED) String status) {}

    @Schema(description="ACK chỉ được gửi sau khi consumer World Model dùng snapshot và đã lưu bền vững; DEFERRED không đổi appliedVersion.")
    public record Ack(
        @NotNull @Positive @Schema(description="ID Robot phải khớp path và credential đã cấu hình",example="9",requiredMode=Schema.RequiredMode.REQUIRED) Long robotId,
        @NotBlank @Pattern(regexp="[0-9a-f-]{36}") @Schema(description="ID yêu cầu đã tồn tại",format="uuid",requiredMode=Schema.RequiredMode.REQUIRED) String requestId,
        @Positive @Schema(description="Version của snapshot yêu cầu",example="8",requiredMode=Schema.RequiredMode.REQUIRED) long configVersion,
        @Positive @Schema(description="Version consumer thực sự đang dùng; null khi chưa có LKG",example="8",nullable=true) Long appliedVersion,
        @NotBlank @Pattern(regexp="APPLIED|DEFERRED|SYNC_FAILED|MAP_MISMATCH") @Schema(description="Kết quả áp dụng; DEFERRED giữ yêu cầu pending",allowableValues={"APPLIED","DEFERRED","SYNC_FAILED","MAP_MISMATCH"},requiredMode=Schema.RequiredMode.REQUIRED) String status,
        @NotBlank @Pattern(regexp="[a-f0-9]{64}") @Schema(description="Hash phải khớp snapshot của đúng yêu cầu",pattern="[a-f0-9]{64}",requiredMode=Schema.RequiredMode.REQUIRED) String snapshotSha256,
        @Pattern(regexp="[A-Z0-9_]{1,64}") @Schema(description="Mã lỗi không chứa credential; bắt buộc khi FAILED/MAP_MISMATCH",example="MAP_MISMATCH",nullable=true) String errorCode) {}

    @Schema(description="Biên nhận ACK idempotent; không chứng nhận localization hoặc quyền motor.")
    public record Receipt(
        @Schema(description="Yêu cầu được ghi nhận",format="uuid",requiredMode=Schema.RequiredMode.REQUIRED) String requestId,
        @Schema(description="Trạng thái yêu cầu đã lưu",example="APPLIED",requiredMode=Schema.RequiredMode.REQUIRED) String status,
        @Schema(description="Version Robot được Backend ghi nhận",example="8",nullable=true) Long appliedVersion) {}

    @Schema(name="ConfigurationStatusResponse",description="Envelope trạng thái cấu hình") public record StatusResponse(@Schema(requiredMode=Schema.RequiredMode.REQUIRED) Status data) {}
    @Schema(name="ConfigurationPendingResponse",description="data=null khi không có yêu cầu thủ công cần xử lý") public record PendingResponse(@Schema(nullable=true) Pending data) {}
    @Schema(name="ConfigurationAckResponse",description="Envelope biên nhận ACK") public record AckResponse(@Schema(requiredMode=Schema.RequiredMode.REQUIRED) Receipt data) {}
}
