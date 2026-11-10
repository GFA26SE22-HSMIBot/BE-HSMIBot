package com.hsmibot.media.api;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.*;
import java.time.LocalDateTime;
import java.util.UUID;

public final class CaptureDtos {
    private CaptureDtos() {}
    @Schema(description="Ket qua capture job") public record CaptureResponse(View data) {}
    @Schema(description="Toi da 100 capture jobs, sap xep tu cu den moi") public record CaptureQueueResponse(java.util.List<View> data) {}
    @Schema(description="Trang capture cua House/Robot") public record CapturePageResponse(CapturePage data) {}
    @Schema(description="Danh sach moi nhat truoc; bao gom job terminal va Media da xoa tren VPS")
    public record CapturePage(
        @Schema(description="Capture jobs trong trang") java.util.List<View> items,
        @Schema(description="Trang, bat dau tu 0",example="0") int page,
        @Schema(description="Kich thuoc trang 1..100",example="20") int size,
        @Schema(description="Tong so jobs",example="1") long totalElements,
        @Schema(description="Tong so trang",example="1") int totalPages,
        @Schema(description="Chi muc phan tu bat dau (1-based)",example="1") long fromIndex,
        @Schema(description="Chi muc phan tu ket thuc (1-based)",example="12") long toIndex) {}
    @Schema(description="Bang chung do Pi bao; VPS xac minh lai bytes khi upload")
    public record CaptureLocalManifest(
        @Schema(description="MIME cua file",example="image/jpeg") String mimeType,
        @Schema(description="Kich thuoc bytes",example="3000") Long sizeBytes,
        @Schema(description="SHA-256 lowercase",pattern="[0-9a-f]{64}") String sha256,
        @Schema(description="Thoi luong video thuc te; null cho anh",example="5.02") Double durationSeconds) {}
    @Schema(name="IndependentCaptureCreate",description="Yeu cau capture doc lap; retry giu nguyen requestId va tham so")
    public record Create(
        @NotNull @Schema(description="UUID idempotency do caller tao",example="00000000-0000-4000-8000-000000000071") UUID requestId,
        @NotNull @Pattern(regexp="SNAPSHOT|VIDEO") @Schema(description="Che do capture",example="SNAPSHOT",allowableValues={"SNAPSHOT","VIDEO"}) String mode,
        @Min(1) @Max(15) @Schema(description="Chi dung cho VIDEO; mac dinh 5 giay",example="5") Integer durationSeconds) {}

    @Schema(name="IndependentCaptureLocalResult",description="Bang chung file da luu tren Pi hoac loi capture; khong gui filesystem path")
    public record Result(
        @NotNull @Schema(description="Token tu claim",example="00000000-0000-4000-8000-000000000072") UUID claimToken,
        @NotNull @Pattern(regexp="LOCAL_READY|FAILED") @Schema(description="LOCAL_READY khong dong nghia AVAILABLE tren VPS",example="LOCAL_READY") String status,
        @Size(max=128) @Schema(description="JPEG cho SNAPSHOT; MP4/WebM cho VIDEO",example="image/jpeg") String mimeType,
        @Positive @Schema(description="Kich thuoc file thuc te tren Pi",example="3000") Long sizeBytes,
        @Pattern(regexp="[0-9a-f]{64}") @Schema(description="SHA-256 lowercase cua file tren Pi",example="c81ca5eda5947c7826ad046fdbdc2a25a846b835a6c34c237cc8b3afbe9ec6cc") String sha256,
        @Schema(description="Thoi luong video thuc te; bat buoc cho VIDEO, null cho SNAPSHOT",example="5.02") Double durationSeconds,
        @Pattern(regexp="[A-Z][A-Z0-9_]{0,79}") @Schema(description="Ma loi; bat buoc khi FAILED",example="CAMERA_UNAVAILABLE") String errorCode) {}

    @Schema(name="IndependentCaptureView",description="Capture job doc lap; captureStatus va media.uploadStatus la hai truc rieng; AI/Pi retention do Robot quan ly")
    public record View(
        @Schema(description="UUID capture",example="00000000-0000-4000-8000-000000000071") UUID requestId,
        @Schema(description="House so huu bat bien",example="3") Long houseId,
        @Schema(description="Robot thuc hien",example="2") Long robotId,
        @Schema(description="SNAPSHOT hoac VIDEO",example="SNAPSHOT") String mode,
        @Schema(description="Thoi luong video duoc yeu cau",example="5") Integer durationSeconds,
        @Schema(description="USER hoac ROBOT",example="USER") String origin,
        @Schema(description="QUEUED, CAPTURING, LOCAL_READY, FAILED hoac CANCELED",example="QUEUED") String captureStatus,
        @Schema(description="Token chi co trong response Gateway",example="00000000-0000-4000-8000-000000000072") UUID claimToken,
        @Schema(description="Ma loi capture neu co",example="CAMERA_UNAVAILABLE") String errorCode,
        @Schema(description="Manifest da xac nhan, null truoc LOCAL_READY") CaptureLocalManifest localManifest,
        @Schema(description="Thoi diem tao UTC",format="date-time") LocalDateTime createdAt,
        @Schema(description="Thoi diem thay doi capture UTC; khong phai thoi diem upload",format="date-time") LocalDateTime updatedAt,
        @Schema(description="Han claim UTC co dinh; chi ap dung khi QUEUED; null voi job cu",format="date-time") LocalDateTime queueExpiresAt,
        @Schema(description="USER_CANCELED hoac QUEUE_EXPIRED; chi co khi CANCELED",allowableValues={"USER_CANCELED","QUEUE_EXPIRED"}) String cancellationReason,
        @Schema(description="Media ID va trang thai VPS; AVAILABLE chi do upload finalizer dat") MediaResponse media) {}
}
