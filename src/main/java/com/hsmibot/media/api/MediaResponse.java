package com.hsmibot.media.api;

import com.hsmibot.media.entity.Media;
import java.time.LocalDateTime;
import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "Metadata media; AVAILABLE từ gateway nghĩa là Backend đã lưu bytes. Dùng id với /api/media/{id}/content để đọc; filePath/objectKey chỉ là reference không thể tải trực tiếp.")
public record MediaResponse(
    @Schema(description="ID media", example="7", requiredMode=Schema.RequiredMode.REQUIRED) Long id,
    @Schema(description="Loại media", allowableValues={"IMAGE","VIDEO"}, example="IMAGE") String mediaType,
    @Schema(description="Tên file do Backend chuẩn hóa đuôi theo MIME thực tế", example="capture.jpg") String fileName,
    @Schema(description="MIME của file đã upload", example="image/jpeg") String mimeType,
    @Schema(description="Kích thước bytes; upload mặc định tối đa 26.214.400 byte", example="48211", format="int64") Long fileSize,
    @Schema(description="SHA-256 lowercase của bytes canonical; null trước khi AVAILABLE", pattern="[0-9a-f]{64}") String sha256,
    @Schema(description="Reference tương thích; không phải filesystem path hoặc URL public", example="media/house-3/robot-2/event-11/media-7/capture.jpg") String filePath,
    @Schema(description="Reference thumbnail legacy nếu có; với capture ảnh, dùng GET /api/media/{id}/thumbnail (JPEG tối đa 640px, cache phía Backend)") String thumbnailPath,
    @Schema(description="Thời lượng video đã thực thi, làm tròn tới giây gần nhất; null cho ảnh", example="5") Integer duration,
    @Schema(description="ID Alert liên quan nếu có", example="4") Long alertId,
    @Schema(description="ID MissionEvent gắn với bước capture", example="11") Long missionEventId,
    @Schema(description="Thời điểm Backend nhận upload (UTC)", type="string", format="date-time") LocalDateTime capturedAt,
    @Schema(description="Thời điểm tạo metadata (UTC)", type="string", format="date-time") LocalDateTime createdAt,
    @Schema(description="Trạng thái upload; MISSING nghĩa là metadata còn nhưng file local không tồn tại", allowableValues={"PENDING","UPLOADING","AVAILABLE","FAILED","MISSING","DELETED"}, example="AVAILABLE") String uploadStatus,
    @Schema(description="Thông báo lỗi upload tổng quát; null khi thành công") String uploadError,
    @Schema(description="Thời điểm upload thành công (UTC)", type="string", format="date-time") LocalDateTime uploadedAt,
    @Schema(description="Reference object nội bộ; chỉ dùng qua API content có authorization", example="media/house-3/robot-2/event-11/media-7/capture.jpg") String objectKey,
    @Schema(description="Luôn null cho filesystem local; không phát hành URL storage") String storageUrl,
    @Schema(description="Số lần Backend thử ghi Storage; retry sau AVAILABLE không tăng", example="1") Integer uploadAttempt,
    @Schema(description="Lần thử upload gần nhất (UTC)", type="string", format="date-time") LocalDateTime lastUploadAttemptAt,
    @Schema(description="Nguồn tạo media; chỉ ROBOT_EVENT được tự động xóa, null là không rõ nguồn (không bao giờ tự xóa)", allowableValues={"ROBOT_EVENT","USER_REQUEST","FACE_REGISTRATION"}, example="ROBOT_EVENT") String mediaSource,
    @Schema(description="Phân loại sự kiện quyết định thời hạn lưu", allowableValues={"KNOWN","UNKNOWN","UNVERIFIED","FIRE","MOTION","PERSON"}, example="UNKNOWN") String retentionClass,
    @Schema(description="Media được giữ lại; không bao giờ tự động xóa", example="false") boolean pinned,
    @Schema(description="Thời điểm evidence ROBOT_EVENT có thể bị tự động xóa (UTC); null nếu không tự xóa", type="string", format="date-time") LocalDateTime expiresAt,
    @Schema(description="Thời điểm file đã được xóa khỏi Storage (UTC)", type="string", format="date-time") LocalDateTime deletedAt) {
    public static MediaResponse from(Media m) { String key = safeReference(m.getObjectKey()); return new MediaResponse(m.getMediaId(), m.getMediaType(), m.getFileName(),
            m.getMimeType(), m.getFileSize(), m.getStorageSha256(), key, null,
            m.getCaptureRequest()!=null && m.getCaptureRequest().getLocalDurationSeconds()!=null
                ? Integer.valueOf((int)Math.round(m.getCaptureRequest().getLocalDurationSeconds())) : m.getDuration(),
            m.getAlert() == null ? null : m.getAlert().getAlertId(),
            m.getMissionEvent() == null ? null : m.getMissionEvent().getMissionEventId(), m.getCapturedAt(), m.getCreatedAt(),
            m.getUploadStatus(), m.getUploadError(), m.getUploadedAt(), key,
            m.getStorageUrl(), m.getUploadAttempt(), m.getLastUploadAttemptAt(), m.getMediaSource(), m.getRetentionClass(),
            m.isPinned(), m.getExpiresAt(), m.getDeletedAt()); }
    private static String safeReference(String key) {
        if (key == null || key.startsWith("/") || key.contains("..") || key.contains("\\") || key.contains(":")
                || !key.matches("[A-Za-z0-9._/-]+")) return null;
        return key;
    }
}
