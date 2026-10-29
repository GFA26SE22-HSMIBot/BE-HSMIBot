package com.hsmibot.media.api;

import com.hsmibot.media.service.MediaService;
import org.springframework.web.bind.annotation.*;
import jakarta.validation.Valid;
import java.security.Principal;
import java.util.List;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.http.MediaType;
import com.hsmibot.common.security.CurrentAccountResolver;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;

@RestController
@RequestMapping("/api/media")
@Tag(name = "Alert, Media & History", description = "Metadata media liên kết với alert hoặc mission event.")
@SecurityRequirement(name = "bearerAuth")
@io.swagger.v3.oas.annotations.responses.ApiResponses({
 @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="401",description="Thiếu hoặc sai JWT",content=@Content(mediaType="application/json",schema=@Schema(implementation=com.hsmibot.common.api.ApiError.class),examples=@ExampleObject(value="{\"code\":\"UNAUTHORIZED\",\"message\":\"Vui lòng đăng nhập lại.\",\"fieldErrors\":{}}"))),
 @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="403",description="ADMIN bị chặn; cần membership ACTIVE, quyền OWNER khi ghi metadata/phân phối Alert, chính sách House cho MEMBER khi đọc",content=@Content(mediaType="application/json",schema=@Schema(implementation=com.hsmibot.common.api.ApiError.class),examples=@ExampleObject(value="{\"code\":\"HOUSE_POLICY_DENIED\",\"message\":\"Chính sách House không cho phép thao tác này.\",\"fieldErrors\":{}}")))
})
public class MediaController {
    private final MediaService service;
    private final com.hsmibot.media.service.MediaUploadService uploads;
    private final CurrentAccountResolver accounts;
    public MediaController(MediaService service, CurrentAccountResolver accounts, com.hsmibot.media.service.MediaUploadService uploads) { this.service = service; this.accounts = accounts; this.uploads = uploads; }
    @Operation(operationId = "listMediaByAlert", summary = "Liệt kê media của cảnh báo", description = "Yêu cầu Bearer JWT và quyền nhận alert. Chỉ trả metadata/reference, không kiểm tra file tồn tại và không tải file.")
    @ApiResponses({@ApiResponse(responseCode="200", description="Danh sách metadata", content=@Content(mediaType="application/json", schema=@Schema(implementation=MediaResponse.class), examples=@ExampleObject(value="{\"data\":[]}"))), @ApiResponse(responseCode="404", description="Không tìm thấy hoặc không có quyền", content=@Content(mediaType="application/json", schema=@Schema(implementation=com.hsmibot.common.api.ApiError.class), examples=@ExampleObject(value="{\"code\":\"NOT_FOUND\",\"message\":\"Alert not found\",\"fieldErrors\":{}}")))})
    @GetMapping("/alert/{alertId}") public List<MediaResponse> byAlert(@io.swagger.v3.oas.annotations.Parameter(hidden=true) Principal p, @io.swagger.v3.oas.annotations.Parameter(hidden=true) @RequestHeader(value="X-Account-Id", required=false) Long h, @PathVariable Long alertId) { return service.byAlert(accounts.resolve(p,h), alertId); }
    @Operation(operationId = "listMediaByEvent", summary = "Liệt kê media của mission event")
    @ApiResponses({@ApiResponse(responseCode="200", description="Danh sách metadata", content=@Content(mediaType="application/json", schema=@Schema(implementation=MediaResponse.class), examples=@ExampleObject(value="{\"data\":[]}"))), @ApiResponse(responseCode="404", description="Không tìm thấy hoặc không có quyền", content=@Content(mediaType="application/json", schema=@Schema(implementation=com.hsmibot.common.api.ApiError.class), examples=@ExampleObject(value="{\"code\":\"NOT_FOUND\",\"message\":\"Mission event not found\",\"fieldErrors\":{}}")))})
    @GetMapping("/event/{eventId}") public List<MediaResponse> byEvent(@io.swagger.v3.oas.annotations.Parameter(hidden=true) Principal p, @io.swagger.v3.oas.annotations.Parameter(hidden=true) @RequestHeader(value="X-Account-Id", required=false) Long h, @PathVariable Long eventId) { return service.byEvent(accounts.resolve(p,h), eventId); }
    @Operation(operationId = "createMediaMetadata", summary = "Tạo metadata media")
    @ApiResponses({@ApiResponse(responseCode="200", description="Metadata đã tạo", content=@Content(mediaType="application/json", schema=@Schema(implementation=MediaResponse.class), examples=@ExampleObject(value="{\"data\":{\"id\":1,\"mediaType\":\"IMAGE\"}}"))), @ApiResponse(responseCode="400", description="Dữ liệu không hợp lệ hoặc trùng reference", content=@Content(mediaType="application/json", schema=@Schema(implementation=com.hsmibot.common.api.ApiError.class), examples=@ExampleObject(value="{\"code\":\"INVALID_REQUEST\",\"message\":\"Exactly one alertId or missionEventId is required\",\"fieldErrors\":{}}"))), @ApiResponse(responseCode="404", description="Reference không tồn tại hoặc không có quyền", content=@Content(mediaType="application/json", schema=@Schema(implementation=com.hsmibot.common.api.ApiError.class), examples=@ExampleObject(value="{\"code\":\"NOT_FOUND\",\"message\":\"Alert not found\",\"fieldErrors\":{}}")))})
    @PostMapping public MediaResponse create(@io.swagger.v3.oas.annotations.Parameter(hidden=true) Principal p, @io.swagger.v3.oas.annotations.Parameter(hidden=true) @RequestHeader(value="X-Account-Id", required=false) Long h, @Valid @RequestBody MediaRequest request) { return service.create(accounts.resolve(p,h), request); }
    @Operation(operationId = "deleteMediaMetadata", summary = "Xóa metadata media")
    @ApiResponses({@ApiResponse(responseCode="204", description="Metadata đã xóa", content=@Content(mediaType="application/json", schema=@Schema(implementation=MediaResponse.class), examples=@ExampleObject(value="{\"data\":null}"))), @ApiResponse(responseCode="404", description="Không tìm thấy hoặc không có quyền", content=@Content(mediaType="application/json", schema=@Schema(implementation=com.hsmibot.common.api.ApiError.class), examples=@ExampleObject(value="{\"code\":\"NOT_FOUND\",\"message\":\"Media not found\",\"fieldErrors\":{}}")))})
    @DeleteMapping("/{id}") public void delete(@io.swagger.v3.oas.annotations.Parameter(hidden=true) Principal p, @io.swagger.v3.oas.annotations.Parameter(hidden=true) @RequestHeader(value="X-Account-Id", required=false) Long h, @PathVariable Long id) { service.delete(accounts.resolve(p,h), id); }
    @Operation(operationId="updateMediaUploadStatus",summary="Cập nhật trạng thái upload media",description="Chỉ cập nhật metadata trạng thái, không upload hoặc kiểm tra bytes. Cần quyền trên Alert/MissionEvent liên quan. Trạng thái hợp lệ PENDING, UPLOADING, AVAILABLE, FAILED, DELETED.")
    @ApiResponses({@ApiResponse(responseCode="200",description="Trạng thái đã cập nhật",content=@Content(mediaType="application/json",schema=@Schema(implementation=MediaResponse.class),examples=@ExampleObject(value="{\"data\":{\"id\":1,\"uploadStatus\":\"AVAILABLE\"}}"))),@ApiResponse(responseCode="400",description="Trạng thái hoặc transition không hợp lệ",content=@Content(mediaType="application/json",schema=@Schema(implementation=com.hsmibot.common.api.ApiError.class),examples=@ExampleObject(value="{\"code\":\"INVALID_REQUEST\",\"message\":\"Invalid upload status transition\",\"fieldErrors\":{}}")))})
    @PatchMapping("/{id}/upload-status") public MediaResponse uploadStatus(Principal p,@RequestHeader(value="X-Account-Id",required=false) Long h,@PathVariable Long id,@Valid @RequestBody MediaUploadStatusRequest req){return service.uploadStatus(accounts.resolve(p,h),id,req);}
    @Operation(operationId="downloadMediaContent",summary="Tải nội dung media")
    @ApiResponses({@ApiResponse(responseCode="200",description="Bytes media",content=@Content(mediaType="application/octet-stream",schema=@Schema(type="string",format="binary"))),@ApiResponse(responseCode="404",description="Không tồn tại, chưa AVAILABLE hoặc không có quyền",content=@Content(mediaType="application/json",schema=@Schema(implementation=com.hsmibot.common.api.ApiError.class),examples=@ExampleObject(value="{\"code\":\"NOT_FOUND\",\"message\":\"Media not found\",\"fieldErrors\":{}}")))})
    @GetMapping("/{id}/content") public ResponseEntity<byte[]> content(@io.swagger.v3.oas.annotations.Parameter(hidden=true) Principal p,@io.swagger.v3.oas.annotations.Parameter(hidden=true) @RequestHeader(value="X-Account-Id",required=false) Long h,@io.swagger.v3.oas.annotations.Parameter(description="Media ID AVAILABLE; cần membership ACTIVE và chính sách MEDIA cho MEMBER",required=true,example="7") @PathVariable Long id){var file=uploads.download(accounts.resolve(p,h),id);return ResponseEntity.ok().header(HttpHeaders.CONTENT_DISPOSITION,"inline").contentType(MediaType.parseMediaType(file.contentType())).body(file.bytes());}
    @Operation(operationId="createPrivateMediaDownloadUrl",summary="Cấp URL tải media private")
    @ApiResponses({@ApiResponse(responseCode="200",description="Signed URL",content=@Content(mediaType="application/json",schema=@Schema(implementation=MediaDownloadUrlResponse.class),examples=@ExampleObject(value="{\"url\":\"https://storage.example.test/signed/media\",\"expiresAt\":\"2026-10-29T12:00:00\"}"))),@ApiResponse(responseCode="404",description="Không tồn tại/chưa sẵn sàng/không có quyền",content=@Content(mediaType="application/json",schema=@Schema(implementation=com.hsmibot.common.api.ApiError.class),examples=@ExampleObject(value="{\"code\":\"NOT_FOUND\",\"message\":\"Media not found\",\"fieldErrors\":{}}")))})
    @GetMapping("/{id}/download-url") public MediaDownloadUrlResponse downloadUrl(@io.swagger.v3.oas.annotations.Parameter(hidden=true) Principal p,@io.swagger.v3.oas.annotations.Parameter(hidden=true) @RequestHeader(value="X-Account-Id",required=false) Long h,@io.swagger.v3.oas.annotations.Parameter(description="Media ID AVAILABLE; cần membership ACTIVE và chính sách MEDIA cho MEMBER",required=true,example="7") @PathVariable Long id,@io.swagger.v3.oas.annotations.Parameter(description="Thời hạn signed URL tính bằng giây; mặc định 300, tự giới hạn về 30..3600",schema=@Schema(defaultValue="300"),example="300") @RequestParam(defaultValue="300") int expiresIn){return uploads.downloadUrl(accounts.resolve(p,h),id,expiresIn);}
}
