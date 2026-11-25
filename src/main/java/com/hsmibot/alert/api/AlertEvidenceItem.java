package com.hsmibot.alert.api;

import com.hsmibot.alert.entity.AlertEvidence;
import com.hsmibot.media.entity.Media;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDateTime;

@Schema(description = "Thông tin bằng chứng media liên kết với cảnh báo.")
public record AlertEvidenceItem(
        @Schema(example = "101") Long mediaId,
        @Schema(example = "IMAGE") String mediaType,
        @Schema(example = "PRIMARY") String evidenceRole,
        @Schema(example = "0") Integer sortOrder,
        @Schema(example = "image/jpeg") String contentType,
        @Schema(example = "48210") Long fileSizeBytes,
        @Schema(example = "/api/media/101/thumbnail") String thumbnailUrl,
        @Schema(example = "/api/media/101/content") String contentUrl,
        @Schema(example = "2026-11-22T10:15:28Z") LocalDateTime capturedAt,
        @Schema(example = "PENDING", allowableValues = {"PENDING", "UPLOADING", "AVAILABLE", "FAILED", "MISSING", "DELETED"})
        String uploadStatus
) {
    public static AlertEvidenceItem from(AlertEvidence ae) {
        if (ae == null || ae.getMedia() == null) return null;
        Media m = ae.getMedia();
        Long id = m.getMediaId();
        boolean isImage = "IMAGE".equalsIgnoreCase(m.getMediaType());
        boolean ready = "AVAILABLE".equalsIgnoreCase(m.getUploadStatus());
        String thumb = isImage && ready ? "/api/media/" + id + "/thumbnail" : null;
        String content = ready ? "/api/media/" + id + "/content" : null;
        return new AlertEvidenceItem(
                id,
                m.getMediaType(),
                ae.getEvidenceRole(),
                ae.getSortOrder(),
                m.getMimeType(),
                m.getFileSize(),
                thumb,
                content,
                m.getCapturedAt() != null ? m.getCapturedAt() : m.getCreatedAt(),
                m.getUploadStatus() == null ? "PENDING" : m.getUploadStatus()
        );
    }
}
