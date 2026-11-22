package com.hsmibot.fire.live.api;

import com.hsmibot.common.api.ApiError;
import com.hsmibot.common.api.ApiResponse;
import com.hsmibot.fire.live.LiveFireIngestService;
import com.hsmibot.fire.live.dto.LiveFireDtos.EventView;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import java.util.List;

@RestController
@RequestMapping(value = "/api/houses/{houseId}/live-fire", produces = "application/json")
@Tag(name = "Live Fire", description = "Sự kiện phát hiện cháy realtime từ AI Worker trên camera robot")
@SecurityRequirement(name = "bearerAuth")
@io.swagger.v3.oas.annotations.responses.ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401", description = "UNAUTHORIZED",
                content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class),
                        examples = @ExampleObject(value = "{\"code\":\"UNAUTHORIZED\",\"message\":\"Vui lòng đăng nhập lại.\",\"fieldErrors\":{}}"))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "403", description = "FORBIDDEN",
                content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class),
                        examples = @ExampleObject(value = "{\"code\":\"FORBIDDEN\",\"message\":\"Bạn không có quyền truy cập.\",\"fieldErrors\":{}}")))
})
public class LiveFireController {
    private final LiveFireIngestService service;

    public LiveFireController(LiveFireIngestService service) {
        this.service = service;
    }

    private Long id(Jwt jwt) {
        return Long.valueOf(jwt.getSubject());
    }

    @Operation(operationId = "listLiveFireEvents", summary = "Danh sách sự kiện phát hiện cháy live gần nhất")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Events newest-first",
            content = @Content(mediaType = "application/json", schema = @Schema(implementation = EventListEnvelope.class),
                    examples = @ExampleObject(value = "{\"data\":[{\"eventId\":1,\"houseId\":10,\"robotId\":9,\"eventKey\":\"abc\",\"label\":\"fire\",\"confidence\":0.92,\"capturedAt\":\"2026-11-22T10:00:00Z\",\"createdAt\":\"2026-11-22T10:00:01Z\",\"hasEvidence\":true}]}")))
    @GetMapping("/events")
    public ApiResponse<List<EventView>> list(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable Long houseId,
            @RequestParam(defaultValue = "20") int limit) {
        return ApiResponse.of(service.list(id(jwt), houseId, limit));
    }

    @Operation(operationId = "downloadLiveFireEvidence", summary = "Tải ảnh chứng cứ của sự kiện phát hiện cháy")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "JPEG/PNG evidence bytes",
            content = @Content(mediaType = "image/jpeg", schema = @Schema(type = "string", format = "binary")))
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "EVENT_NOT_FOUND",
            content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class),
                    examples = @ExampleObject(value = "{\"code\":\"EVENT_NOT_FOUND\",\"message\":\"Event not found.\",\"fieldErrors\":{}}")))
    @GetMapping(value = "/events/{eventId}/evidence", produces = {MediaType.IMAGE_JPEG_VALUE, MediaType.IMAGE_PNG_VALUE})
    public ResponseEntity<byte[]> evidence(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable Long houseId,
            @PathVariable Long eventId) {
        byte[] bytes = service.evidence(id(jwt), houseId, eventId);
        String type = service.evidenceContentType(id(jwt), houseId, eventId);
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(type == null ? "image/jpeg" : type))
                .header("Cache-Control", "no-store")
                .header("X-Content-Type-Options", "nosniff")
                .body(bytes);
    }

    @Schema(name = "LiveFireEventListEnvelope")
    public record EventListEnvelope(List<EventView> data) {}
}