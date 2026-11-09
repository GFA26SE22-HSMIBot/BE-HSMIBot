package com.hsmibot.media.api;

import com.hsmibot.media.api.CaptureDtos.*;
import com.hsmibot.media.service.CaptureRequestService;
import com.hsmibot.workflow.service.GatewayCredentials;
import com.hsmibot.common.api.ApiError;
import io.swagger.v3.oas.annotations.*;
import io.swagger.v3.oas.annotations.media.*;
import io.swagger.v3.oas.annotations.responses.*;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;
import java.util.UUID;

@RestController @RequiredArgsConstructor
@RequestMapping(value="/api/gateway/robots/{robotId}/captures",produces="application/json")
@Tag(name="Alert, Media & History") @SecurityRequirements
@ApiResponses({
 @ApiResponse(responseCode="400",description="Invalid capture manifest/request",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"CAPTURE_MANIFEST_INVALID\",\"message\":\"Invalid local evidence.\",\"fieldErrors\":{}}"))),
 @ApiResponse(responseCode="401",description="X-Robot-Gateway-Key missing/invalid",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"GATEWAY_UNAUTHORIZED\",\"message\":\"Invalid Gateway key.\",\"fieldErrors\":{}}"))),
 @ApiResponse(responseCode="403",description="Robot must match provisioned Gateway mapping",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"GATEWAY_ROBOT_MISMATCH\",\"message\":\"Wrong Robot.\",\"fieldErrors\":{}}"))),
 @ApiResponse(responseCode="404",description="Capture/Robot not found in current House",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"CAPTURE_NOT_FOUND\",\"message\":\"Capture not found.\",\"fieldErrors\":{}}"))),
 @ApiResponse(responseCode="415",description="JSON required for create/result",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"UNSUPPORTED_MEDIA_TYPE\",\"message\":\"JSON required.\",\"fieldErrors\":{}}")))})
public class CaptureGatewayController {
 private final CaptureRequestService service;
 private final GatewayCredentials credentials;

 @PostMapping(consumes="application/json")
 @Operation(operationId="registerRobotCapture",summary="Đăng ký capture do Robot hoặc AI yêu cầu")
 @ApiResponse(responseCode="409",description="CAPTURE_REQUEST_CONFLICT, ROBOT_HOUSE_UNRESOLVED or HOUSE_INACTIVE",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"CAPTURE_REQUEST_CONFLICT\",\"message\":\"requestId is already bound to another capture.\",\"fieldErrors\":{}}")))
 @ApiResponse(responseCode="200",description="Reserves one Media ID; retry same request UUID/parameters",content=@Content(mediaType="application/json",schema=@Schema(implementation=CaptureResponse.class),examples=@ExampleObject(value="{\"data\":{\"captureStatus\":\"QUEUED\",\"origin\":\"ROBOT\",\"media\":{\"id\":7,\"uploadStatus\":\"PENDING\"}}}")))
 public CaptureResponse create(@Parameter(description="Provisioned Robot ID",required=true,example="2") @PathVariable Long robotId,
   @Parameter(description="Provisioned Gateway key",required=true) @RequestHeader(value="X-Robot-Gateway-Key",required=false) String key,
   @Valid @RequestBody Create body) {credentials.validateKey(key);return new CaptureResponse(service.createForGateway(robotId,body));}

 @GetMapping("/pending")
 @Operation(operationId="listPendingRobotCaptures",summary="Khôi phục hàng đợi capture của Robot")
 @ApiResponse(responseCode="409",description="ROBOT_HOUSE_UNRESOLVED or HOUSE_INACTIVE",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"ROBOT_HOUSE_UNRESOLVED\",\"message\":\"Robot has no House.\",\"fieldErrors\":{}}")))
 @ApiResponse(responseCode="200",description="At most 100 unfinished captures; polling does not claim or capture",content=@Content(mediaType="application/json",schema=@Schema(implementation=CaptureQueueResponse.class),examples=@ExampleObject(value="{\"data\":[]}")))
 public CaptureQueueResponse pending(@Parameter(description="Provisioned Robot ID",required=true,example="2") @PathVariable Long robotId,
   @Parameter(description="Provisioned Gateway key",required=true) @RequestHeader(value="X-Robot-Gateway-Key",required=false) String key) {credentials.validateKey(key);return new CaptureQueueResponse(service.pending(robotId));}

 @PostMapping("/{requestId}/claim")
 @Operation(operationId="claimRobotCapture",summary="Claim capture với token ổn định qua retry")
 @ApiResponse(responseCode="409",description="CAPTURE_EXPIRED: unclaimed queue deadline passed; committed CANCELED, no recapture; otherwise CAPTURE_TERMINAL or MEDIA_DELETED",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"CAPTURE_EXPIRED\",\"message\":\"Capture queue deadline has passed.\",\"fieldErrors\":{}}")))
 @ApiResponse(responseCode="200",description="CAPTURING; repeated claim returns the same token; Pi must persist its dedupe journal",content=@Content(mediaType="application/json",schema=@Schema(implementation=CaptureResponse.class),examples=@ExampleObject(value="{\"data\":{\"captureStatus\":\"CAPTURING\",\"claimToken\":\"00000000-0000-4000-8000-000000000072\"}}")))
 public CaptureResponse claim(@Parameter(description="Provisioned Robot ID",required=true,example="2") @PathVariable Long robotId,
   @Parameter(description="Capture UUID",required=true) @PathVariable UUID requestId,
   @Parameter(description="Provisioned Gateway key",required=true) @RequestHeader(value="X-Robot-Gateway-Key",required=false) String key) {credentials.validateKey(key);return new CaptureResponse(service.claim(robotId,requestId));}

 @PostMapping(value="/{requestId}/result",consumes="application/json")
 @Operation(operationId="reportRobotCaptureResult",summary="Báo file đã lưu trên Pi hoặc lỗi capture")
 @ApiResponse(responseCode="409",description="CAPTURE_CLAIM_MISMATCH, CAPTURE_RESULT_CONFLICT, MEDIA_DELETED, ROBOT_HOUSE_UNRESOLVED or HOUSE_INACTIVE",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"CAPTURE_RESULT_CONFLICT\",\"message\":\"Capture result is immutable.\",\"fieldErrors\":{}}")))
 @ApiResponse(responseCode="200",description="Idempotent immutable local manifest; does not set Media AVAILABLE or complete a Mission",content=@Content(mediaType="application/json",schema=@Schema(implementation=CaptureResponse.class),examples=@ExampleObject(value="{\"data\":{\"captureStatus\":\"LOCAL_READY\",\"media\":{\"id\":7,\"uploadStatus\":\"PENDING\"}}}")))
 public CaptureResponse result(@Parameter(description="Provisioned Robot ID",required=true,example="2") @PathVariable Long robotId,
   @Parameter(description="Capture UUID",required=true) @PathVariable UUID requestId,
   @Parameter(description="Provisioned Gateway key",required=true) @RequestHeader(value="X-Robot-Gateway-Key",required=false) String key,
   @Valid @RequestBody Result body) {credentials.validateKey(key);return new CaptureResponse(service.result(robotId,requestId,body));}
}
