package com.hsmibot.face.live.api;

import com.hsmibot.common.api.ApiError;
import com.hsmibot.common.api.ApiResponse;
import com.hsmibot.face.live.FaceVisitorService;
import com.hsmibot.face.live.dto.LiveRecognitionDtos.VisitorView;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import java.time.Instant;
import java.util.List;

@RestController
@RequestMapping(value = "/api/houses/{houseId}/visitors", produces = "application/json")
@Tag(name = "Face Visitors", description = "Đăng ký / hủy visitor cho nhận diện live stream")
@SecurityRequirement(name = "bearerAuth")
@io.swagger.v3.oas.annotations.responses.ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401", description = "UNAUTHORIZED",
                content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class),
                        examples = @ExampleObject(value = "{\"code\":\"UNAUTHORIZED\",\"message\":\"Vui lòng đăng nhập lại.\",\"fieldErrors\":{}}"))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "403", description = "FORBIDDEN",
                content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class),
                        examples = @ExampleObject(value = "{\"code\":\"FORBIDDEN\",\"message\":\"Bạn không có quyền truy cập.\",\"fieldErrors\":{}}")))
})
public class FaceVisitorController {
    private final FaceVisitorService service;
    public FaceVisitorController(FaceVisitorService service) { this.service = service; }
    private Long id(Jwt jwt) { return Long.valueOf(jwt.getSubject()); }

    @Operation(operationId = "listFaceVisitors", summary = "Danh sách visitor của House")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Visitors",
            content = @Content(mediaType = "application/json", schema = @Schema(implementation = VisitorListEnvelope.class),
                    examples = @ExampleObject(value = "{\"data\":[{\"faceVisitorId\":1,\"houseId\":10,\"displayName\":\"Courier\",\"status\":\"ACTIVE\",\"validUntil\":null,\"createdAt\":\"2026-11-16T09:00:00Z\",\"revokedAt\":null}]}")))
    @GetMapping
    public ApiResponse<List<VisitorView>> list(@AuthenticationPrincipal Jwt jwt, @PathVariable Long houseId) {
        return ApiResponse.of(service.list(id(jwt), houseId));
    }

    @Operation(operationId = "registerFaceVisitor", summary = "Đăng ký visitor từ ảnh khuôn mặt")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "201", description = "Visitor created",
            content = @Content(mediaType = "application/json", schema = @Schema(implementation = VisitorEnvelope.class),
                    examples = @ExampleObject(value = "{\"data\":{\"faceVisitorId\":1,\"houseId\":10,\"displayName\":\"Courier\",\"status\":\"ACTIVE\",\"validUntil\":null,\"createdAt\":\"2026-11-16T09:00:00Z\",\"revokedAt\":null}}")))
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400", description = "INVALID_REQUEST",
            content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class),
                    examples = @ExampleObject(value = "{\"code\":\"INVALID_REQUEST\",\"message\":\"validUntil phải là Instant ISO-8601.\",\"fieldErrors\":{}}")))
    @PostMapping(consumes = "multipart/form-data")
    public ResponseEntity<ApiResponse<VisitorView>> register(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable Long houseId,
            @RequestPart("displayName") String displayName,
            @RequestPart(value = "validUntil", required = false) String validUntil,
            @RequestPart("slot1") MultipartFile slot1,
            @RequestPart(value = "slot2", required = false) MultipartFile slot2,
            @RequestPart(value = "slot3", required = false) MultipartFile slot3,
            @RequestPart(value = "slot4", required = false) MultipartFile slot4,
            @RequestPart(value = "slot5", required = false) MultipartFile slot5) {
        Instant until = null;
        if (validUntil != null && !validUntil.isBlank()) {
            try { until = Instant.parse(validUntil.trim()); }
            catch (Exception e) { throw com.hsmibot.house.service.HouseAccess.error(400, "INVALID_REQUEST", "validUntil phải là Instant ISO-8601."); }
        }
        return ResponseEntity.status(201).body(ApiResponse.of(
                // A visitor needs slot1 only; slot2..5 are accepted for older clients that send all five.
                service.register(id(jwt), houseId, displayName, until,
                        java.util.Arrays.asList(slot1, slot2, slot3, slot4, slot5))));
    }

    @Operation(operationId = "revokeFaceVisitor", summary = "Thu hồi visitor khỏi gallery live")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Visitor revoked",
            content = @Content(mediaType = "application/json", schema = @Schema(implementation = VisitorEnvelope.class),
                    examples = @ExampleObject(value = "{\"data\":{\"faceVisitorId\":1,\"houseId\":10,\"displayName\":\"Courier\",\"status\":\"REVOKED\",\"validUntil\":null,\"createdAt\":\"2026-11-16T09:00:00Z\",\"revokedAt\":\"2026-11-16T10:00:00Z\"}}")))
    @PostMapping("/{visitorId}/revoke")
    public ApiResponse<VisitorView> revoke(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable Long houseId,
            @PathVariable Long visitorId) {
        return ApiResponse.of(service.revoke(id(jwt), houseId, visitorId));
    }

    @Schema(name = "FaceVisitorListEnvelope")
    public record VisitorListEnvelope(List<VisitorView> data) {}

    @Schema(name = "FaceVisitorEnvelope")
    public record VisitorEnvelope(VisitorView data) {}
}
