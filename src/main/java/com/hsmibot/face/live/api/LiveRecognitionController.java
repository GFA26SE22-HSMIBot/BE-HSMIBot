package com.hsmibot.face.live.api;

import com.hsmibot.common.api.ApiResponse;
import com.hsmibot.face.live.LiveRecognitionIngestService;
import com.hsmibot.face.live.dto.LiveRecognitionDtos.EventView;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import java.util.List;

@RestController
@RequestMapping(value = "/api/houses/{houseId}/live-recognition", produces = "application/json")
@Tag(name = "Live Recognition", description = "Sự kiện nhận diện continuous từ AI Worker (không phải Mission)")
@SecurityRequirement(name = "bearerAuth")
public class LiveRecognitionController {
    private final LiveRecognitionIngestService service;
    public LiveRecognitionController(LiveRecognitionIngestService service) { this.service = service; }
    private Long id(Jwt jwt) { return Long.valueOf(jwt.getSubject()); }

    @Operation(operationId = "listLiveRecognitionEvents")
    @GetMapping("/events")
    public ApiResponse<List<EventView>> list(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable Long houseId,
            @RequestParam(defaultValue = "20") int limit) {
        return ApiResponse.of(service.list(id(jwt), houseId, limit));
    }

    @Operation(operationId = "downloadLiveRecognitionEvidence")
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
}
