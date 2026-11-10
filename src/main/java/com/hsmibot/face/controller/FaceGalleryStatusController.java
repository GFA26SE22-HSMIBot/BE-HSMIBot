package com.hsmibot.face.controller;

import com.hsmibot.common.api.ApiError;
import com.hsmibot.face.dto.FaceGalleryDtos.SyncStatusResponse;
import com.hsmibot.face.service.FaceGallerySyncService;
import io.swagger.v3.oas.annotations.*;
import io.swagger.v3.oas.annotations.media.*;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController @RequiredArgsConstructor @Tag(name="House Management") @SecurityRequirement(name="bearerAuth")
@RequestMapping("/api/houses/{houseId}/face-gallery/sync-status")
public class FaceGalleryStatusController {
    private final FaceGallerySyncService service;
    @GetMapping
    @Operation(operationId="getHouseFaceGallerySyncStatus",summary="Xem trang thai dong bo anh nguoi nha tren cac Pi")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="200",description="Danh sach Robot thuoc House; rong neu chua co Robot. Chi membership ACTIVE, ADMIN khong bypass",content=@Content(mediaType="application/json",schema=@Schema(implementation=SyncStatusResponse.class),examples=@ExampleObject(value="{\"data\":[]}"))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="400",description="INVALID_REQUEST: House ID sai",content=@Content(schema=@Schema(implementation=ApiError.class))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="401",description="UNAUTHORIZED: chua dang nhap",content=@Content(schema=@Schema(implementation=ApiError.class))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="403",description="HOUSE_ACCESS_DENIED, ADMIN_HOUSE_ACCESS_DENIED, ACCOUNT_INACTIVE, EMAIL_NOT_VERIFIED",content=@Content(schema=@Schema(implementation=ApiError.class))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="404",description="HOUSE_NOT_FOUND",content=@Content(schema=@Schema(implementation=ApiError.class))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="409",description="FACE_GALLERY_TOO_LARGE",content=@Content(schema=@Schema(implementation=ApiError.class))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="503",description="FACE_STORAGE_UNAVAILABLE",content=@Content(schema=@Schema(implementation=ApiError.class)))})
    public ResponseEntity<SyncStatusResponse> status(
            @Parameter(hidden=true) @AuthenticationPrincipal Jwt jwt,
            @Parameter(description="House ID; OWNER hoac MEMBER ACTIVE",required=true,example="10") @PathVariable Long houseId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new SyncStatusResponse(service.status(Long.valueOf(jwt.getSubject()),houseId)));
    }
}
