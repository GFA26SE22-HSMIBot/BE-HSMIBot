package com.hsmibot.face.live.api;

import com.hsmibot.common.api.ApiError;
import com.hsmibot.common.api.ApiResponse;
import com.hsmibot.face.live.LiveRecognitionIngestService;
import com.hsmibot.face.live.dto.LiveRecognitionDtos.*;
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
import java.time.Instant;

@RestController
@RequestMapping("/api/gateway/robots/{robotId}/live-recognition")
@Tag(name = "Live Recognition Gateway", description = "AI-service-HSMIBot trên VPS: gallery embeddings + ingest kết quả live. Tách biệt FACE-04 Mission.")
@SecurityRequirements
@io.swagger.v3.oas.annotations.responses.ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401", description = "GATEWAY_UNAUTHORIZED",
                content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class),
                        examples = @ExampleObject(value = "{\"code\":\"GATEWAY_UNAUTHORIZED\",\"message\":\"Robot Gateway credential không hợp lệ.\",\"fieldErrors\":{}}"))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "ROBOT_NOT_FOUND",
                content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class),
                        examples = @ExampleObject(value = "{\"code\":\"ROBOT_NOT_FOUND\",\"message\":\"Robot not found.\",\"fieldErrors\":{}}")))
})
public class LiveRecognitionGatewayController {
    private final LiveRecognitionIngestService service;
    private final GatewayCredentials credentials;

    public LiveRecognitionGatewayController(LiveRecognitionIngestService service, GatewayCredentials credentials) {
        this.service = service;
        this.credentials = credentials;
    }

    @Operation(operationId = "getLiveRecognitionGallery", summary = "Gallery embeddings cho AI Worker")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "MEMBER + ACTIVE VISITOR embeddings",
            content = @Content(mediaType = "application/json", schema = @Schema(implementation = GalleryWorkerEnvelope.class),
                    examples = @ExampleObject(value = "{\"data\":{\"version\":\"abc\",\"modelFingerprint\":\"fp\",\"entries\":[]}}")))
    @GetMapping(value = "/gallery", produces = "application/json")
    public ApiResponse<GalleryWorkerResponse> gallery(
            @Parameter(description = "Provisioned Robot ID", required = true, example = "9") @PathVariable Long robotId,
            @Parameter(description = "Gateway shared secret", required = true)
            @RequestHeader(value = "X-Robot-Gateway-Key", required = false) String key) {
        credentials.validateKey(key);
        return ApiResponse.of(service.workerGallery(robotId));
    }

    @Operation(operationId = "ingestLiveRecognitionEvent", summary = "Nhận kết quả nhận diện + ảnh chứng cứ")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Ingested or duplicate",
            content = @Content(mediaType = "application/json", schema = @Schema(implementation = IngestEnvelope.class),
                    examples = @ExampleObject(value = "{\"data\":{\"eventId\":1,\"duplicate\":false,\"status\":\"KNOWN\",\"alertId\":null}}")))
    @PostMapping(value = "/events", consumes = MediaType.MULTIPART_FORM_DATA_VALUE, produces = "application/json")
    public ApiResponse<IngestResponse> ingest(
            @Parameter(description = "Provisioned Robot ID", required = true, example = "9") @PathVariable Long robotId,
            @Parameter(description = "Gateway shared secret", required = true)
            @RequestHeader(value = "X-Robot-Gateway-Key", required = false) String key,
            @RequestPart("eventKey") String eventKey,
            @RequestPart("status") String status,
            @RequestPart(value = "reason", required = false) String reason,
            @RequestPart(value = "subjectKind", required = false) String subjectKind,
            @RequestPart(value = "subjectId", required = false) String subjectId,
            @RequestPart(value = "displayName", required = false) String displayName,
            @RequestPart(value = "similarity", required = false) String similarity,
            @RequestPart(value = "margin", required = false) String margin,
            @RequestPart(value = "bboxJson", required = false) String bboxJson,
            @RequestPart(value = "modelFingerprint", required = false) String modelFingerprint,
            @RequestPart(value = "capturedAt", required = false) String capturedAt,
            @RequestPart(value = "evidence", required = false) MultipartFile evidence) {
        credentials.validateKey(key);
        return ApiResponse.of(service.ingest(robotId, eventKey, status, reason, subjectKind,
                parseLong(subjectId), displayName, parseDouble(similarity), parseDouble(margin),
                bboxJson, modelFingerprint, parseInstant(capturedAt), evidence));
    }

    @Schema(name = "LiveGalleryWorkerEnvelope")
    public record GalleryWorkerEnvelope(GalleryWorkerResponse data) {}

    @Schema(name = "LiveRecognitionIngestEnvelope")
    public record IngestEnvelope(IngestResponse data) {}

    private static Long parseLong(String v) {
        if (v == null || v.isBlank()) return null;
        try { return Long.valueOf(v.trim()); } catch (NumberFormatException e) { return null; }
    }
    private static Double parseDouble(String v) {
        if (v == null || v.isBlank()) return null;
        try { return Double.valueOf(v.trim()); } catch (NumberFormatException e) { return null; }
    }
    private static Instant parseInstant(String v) {
        if (v == null || v.isBlank()) return null;
        try { return Instant.parse(v.trim()); } catch (Exception e) { return null; }
    }
}
