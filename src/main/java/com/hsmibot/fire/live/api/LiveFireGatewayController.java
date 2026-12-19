package com.hsmibot.fire.live.api;

import com.hsmibot.common.api.ApiError;
import com.hsmibot.common.api.ApiResponse;
import com.hsmibot.fire.live.LiveFireIngestService;
import com.hsmibot.fire.live.dto.LiveFireDtos.*;
import com.hsmibot.workflow.service.GatewayCredentials;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import jakarta.validation.Valid;
import java.time.Instant;

@RestController
@RequestMapping("/api/gateway/robots/{robotId}/live-fire")
@Tag(name = "Live Fire Gateway", description = "AI-service-HSMIBot trên VPS: ingest phát hiện cháy/khói realtime từ camera robot.")
@SecurityRequirements
@io.swagger.v3.oas.annotations.responses.ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401", description = "GATEWAY_UNAUTHORIZED",
                content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class),
                        examples = @ExampleObject(value = "{\"code\":\"GATEWAY_UNAUTHORIZED\",\"message\":\"Robot Gateway credential không hợp lệ.\",\"fieldErrors\":{}}"))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "ROBOT_NOT_FOUND",
                content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class),
                        examples = @ExampleObject(value = "{\"code\":\"ROBOT_NOT_FOUND\",\"message\":\"Robot not found.\",\"fieldErrors\":{}}")))
})
public class LiveFireGatewayController {
    private final LiveFireIngestService service;
    private final GatewayCredentials credentials;

    public LiveFireGatewayController(LiveFireIngestService service, GatewayCredentials credentials) {
        this.service = service;
        this.credentials = credentials;
    }

