package com.hsmibot.face.controller;

import com.hsmibot.common.api.ApiError;
import com.hsmibot.face.dto.FaceGalleryDtos.ManifestResponse;
import com.hsmibot.face.dto.FaceGalleryDtos.SyncReport;
import com.hsmibot.face.service.FaceGallerySyncService;
import com.hsmibot.workflow.service.GatewayCredentials;
import io.swagger.v3.oas.annotations.*;
import io.swagger.v3.oas.annotations.media.*;
import io.swagger.v3.oas.annotations.responses.*;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

@RestController @RequiredArgsConstructor
@RequestMapping("/api/gateway/robots/{robotId}/face-gallery")
@Tag(name="House Management") @SecurityRequirements
@ApiResponses({
    @ApiResponse(responseCode="400",description="INVALID_REQUEST: ID/version sai; version phai la SHA-256 lowercase",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"INVALID_REQUEST\",\"message\":\"Positive image ID and 64-character lowercase version required.\",\"fieldErrors\":{}}"))),
    @ApiResponse(responseCode="401",description="GATEWAY_UNAUTHORIZED: thieu/sai X-Robot-Gateway-Key",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"GATEWAY_UNAUTHORIZED\",\"message\":\"Robot Gateway credential không hợp lệ.\",\"fieldErrors\":{}}"))),
    @ApiResponse(responseCode="403",description="GATEWAY_ROBOT_MISMATCH: Robot khong khop mapping da provision",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"GATEWAY_ROBOT_MISMATCH\",\"message\":\"Robot is not mapped to this Gateway.\",\"fieldErrors\":{}}"))),
    @ApiResponse(responseCode="404",description="ROBOT_NOT_FOUND, HOUSE_NOT_FOUND hoac FACE_IMAGE_NOT_FOUND: resource ngoai scope hien tai",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"FACE_IMAGE_NOT_FOUND\",\"message\":\"Image is not in the active Robot gallery.\",\"fieldErrors\":{}}"))),
    @ApiResponse(responseCode="409",description="ROBOT_HOUSE_UNRESOLVED, HOUSE_INACTIVE, FACE_GALLERY_TOO_LARGE hoac FACE_GALLERY_CHANGED; tai lai manifest khi version doi",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"FACE_GALLERY_CHANGED\",\"message\":\"Gallery changed; fetch a new manifest.\",\"fieldErrors\":{}}"))),
    @ApiResponse(responseCode="503",description="FACE_STORAGE_UNAVAILABLE: khong doc duoc bang chung anh; khong tra snapshot thieu anh",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"FACE_STORAGE_UNAVAILABLE\",\"message\":\"Registered image evidence does not match storage.\",\"fieldErrors\":{}}")))
})
public class FaceGalleryGatewayController {
    private final FaceGallerySyncService service;
    private final GatewayCredentials credentials;
    @PostMapping(value="/sync-status",consumes=MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId="reportRobotFaceGallerySync",summary="Xac nhan gallery va embedding da ap dung tren Pi")
    @ApiResponse(responseCode="204",description="ACK version hien tai duoc luu; lap lai an toan, cap nhat heartbeat")
    public ResponseEntity<Void> report(
            @Parameter(description="Robot ID da provision",required=true) @PathVariable Long robotId,
            @Parameter(description="Credential Gateway",required=true) @RequestHeader(value="X-Robot-Gateway-Key",required=false) String key,
            @RequestBody SyncReport report) {
        credentials.validateKey(key);service.report(robotId,report);
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }
    @GetMapping(produces=MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId="getRobotFaceGalleryManifest",summary="Lay manifest anh nguoi nha de dong bo Pi")
    @ApiResponse(responseCode="200",description="Snapshot toi da 500 anh; khong co storage path/URL public/embedding",content=@Content(mediaType="application/json",schema=@Schema(implementation=ManifestResponse.class),examples=@ExampleObject(value="{\"data\":{\"schemaVersion\":1,\"robotId\":2,\"houseId\":10,\"version\":\"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa\",\"images\":[]}}")))
    public ResponseEntity<ManifestResponse> manifest(
            @Parameter(description="Robot ID da provision",required=true,example="2") @PathVariable Long robotId,
            @Parameter(description="Credential Gateway da provision",required=true) @RequestHeader(value="X-Robot-Gateway-Key",required=false) String key) {
        credentials.validateKey(key);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new ManifestResponse(service.manifest(robotId)));
    }
    @GetMapping("/images/{imageId}/content")
    @Operation(operationId="downloadRobotFaceGalleryImage",summary="Tai anh nguoi nha trong dung version gallery")
    @ApiResponse(responseCode="200",description="Bytes JPEG/PNG da chuan hoa; ETag la SHA-256, filename do Backend sinh; Cache-Control no-store",content={
        @Content(mediaType="image/jpeg",schema=@Schema(type="string",format="binary")),
        @Content(mediaType="image/png",schema=@Schema(type="string",format="binary"))})
    public ResponseEntity<byte[]> image(
            @Parameter(description="Robot ID da provision",required=true,example="2") @PathVariable Long robotId,
            @Parameter(description="Image ID trong manifest",required=true,example="7") @PathVariable Long imageId,
            @Parameter(description="Version SHA-256 tu manifest; thay doi tra 409",required=true) @RequestParam String version,
            @Parameter(description="Credential Gateway da provision",required=true) @RequestHeader(value="X-Robot-Gateway-Key",required=false) String key) {
        credentials.validateKey(key);var data=service.download(robotId,imageId,version);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.parseMediaType(data.contentType()))
            .contentLength(data.bytes().length).eTag(data.sha256())
            .header(HttpHeaders.CONTENT_DISPOSITION,ContentDisposition.attachment().filename(data.fileName()).build().toString()).body(data.bytes());
    }
}
