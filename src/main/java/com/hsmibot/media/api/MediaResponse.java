package com.hsmibot.media.api;

import com.hsmibot.media.entity.Media;
import java.time.LocalDateTime;
import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "Metadata media và reference lưu trữ; record không chứng minh file tồn tại.")
public record MediaResponse(Long id, String mediaType, String fileName, String mimeType, Long fileSize,
                            String filePath, String thumbnailPath, Integer duration, Long alertId,
                            Long missionEventId, LocalDateTime capturedAt, LocalDateTime createdAt) {
    public static MediaResponse from(Media m) { return new MediaResponse(m.getMediaId(), m.getMediaType(), m.getFileName(),
            m.getMimeType(), m.getFileSize(), m.getFilePath(), m.getThumbnailPath(), m.getDuration(),
            m.getAlert() == null ? null : m.getAlert().getAlertId(),
            m.getMissionEvent() == null ? null : m.getMissionEvent().getMissionEventId(), m.getCapturedAt(), m.getCreatedAt()); }
}
