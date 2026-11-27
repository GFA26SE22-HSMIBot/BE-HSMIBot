package com.hsmibot.face.live.dto;

import com.hsmibot.face.live.entity.FaceVisitor;
import com.hsmibot.face.live.entity.LiveRecognitionEvent;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.*;
import jakarta.validation.Valid;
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
            Instant createdAt,
            Instant revokedAt) {
        public static VisitorView of(FaceVisitor v) {
            return new VisitorView(v.getFaceVisitorId(), v.getHouse().getHouseId(), v.getDisplayName(),
                    v.getStatus(), v.getCreatedAt(), v.getRevokedAt());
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
            Long episodeId,
            String trackId,
            Instant capturedAt,
            Instant createdAt,
            boolean hasEvidence) {
        public static EventView of(LiveRecognitionEvent e) {
            return new EventView(e.getLiveRecognitionEventId(), e.getHouseId(), e.getRobotId(), e.getStatus(),
                    e.getReason(), e.getSubjectKind(), e.getSubjectId(), e.getDisplayName(), e.getSimilarity(),
                    e.getLiveRecognitionEpisodeId(), e.getCameraTrackId(),
                    e.getCapturedAt(), e.getCreatedAt(),
                    (e.getEvidenceStorageKey() != null && !e.getEvidenceStorageKey().isBlank()) || e.getMediaId() != null);
        }
    }

    @Schema(name = "LiveGalleryWorkerEntry")
    public record GalleryWorkerEntry(
            String subjectKind,
            Long subjectId,
            String displayName,
            String embeddingBase64,
            Instant validUntil) {}

    @Schema(name = "LiveGalleryWorkerResponse")
    public record GalleryWorkerResponse(
            Long robotId,
            Long houseId,
            String version,
            String modelFingerprint,
            List<GalleryWorkerEntry> entries,
            /** READY | REBUILDING | UNAVAILABLE — empty house with READY is valid zero-entry gallery. */
            String readiness,
            int memberImagesExpected,
            int memberEmbeddingsReady,
            int visitorsExpected,
            int visitorEmbeddingsReady) {
        public GalleryWorkerResponse(Long robotId, Long houseId, String version, String modelFingerprint,
                List<GalleryWorkerEntry> entries) {
            this(robotId, houseId, version, modelFingerprint, entries, "READY", 0, 0, 0, 0);
        }
    }

    @Schema(name = "LiveRecognitionTrack")
    public record TrackView(
            @NotBlank @Size(max = 64) String trackId,
            @NotBlank @Pattern(regexp = "KNOWN|VISITOR|UNKNOWN|UNVERIFIED") String status,
            @Size(max = 64) String reason,
            @Size(max = 16) String subjectKind,
            Long subjectId,
            @Size(max = 120) String displayName,
            Double similarity,
            Double margin,
            @NotNull @Size(min = 4, max = 4) List<@NotNull Double> bbox,
            @Min(0) @Max(1) double quality) {}

    @Schema(name = "LiveRecognitionTrackBatch")
    public record TrackBatch(
            @NotNull Instant capturedAt,
            @NotBlank @Size(max = 64) String frameId,
            @NotBlank @Size(max = 64) String galleryVersion,
            @NotBlank @Size(max = 64) String modelFingerprint,
            @NotNull @Size(max = 20) List<@NotNull @Valid TrackView> tracks) {}

    @Schema(name = "LiveRecognitionTrackRelayResponse")
    public record TrackRelayResponse(int acceptedTracks, Instant relayedAt) {}

    @Schema(name = "LiveRecognitionPresence")
    public record PresenceView(
            @NotBlank @Size(max = 64) String trackId,
            @NotNull Instant observedAt) {}

    @Schema(name = "LiveRecognitionPresenceBatch")
    public record PresenceBatch(
            @NotNull @Size(max = 20) List<@NotNull @Valid PresenceView> tracks) {}

    @Schema(name = "LiveRecognitionIngestResponse")
    public record IngestResponse(
            Long eventId,
            boolean duplicate,
            String status,
            Long alertId) {}
}
