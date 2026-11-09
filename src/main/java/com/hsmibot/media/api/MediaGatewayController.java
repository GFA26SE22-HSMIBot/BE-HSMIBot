package com.hsmibot.media.api;

import com.hsmibot.common.api.ApiResponse;
import com.hsmibot.common.api.ApiError;
import com.hsmibot.media.service.DurableMediaUploadService;
import com.hsmibot.media.service.MediaUploadAdmission;
import com.hsmibot.media.service.UploadAttemptContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.MediaType;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping(value = "/api/gateway", produces = "application/json")
@Tag(name = "Alert, Media & History")
@SecurityRequirements
public class MediaGatewayController {
    private final DurableMediaUploadService uploads;

    public MediaGatewayController(DurableMediaUploadService uploads) {
        this.uploads = uploads;
    }

    @Schema(description = "Kết quả upload; data.uploadStatus=AVAILABLE khi bytes đã được lưu.")
    public record UploadResponse(@Schema(requiredMode = Schema.RequiredMode.REQUIRED) MediaResponse data) {}

    @Operation(operationId = "uploadRobotMedia", summary = "Upload media từ Robot Gateway")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="200", description="Đã lưu hoặc retry media AVAILABLE; không ghi đè file đã hoàn tất", content=@Content(schema=@Schema(implementation=UploadResponse.class), examples=@ExampleObject(value="{\"data\":{\"id\":7,\"mediaType\":\"IMAGE\",\"fileName\":\"capture.jpg\",\"mimeType\":\"image/jpeg\",\"fileSize\":48211,\"missionEventId\":11,\"uploadStatus\":\"AVAILABLE\",\"objectKey\":\"media/house-3/robot-2/event-11/media-7/capture.jpg\",\"uploadAttempt\":1}}"))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="400", description="Thiếu file, sai ID; MEDIA_FILE_INVALID (file rỗng hoặc vượt cấu hình), MEDIA_TYPE_MISMATCH", content=@Content(schema=@Schema(implementation=ApiError.class), examples=@ExampleObject(value="{\"code\":\"MEDIA_TYPE_MISMATCH\",\"message\":\"MIME type không phù hợp với mediaType.\",\"fieldErrors\":{}}"))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="401", description="Thiếu/sai shared key hoặc Backend chưa cấu hình gateway key", content=@Content(schema=@Schema(implementation=ApiError.class), examples=@ExampleObject(value="{\"code\":\"GATEWAY_UNAUTHORIZED\",\"message\":\"Robot Gateway credential không hợp lệ.\",\"fieldErrors\":{}}"))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="403", description="MEDIA_ROBOT_MISMATCH hoặc MEDIA_ASSOCIATION_INVALID: không xác định đúng robot/House của media", content=@Content(schema=@Schema(implementation=ApiError.class), examples=@ExampleObject(value="{\"code\":\"MEDIA_ROBOT_MISMATCH\",\"message\":\"Media không thuộc robot này.\",\"fieldErrors\":{}}"))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="404", description="Media chưa được đặt trước hoặc không tồn tại", content=@Content(schema=@Schema(implementation=ApiError.class), examples=@ExampleObject(value="{\"code\":\"NOT_FOUND\",\"message\":\"Media not found\",\"fieldErrors\":{}}"))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="409", description="CAPTURE_NOT_LOCAL_READY, CAPTURE_CONTENT_MISMATCH, stale attempt or operation conflict", content=@Content(schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"CAPTURE_CONTENT_MISMATCH\",\"message\":\"File does not match the Pi manifest.\",\"fieldErrors\":{}}"))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="429", description="UPLOAD_CONCURRENCY_LIMIT", content=@Content(schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"UPLOAD_CONCURRENCY_LIMIT\",\"message\":\"Too many uploads.\",\"fieldErrors\":{}}"))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="503", description="MEDIA_UPLOAD_RECOVERY_PENDING or MEDIA_UPLOAD_ADMISSION_MISSING", content=@Content(schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"MEDIA_UPLOAD_RECOVERY_PENDING\",\"message\":\"Storage recovery pending.\",\"fieldErrors\":{}}"))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="507", description="MEDIA_QUOTA_UNAVAILABLE", content=@Content(schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"MEDIA_QUOTA_UNAVAILABLE\",\"message\":\"Insufficient quota.\",\"fieldErrors\":{}}"))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="413", description="Vượt giới hạn multipart của server: mặc định 25 MiB/file, 27 MB/request", content=@Content(schema=@Schema(implementation=ApiError.class), examples=@ExampleObject(value="{\"code\":\"FILE_TOO_LARGE\",\"message\":\"Media tối đa 26.214.400 byte.\",\"fieldErrors\":{}}"))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="415", description="Request không phải multipart/form-data", content=@Content(schema=@Schema(implementation=ApiError.class), examples=@ExampleObject(value="{\"code\":\"UNSUPPORTED_MEDIA_TYPE\",\"message\":\"Content-Type không được hỗ trợ.\",\"fieldErrors\":{}}"))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="502", description="MEDIA_STORAGE_UPLOAD_FAILED; retry cùng mediaId/file sau khi ledger đã xử lý attempt lỗi", content=@Content(schema=@Schema(implementation=ApiError.class), examples=@ExampleObject(value="{\"code\":\"MEDIA_STORAGE_UPLOAD_FAILED\",\"message\":\"Không thể lưu media vào VPS storage.\",\"fieldErrors\":{}}")))
    })
    @PostMapping(value = "/robots/{robotId}/media/{mediaId}/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ApiResponse<MediaResponse> upload(
            @Parameter(description="ID database Robot của capture độc lập hoặc MissionEvent/Alert; không phải wire ID", required=true, example="2") @PathVariable Long robotId,
            @Parameter(description="Media ID Backend đã đặt trước; capture độc lập cần LOCAL_READY; retry cùng ID/file", required=true, example="7") @PathVariable Long mediaId,
            @Parameter(description="File bắt buộc, không rỗng, tối đa 26.214.400 byte mặc định. IMAGE: JPEG/PNG/WebP; VIDEO: MP4/WebM/QuickTime. Mission gửi JPEG hoặc MP4/WebM. MIME phải khớp mediaType", required=true) @RequestPart("file") MultipartFile file,
            HttpServletRequest request) {
        Object value=request.getAttribute(MediaUploadAdmissionFilter.ATTEMPT_ATTRIBUTE);
        if(!(value instanceof MediaUploadAdmission.Attempt admitted))
            throw new com.hsmibot.common.api.ApiException(org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE,
                    "MEDIA_UPLOAD_ADMISSION_MISSING","Không thể tiếp nhận upload media.");
        return ApiResponse.of(uploads.upload(robotId,UploadAttemptContext.from(admitted),file));
    }
}
