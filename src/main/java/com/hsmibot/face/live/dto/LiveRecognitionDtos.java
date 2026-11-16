package com.hsmibot.face.live.dto;

import com.hsmibot.face.live.entity.FaceVisitor;
import com.hsmibot.face.live.entity.LiveRecognitionEvent;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.*;
import java.time.Instant;
import java.util.List;

public final class LiveRecognitionDtos {
    private LiveRecognitionDtos() {}

    @Schema(name = "FaceVisitorView")
    public record VisitorView(
            Long faceVisitorId,
            Long houseId,
            String displayName,
            String status,
            Instant validUntil,
            Instant createdAt,
            Instant revokedAt) {
        public static VisitorView of(FaceVisitor v) {
            return new VisitorView(v.getFaceVisitorId(), v.getHouse().getHouseId(), v.getDisplayName(),
                    v.getStatus(), v.getValidUntil(), v.getCreatedAt(), v.getRevokedAt());
        }
    }

    @Schema(name = "LiveRecognitionEventView")
    public record EventView(
            Long eventId,
            Long houseId,
            Long robotId,
            String status,
            String reason,
            String subjectKind,
            Long subjectId,
            String displayName,
            Double similarity,
            Instant capturedAt,
            Instant createdAt,
            boolean hasEvidence) {
        public static EventView of(LiveRecognitionEvent e) {
            return new EventView(e.getLiveRecognitionEventId(), e.getHouseId(), e.getRobotId(), e.getStatus(),
                    e.getReason(), e.getSubjectKind(), e.getSubjectId(), e.getDisplayName(), e.getSimilarity(),
                    e.getCapturedAt(), e.getCreatedAt(),
                    e.getEvidenceStorageKey() != null && !e.getEvidenceStorageKey().isBlank());
        }
    }

    @Schema(name = "LiveGalleryWorkerEntry")
    public record GalleryWorkerEntry(
            String subjectKind,
            Long subjectId,
            String displayName,
            String embeddingBase64) {}

    @Schema(name = "LiveGalleryWorkerResponse")
    public record GalleryWorkerResponse(
            String version,
            String modelFingerprint,
            List<GalleryWorkerEntry> entries) {}

    @Schema(name = "LiveRecognitionIngestResponse")
    public record IngestResponse(
            Long eventId,
            boolean duplicate,
            String status,
            Long alertId) {}
}
