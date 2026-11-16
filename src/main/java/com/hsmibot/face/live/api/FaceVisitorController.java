package com.hsmibot.face.live.api;

import com.hsmibot.common.api.ApiResponse;
import com.hsmibot.face.live.FaceVisitorService;
import com.hsmibot.face.live.dto.LiveRecognitionDtos.VisitorView;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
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
public class FaceVisitorController {
    private final FaceVisitorService service;
    public FaceVisitorController(FaceVisitorService service) { this.service = service; }
    private Long id(Jwt jwt) { return Long.valueOf(jwt.getSubject()); }

    @Operation(operationId = "listFaceVisitors")
    @GetMapping
    public ApiResponse<List<VisitorView>> list(@AuthenticationPrincipal Jwt jwt, @PathVariable Long houseId) {
        return ApiResponse.of(service.list(id(jwt), houseId));
    }

    @Operation(operationId = "registerFaceVisitor")
    @PostMapping(consumes = "multipart/form-data")
    public ResponseEntity<ApiResponse<VisitorView>> register(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable Long houseId,
            @RequestPart("displayName") String displayName,
            @RequestPart(value = "validUntil", required = false) String validUntil,
            @RequestPart("file") MultipartFile file) {
        Instant until = null;
        if (validUntil != null && !validUntil.isBlank()) {
            try { until = Instant.parse(validUntil.trim()); }
            catch (Exception e) { throw com.hsmibot.house.service.HouseAccess.error(400, "INVALID_REQUEST", "validUntil phải là Instant ISO-8601."); }
        }
        return ResponseEntity.status(201).body(ApiResponse.of(
                service.register(id(jwt), houseId, displayName, until, file)));
    }

    @Operation(operationId = "revokeFaceVisitor")
    @PostMapping("/{visitorId}/revoke")
    public ApiResponse<VisitorView> revoke(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable Long houseId,
            @PathVariable Long visitorId) {
        return ApiResponse.of(service.revoke(id(jwt), houseId, visitorId));
    }
}