    @Operation(operationId = "relayLiveFireTracks",
            summary = "Relay metadata phát hiện cháy/khói tới FE; không ghi DB/ảnh/Alert")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Track batch relayed over STOMP",
            content = @Content(mediaType = "application/json", schema = @Schema(implementation = TrackRelayEnvelope.class),
                    examples = @ExampleObject(value = "{\"data\":{\"acceptedTracks\":1,\"relayedAt\":\"2026-11-22T05:00:00Z\",\"sensorHint\":false}}")))
    @PostMapping(value = "/tracks", consumes = MediaType.APPLICATION_JSON_VALUE, produces = "application/json")
    public ApiResponse<TrackRelayResponse> tracks(
            @Parameter(description = "Provisioned Robot ID", required = true) @PathVariable Long robotId,
            @Parameter(description = "Gateway shared secret", required = true)
            @RequestHeader(value = "X-Robot-Gateway-Key", required = false) String key,
            @Valid @RequestBody TrackBatch batch) {
        credentials.validateKey(key);
        return ApiResponse.of(service.relayTracks(robotId, batch));
    }

    @Operation(operationId = "updateLiveFireLifecycle", summary = "Cập nhật lifecycle episode (RESOLVED/…)")
    @PostMapping(value = "/lifecycle", consumes = MediaType.APPLICATION_JSON_VALUE, produces = "application/json")
    public ApiResponse<TrackRelayResponse> lifecycle(
            @PathVariable Long robotId,
            @RequestHeader(value = "X-Robot-Gateway-Key", required = false) String key,
            @Valid @RequestBody LifecycleUpdate update) {
        credentials.validateKey(key);
        service.updateLifecycle(robotId, update);
        return ApiResponse.of(new TrackRelayResponse(0, Instant.now(), false));
    }

    @Operation(operationId = "ingestLiveFireEvent", summary = "Nhận sự kiện phát hiện cháy/khói + bằng chứng")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Ingested or duplicate",
            content = @Content(mediaType = "application/json", schema = @Schema(implementation = IngestEnvelope.class),
                    examples = @ExampleObject(value = "{\"data\":{\"eventId\":1,\"duplicate\":false,\"label\":\"fire\",\"alertId\":42,\"lifecycle\":\"CONFIRMED\"}}")))
    @PostMapping(value = "/events", consumes = MediaType.MULTIPART_FORM_DATA_VALUE, produces = "application/json")
    public ApiResponse<IngestResponse> ingest(
            @Parameter(description = "Provisioned Robot ID", required = true, example = "9") @PathVariable Long robotId,
            @Parameter(description = "Gateway shared secret", required = true)
            @RequestHeader(value = "X-Robot-Gateway-Key", required = false) String key,
            @RequestPart(value = "eventKey", required = false) String eventKey,
            @Parameter(description = "Stable client event ID; eventKey is its legacy alias")
            @RequestPart(value = "eventId", required = false) String eventId,
            @RequestPart("label") String label,
            @RequestPart("confidence") String confidence,
            @RequestPart(value = "bboxJson", required = false) String bboxJson,
            @RequestPart(value = "detectionsJson", required = false) String detectionsJson,
            @RequestPart(value = "modelVersion", required = false) String modelVersion,
            @RequestPart(value = "latencyMs", required = false) String latencyMs,
            @RequestPart(value = "capturedAt", required = false) String capturedAt,
            @RequestPart(value = "detectedAt", required = false) String detectedAt,
            @RequestPart(value = "frameId", required = false) String frameId,
            @RequestPart(value = "episodeId", required = false) String episodeId,
            @RequestPart(value = "lifecycle", required = false) String lifecycle,
            @RequestPart(value = "srcWidth", required = false) String srcWidth,
            @RequestPart(value = "srcHeight", required = false) String srcHeight,
            @RequestPart(value = "tensorWidth", required = false) String tensorWidth,
            @RequestPart(value = "tensorHeight", required = false) String tensorHeight,
            @RequestPart(value = "inputMode", required = false) String inputMode,
            @RequestPart(value = "evidence", required = false) MultipartFile evidence,
            @RequestPart(value = "thumbnail", required = false) MultipartFile thumbnail) {
        credentials.validateKey(key);
        if (eventId != null && !eventId.isBlank()) {
            if (eventKey != null && !eventKey.isBlank() && !eventId.trim().equals(eventKey.trim())) {
                throw com.hsmibot.house.service.HouseAccess.error(400, "INVALID_REQUEST", "eventId và eventKey không khớp.");
            }
            eventKey = eventId;
        }
        long started = System.nanoTime();
        var result = service.ingest(robotId, eventKey, label, parseDouble(confidence),
                bboxJson, detectionsJson, modelVersion, parseInteger(latencyMs), parseInstant(capturedAt),
                parseInstant(detectedAt), frameId, episodeId, lifecycle,
                parseInteger(srcWidth), parseInteger(srcHeight), parseInteger(tensorWidth), parseInteger(tensorHeight),
                inputMode, evidence, thumbnail);
        org.slf4j.LoggerFactory.getLogger(LiveFireGatewayController.class).info(
                "FIRE_HTTP_READY eventKey={} eventId={} alertId={} elapsedMs={}", eventKey,
                result.eventId(), result.alertId(), (System.nanoTime() - started) / 1_000_000);
        return ApiResponse.of(result);
    }

    @Operation(operationId = "attachLiveFireVideo",
            summary = "Gắn MP4 bất đồng bộ vào sự kiện đã ingest JPEG-first (không tạo alert mới)")
    @PostMapping(value = "/events/video", consumes = MediaType.MULTIPART_FORM_DATA_VALUE, produces = "application/json")
    public ApiResponse<IngestResponse> attachVideo(
            @PathVariable Long robotId,
            @RequestHeader(value = "X-Robot-Gateway-Key", required = false) String key,
            @RequestPart(value = "eventKey", required = false) String eventKey,
            @RequestPart(value = "eventId", required = false) String eventId,
            @RequestPart("evidence") MultipartFile evidence) {
        credentials.validateKey(key);
        Long id = null;
        if (eventId != null && !eventId.isBlank()) {
            try { id = Long.valueOf(eventId.trim()); } catch (NumberFormatException ignored) { id = null; }
        }
        return ApiResponse.of(service.attachVideo(robotId, eventKey, id, evidence));
    }

    @Schema(name = "LiveFireIngestEnvelope")
    public record IngestEnvelope(IngestResponse data) {}

    @Schema(name = "LiveFireTrackRelayEnvelope")
    public record TrackRelayEnvelope(TrackRelayResponse data) {}

    private static Double parseDouble(String v) {
        if (v == null || v.isBlank()) return null;
        try { return Double.valueOf(v.trim()); } catch (NumberFormatException e) { return null; }
    }

    private static Integer parseInteger(String v) {
        if (v == null || v.isBlank()) return null;
        try { return Integer.valueOf(v.trim()); } catch (NumberFormatException e) { return null; }
    }

    private static Instant parseInstant(String v) {
        if (v == null || v.isBlank()) return null;
        try { return Instant.parse(v.trim()); } catch (Exception e) { return null; }
    }
}
