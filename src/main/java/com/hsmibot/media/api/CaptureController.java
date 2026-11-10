package com.hsmibot.media.api;

import com.hsmibot.media.api.CaptureDtos.*;
import com.hsmibot.media.service.CaptureRequestService;
import com.hsmibot.common.security.CurrentAccountResolver;
import com.hsmibot.common.api.ApiError;
import io.swagger.v3.oas.annotations.*;
import io.swagger.v3.oas.annotations.media.*;
import io.swagger.v3.oas.annotations.responses.*;
import io.swagger.v3.oas.annotations.security.*;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;
import java.security.Principal;
import java.util.UUID;

@RestController @RequiredArgsConstructor
@RequestMapping(value="/api/houses/{houseId}/robots/{robotId}/captures",produces="application/json")
@Tag(name="Alert, Media & History") @SecurityRequirement(name="bearerAuth")
@ApiResponses({
 @ApiResponse(responseCode="400",description="Invalid request",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"INVALID_REQUEST\",\"message\":\"Invalid capture request.\",\"fieldErrors\":{}}"))),
 @ApiResponse(responseCode="401",description="JWT required",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"UNAUTHORIZED\",\"message\":\"Login required.\",\"fieldErrors\":{}}"))),
 @ApiResponse(responseCode="403",description="OWNER required for create/cancel; MEDIA policy for reads; ADMIN denied",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"HOUSE_OWNER_REQUIRED\",\"message\":\"Owner required.\",\"fieldErrors\":{}}"))),
 @ApiResponse(responseCode="404",description="House/Robot/Capture not found",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"CAPTURE_NOT_FOUND\",\"message\":\"Capture request not found.\",\"fieldErrors\":{}}"))),
 @ApiResponse(responseCode="409",description="CAPTURE_REQUEST_CONFLICT or CAPTURE_ALREADY_CLAIMED",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"CAPTURE_REQUEST_CONFLICT\",\"message\":\"requestId is already bound.\",\"fieldErrors\":{}}"))),
 @ApiResponse(responseCode="415",description="JSON required for POST",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"UNSUPPORTED_MEDIA_TYPE\",\"message\":\"JSON required.\",\"fieldErrors\":{}}")))})
public class CaptureController {
 private final CaptureRequestService service;
 private final CurrentAccountResolver accounts;

 @GetMapping
 @Operation(operationId="listIndependentCaptures",summary="Liệt kê capture của Robot trong House")
 @ApiResponse(responseCode="200",description="Newest first, including autonomous captures; fixed ownership survives Robot transfers",content=@Content(mediaType="application/json",schema=@Schema(implementation=CapturePageResponse.class),examples=@ExampleObject(value="{\"data\":{\"items\":[],\"page\":0,\"size\":20,\"totalElements\":0,\"totalPages\":0}}")))
 public CapturePageResponse list(@Parameter(hidden=true) Principal principal,
   @Parameter(hidden=true) @RequestHeader(value="X-Account-Id",required=false) Long header,
   @Parameter(description="House ID",required=true,example="3") @PathVariable Long houseId,
   @Parameter(description="Robot ID",required=true,example="2") @PathVariable Long robotId,
   @Parameter(description="Lọc theo mode: SNAPSHOT hoặc VIDEO",example="SNAPSHOT") @RequestParam(required=false) String mode,
   @Parameter(description="Lọc theo status capture",example="AVAILABLE") @RequestParam(required=false) String status,
   @Parameter(description="Từ thời điểm (ISO UTC)",example="2026-11-01T00:00:00") @RequestParam(required=false) @org.springframework.format.annotation.DateTimeFormat(iso=org.springframework.format.annotation.DateTimeFormat.ISO.DATE_TIME) java.time.LocalDateTime from,
   @Parameter(description="Đến thời điểm (ISO UTC)",example="2026-11-30T23:59:59") @RequestParam(required=false) @org.springframework.format.annotation.DateTimeFormat(iso=org.springframework.format.annotation.DateTimeFormat.ISO.DATE_TIME) java.time.LocalDateTime to,
   @Parameter(description="Tìm kiếm theo mã yêu cầu hoặc mã lỗi",example="0071") @RequestParam(required=false) String search,
   @Parameter(description="Page >= 0",example="0") @RequestParam(defaultValue="0") int page,
   @Parameter(description="Page size 1..100",example="20") @RequestParam(defaultValue="20") int size) {
     return new CapturePageResponse(service.list(accounts.resolve(principal,header),houseId,robotId,mode,status,from,to,search,page,size));
 }

