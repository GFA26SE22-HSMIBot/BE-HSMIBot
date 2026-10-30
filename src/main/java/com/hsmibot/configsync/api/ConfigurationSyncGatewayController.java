package com.hsmibot.configsync.api;

import com.hsmibot.configsync.api.ConfigurationSyncDtos.*;
import com.hsmibot.configsync.service.ConfigurationSyncService;
import com.hsmibot.workflow.service.GatewayCredentials;
import com.hsmibot.common.api.ApiError;
import io.swagger.v3.oas.annotations.*;
import io.swagger.v3.oas.annotations.enums.SecuritySchemeType;
import io.swagger.v3.oas.annotations.enums.SecuritySchemeIn;
import io.swagger.v3.oas.annotations.media.*;
import io.swagger.v3.oas.annotations.responses.*;
import io.swagger.v3.oas.annotations.security.*;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

@RestController @RequiredArgsConstructor
@RequestMapping("/api/gateway/robots/{robotId}/configuration-sync")
@Tag(name="Mapping")
@SecurityScheme(name="robotGatewayKey",type=SecuritySchemeType.APIKEY,in=SecuritySchemeIn.HEADER,paramName="X-Robot-Gateway-Key",description="Shared key riêng của Gateway đã provision, không dùng JWT người dùng hay Supabase key.")
@SecurityRequirement(name="robotGatewayKey")
@ApiResponses({
    @ApiResponse(responseCode="400",description="Path/body không hợp lệ",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"INVALID_REQUEST\",\"message\":\"Tham số yêu cầu không hợp lệ.\",\"fieldErrors\":{}}"))),
    @ApiResponse(responseCode="401",description="GATEWAY_UNAUTHORIZED: key thiếu/sai hoặc Backend chưa cấu hình",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"GATEWAY_UNAUTHORIZED\",\"message\":\"Robot Gateway credential không hợp lệ.\",\"fieldErrors\":{}}"))),
    @ApiResponse(responseCode="403",description="GATEWAY_ROBOT_MISMATCH: robotId không khớp mapping Gateway",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"GATEWAY_ROBOT_MISMATCH\",\"message\":\"Robot không thuộc Gateway đã cấu hình.\",\"fieldErrors\":{}}"))),
    @ApiResponse(responseCode="404",description="ROBOT_NOT_FOUND hoặc CONFIG_SYNC_REQUEST_NOT_FOUND",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"ROBOT_NOT_FOUND\",\"message\":\"Không tìm thấy Robot.\",\"fieldErrors\":{}}"))),
    @ApiResponse(responseCode="409",description="CONFIG_SYNC_ACK_MISMATCH/CONFLICT, CONFIG_APPLIED_VERSION_MISMATCH, MAP_MISMATCH, ROBOT_BUSY hoặc request terminal",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"CONFIG_SYNC_ACK_MISMATCH\",\"message\":\"ACK không khớp yêu cầu/version/hash.\",\"fieldErrors\":{}}")))})
public class ConfigurationSyncGatewayController {
    private final ConfigurationSyncService service;
    private final GatewayCredentials credentials;

    @GetMapping("/pending")
    @Operation(operationId="getPendingRobotConfigurationSync",summary="Khôi phục yêu cầu đồng bộ thủ công chưa xử lý")
    @ApiResponse(responseCode="200",description="Chỉ trả request do OWNER bấm Sync Now; data=null nếu không có",content=@Content(mediaType="application/json",schema=@Schema(implementation=PendingResponse.class),examples=@ExampleObject(value="{\"data\":null}")))
    public PendingResponse pending(@Parameter(description="Robot database ID khớp Gateway",required=true,example="9") @PathVariable Long robotId,
        @Parameter(description="Key bắt buộc của Robot; thiếu trả 401",required=true) @RequestHeader(value="X-Robot-Gateway-Key",required=false) String key) {
        credentials.validateKey(key);return new PendingResponse(service.pendingForGateway(robotId));
    }
    @PostMapping("/requests/{requestId}/claim")
    @Operation(operationId="claimRobotConfigurationSync",summary="Giữ ranh giới idle trước khi áp dụng cấu hình")
    @ApiResponse(responseCode="200",description="SYNCING chặn Mission Robot bắt đầu; DEFERRED nếu Mission đang hoạt động",content=@Content(mediaType="application/json",schema=@Schema(implementation=PendingResponse.class),examples=@ExampleObject(value="{\"data\":{\"configVersion\":8,\"requestId\":\"00000000-0000-4000-8000-000000000081\",\"robotId\":9,\"schemaVersion\":1,\"snapshotSha256\":\"fc046ae423a0a37ede5dbbdaec2e70cef96ae94338efcc82721dcc9d5dec4b01\",\"status\":\"SYNCING\"}}")))
    public PendingResponse claim(@Parameter(description="Robot database ID",required=true,example="9") @PathVariable Long robotId,
        @Parameter(description="UUID yêu cầu đã tồn tại",required=true) @PathVariable String requestId,
        @Parameter(description="Key Gateway bắt buộc",required=true) @RequestHeader(value="X-Robot-Gateway-Key",required=false) String key) {
        credentials.validateKey(key);return new PendingResponse(service.claim(robotId,requestId));
    }
    @GetMapping(value="/requests/{requestId}/snapshot",produces=MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId="downloadRobotConfigurationSnapshot",summary="Tải snapshot cấu hình bất biến bằng HTTPS")
    @ApiResponse(responseCode="200",description="Raw JSON tối đa 2 MiB; xác minh SHA-256 theo request; không chứa map files/START",content=@Content(mediaType="application/json",schema=@Schema(implementation=ConfigurationSnapshot.class),examples=@ExampleObject(value=ConfigurationExamples.SNAPSHOT)))
    public ResponseEntity<String> snapshot(@Parameter(description="Robot database ID",required=true,example="9") @PathVariable Long robotId,
        @Parameter(description="UUID request; không tải latest version tùy ý",required=true) @PathVariable String requestId,
        @Parameter(description="Key Gateway bắt buộc",required=true) @RequestHeader(value="X-Robot-Gateway-Key",required=false) String key) {
        credentials.validateKey(key);return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.APPLICATION_JSON).body(service.snapshot(robotId,requestId));
    }
    @PostMapping("/requests/{requestId}/ack")
    @Operation(operationId="acknowledgeRobotConfigurationSync",summary="Ghi nhận kết quả áp dụng cấu hình của Robot")
    @ApiResponse(responseCode="200",description="ACK idempotent; APPLIED chỉ sau claim, version/hash và appliedVersion hợp lệ",content=@Content(mediaType="application/json",schema=@Schema(implementation=AckResponse.class),examples=@ExampleObject(value="{\"data\":{\"requestId\":\"00000000-0000-4000-8000-000000000081\",\"status\":\"APPLIED\",\"appliedVersion\":8}}")))
    @ApiResponse(responseCode="415",description="Content-Type không được hỗ trợ",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"UNSUPPORTED_MEDIA_TYPE\",\"message\":\"Content-Type không được hỗ trợ.\",\"fieldErrors\":{}}")))
    public AckResponse ack(@Parameter(description="Robot database ID",required=true,example="9") @PathVariable Long robotId,
        @Parameter(description="UUID request phải khớp body",required=true) @PathVariable String requestId,
        @Parameter(description="Key Gateway bắt buộc",required=true) @RequestHeader(value="X-Robot-Gateway-Key",required=false) String key,
        @Valid @RequestBody Ack body) {
        credentials.validateKey(key);return new AckResponse(service.acknowledge(robotId,requestId,body));
    }
}
