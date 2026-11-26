package com.hsmibot.fire.live.dto;

import com.hsmibot.fire.live.entity.LiveFireEvent;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.Instant;
import java.util.List;

public final class LiveFireDtos {
    private LiveFireDtos() {}

    @Schema(name = "LiveFireEventView")
    public record EventView(
            Long eventId,
            Long houseId,
            Long robotId,
            String eventKey,
            String label,
            Double confidence,
            String modelVersion,
            Integer latencyMs,
            Instant capturedAt,
            Instant detectedAt,
            Instant createdAt,
            Long alertId,
            boolean hasEvidence,
            String episodeId,
            String lifecycle,
            String frameId,
            Long thumbnailMediaId) {
        public static EventView of(LiveFireEvent e) {
            return new EventView(e.getLiveFireEventId(), e.getHouseId(), e.getRobotId(), e.getEventKey(),
                    e.getLabel(), e.getConfidence(), e.getModelVersion(), e.getLatencyMs(),
                    e.getCapturedAt(), e.getDetectedAt(), e.getCreatedAt(), e.getAlertId(),
                    e.getMediaId() != null, e.getEpisodeId(), e.getLifecycle(), e.getFrameId(),
                    e.getThumbnailMediaId());
        }
    }

    @Schema(name = "LiveFireIngestResponse")
    public record IngestResponse(Long eventId, boolean duplicate, String label, Long alertId, String lifecycle) {
        public IngestResponse(Long eventId, boolean duplicate, String label, Long alertId) {
            this(eventId, duplicate, label, alertId, null);
        }
    }

    @Schema(name = "LiveFireTrack")
    public record TrackItem(
            @NotBlank @Size(max = 64) String trackId,
            @NotBlank @Size(max = 32) String label,
            @NotNull Integer classId,
            @NotNull @DecimalMin("0") @DecimalMax("1") Double confidence,
            @NotNull @Size(min = 4, max = 4) List<@NotNull Double> bbox) {}

    @Schema(name = "LiveFireTrackBatch")
    public record TrackBatch(
            @NotNull Instant capturedAt,
            @NotBlank @Size(max = 64) String frameId,
            @Size(max = 128) String modelVersion,
            Integer latencyMs,
            @NotNull @Size(max = 20) List<@NotNull @Valid TrackItem> tracks,
            @Size(max = 16) String lifecycle,
            @Size(max = 64) String episodeId,
            Integer srcWidth,
            Integer srcHeight,
            Integer tensorWidth,
            Integer tensorHeight,
            @Size(max = 16) String inputMode) {
        /** Back-compat compact constructor for older callers. */
        public TrackBatch(Instant capturedAt, String frameId, String modelVersion, Integer latencyMs,
                List<TrackItem> tracks) {
            this(capturedAt, frameId, modelVersion, latencyMs, tracks, null, null, null, null, null, null, null);
        }
    }

    @Schema(name = "LiveFireTrackRelayResponse")
    public record TrackRelayResponse(int acceptedTracks, Instant relayedAt, boolean sensorHint) {
        public TrackRelayResponse(int acceptedTracks, Instant relayedAt) {
            this(acceptedTracks, relayedAt, false);
        }
    }

    @Schema(name = "LiveFireLifecycleUpdate")
    public record LifecycleUpdate(
            @NotBlank @Size(max = 64) String episodeId,
            @NotBlank @Size(max = 16) String lifecycle,
            @Size(max = 32) String label,
            Double confidence) {}
}