 @PostMapping(consumes="application/json")
 @Operation(operationId="createIndependentCapture",summary="Tạo yêu cầu capture độc lập với workflow")
 @ApiResponse(responseCode="200",description="Reserved Media; idempotent by requestId; Pi pulls work separately",content=@Content(mediaType="application/json",schema=@Schema(implementation=CaptureResponse.class),examples=@ExampleObject(value="{\"data\":{\"requestId\":\"00000000-0000-4000-8000-000000000071\",\"captureStatus\":\"QUEUED\",\"media\":{\"id\":7,\"uploadStatus\":\"PENDING\"}}}")))
 public CaptureResponse create(@Parameter(hidden=true) Principal principal,
   @Parameter(hidden=true) @RequestHeader(value="X-Account-Id",required=false) Long header,
   @Parameter(description="House ID",required=true,example="3") @PathVariable Long houseId,
   @Parameter(description="Robot in House",required=true,example="2") @PathVariable Long robotId,
   @Valid @RequestBody Create body) {return new CaptureResponse(service.create(accounts.resolve(principal,header),houseId,robotId,body));}

 @GetMapping("/{requestId}")
 @Operation(operationId="getIndependentCapture",summary="Xem trạng thái capture và bản Media trên VPS")
 @ApiResponse(responseCode="200",description="LOCAL_READY only confirms the Pi report; AVAILABLE confirms VPS finalization",content=@Content(mediaType="application/json",schema=@Schema(implementation=CaptureResponse.class),examples=@ExampleObject(value="{\"data\":{\"captureStatus\":\"LOCAL_READY\",\"media\":{\"id\":7,\"uploadStatus\":\"AVAILABLE\"}}}")))
 public CaptureResponse get(@Parameter(hidden=true) Principal principal,
   @Parameter(hidden=true) @RequestHeader(value="X-Account-Id",required=false) Long header,
   @Parameter(description="House ID",required=true,example="3") @PathVariable Long houseId,
   @Parameter(description="Robot ID",required=true,example="2") @PathVariable Long robotId,
   @Parameter(description="Capture UUID",required=true) @PathVariable UUID requestId) {return new CaptureResponse(service.get(accounts.resolve(principal,header),houseId,robotId,requestId));}

 @PostMapping("/{requestId}/cancel")
 @Operation(operationId="cancelQueuedCapture",summary="Hủy capture chưa được Gateway claim")
 @ApiResponse(responseCode="200",description="CANCELED; cancellationReason USER_CANCELED or QUEUE_EXPIRED. No file deletion or active-camera cancellation implied",content=@Content(mediaType="application/json",schema=@Schema(implementation=CaptureResponse.class),examples=@ExampleObject(value="{\"data\":{\"captureStatus\":\"CANCELED\",\"cancellationReason\":\"USER_CANCELED\"}}")))
 public CaptureResponse cancel(@Parameter(hidden=true) Principal principal,
   @Parameter(hidden=true) @RequestHeader(value="X-Account-Id",required=false) Long header,
   @Parameter(description="House ID",required=true,example="3") @PathVariable Long houseId,
   @Parameter(description="Robot ID",required=true,example="2") @PathVariable Long robotId,
   @Parameter(description="Capture UUID",required=true) @PathVariable UUID requestId) {return new CaptureResponse(service.cancel(accounts.resolve(principal,header),houseId,robotId,requestId));}
}
