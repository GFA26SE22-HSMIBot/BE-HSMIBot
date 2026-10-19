package com.hsmibot.media.api;

import com.hsmibot.common.api.ApiResponse;
import com.hsmibot.common.api.ApiError;
import com.hsmibot.media.service.MediaUploadService;
import com.hsmibot.workflow.service.RobotGatewayService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping(value = "/api/gateway", produces = "application/json")
@Tag(name = "Alert, Media & History", description = "Robot Gateway upload media vào Supabase Storage.")
@SecurityRequirements
public class MediaGatewayController {
    private final MediaUploadService uploads; private final RobotGatewayService gateway;
    public MediaGatewayController(MediaUploadService uploads, RobotGatewayService gateway) { this.uploads = uploads; this.gateway = gateway; }

    @Operation(operationId = "uploadRobotMedia", summary = "Upload media từ Robot Gateway", description = "Dùng X-Robot-Gateway-Key. Media phải liên kết với Alert hoặc MissionEvent thuộc robot/House tương ứng. Backend chuyển trạng thái PENDING/FAILED sang UPLOADING rồi upload bytes vào Supabase Storage; retry cùng mediaId là idempotent khi đã AVAILABLE.")
    @ApiResponses({@io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="200",description="Upload thành công hoặc retry idempotent",content=@Content(mediaType="application/json",schema=@Schema(implementation=MediaResponse.class),examples=@ExampleObject(value="{\"data\":{\"id\":1,\"mediaType\":\"IMAGE\",\"uploadStatus\":\"AVAILABLE\",\"objectKey\":\"houses/10/robots/7/media/1/file.jpg\"}}"))),@io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="400",description="File hoặc MIME type không hợp lệ",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"INVALID_REQUEST\",\"message\":\"File hoặc MIME type không hợp lệ\",\"fieldErrors\":{}}"))),@io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="403",description="Robot không có liên kết với media",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"FORBIDDEN\",\"message\":\"Robot không có quyền với media\",\"fieldErrors\":{}}"))),@io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="502",description="Supabase Storage upload thất bại",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"STORAGE_UNAVAILABLE\",\"message\":\"Không thể upload media\",\"fieldErrors\":{}}")))})
    @PostMapping(value = "/robots/{robotId}/media/{mediaId}/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ApiResponse<MediaResponse> upload(@PathVariable Long robotId, @PathVariable Long mediaId,
                                             @RequestHeader("X-Robot-Gateway-Key") String key,
                                             @RequestPart("file") MultipartFile file) {
        gateway.validateKey(key);
        return ApiResponse.of(uploads.uploadFromGateway(robotId, mediaId, file));
    }
}
