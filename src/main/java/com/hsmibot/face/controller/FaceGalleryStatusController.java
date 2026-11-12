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
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="400",description="INVALID_REQUEST: House ID sai",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"INVALID_REQUEST\",\"message\":\"ID phải là số dương.\",\"fieldErrors\":{}}"))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="401",description="UNAUTHORIZED: chua dang nhap",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"UNAUTHORIZED\",\"message\":\"Vui lòng đăng nhập lại.\",\"fieldErrors\":{}}"))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="403",description="HOUSE_ACCESS_DENIED, ADMIN_HOUSE_ACCESS_DENIED, ACCOUNT_INACTIVE, EMAIL_NOT_VERIFIED",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"HOUSE_ACCESS_DENIED\",\"message\":\"Bạn không có quyền truy cập nhà này.\",\"fieldErrors\":{}}"))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="404",description="HOUSE_NOT_FOUND",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"HOUSE_NOT_FOUND\",\"message\":\"Không tìm thấy nhà.\",\"fieldErrors\":{}}"))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="409",description="FACE_GALLERY_TOO_LARGE",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"FACE_GALLERY_TOO_LARGE\",\"message\":\"Gallery exceeds the bounded snapshot limit of 500 images.\",\"fieldErrors\":{}}"))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="503",description="FACE_STORAGE_UNAVAILABLE",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"FACE_STORAGE_UNAVAILABLE\",\"message\":\"Registered image evidence does not match storage.\",\"fieldErrors\":{}}")))})
    public ResponseEntity<SyncStatusResponse> status(
            @Parameter(hidden=true) @AuthenticationPrincipal Jwt jwt,
            @Parameter(description="House ID; OWNER hoac MEMBER ACTIVE",required=true,example="10") @PathVariable Long houseId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new SyncStatusResponse(service.status(Long.valueOf(jwt.getSubject()),houseId)));
    }
}
