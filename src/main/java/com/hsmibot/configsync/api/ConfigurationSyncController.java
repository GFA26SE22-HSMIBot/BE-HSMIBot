package com.hsmibot.configsync.api;

import com.hsmibot.configsync.service.*;
import com.hsmibot.configsync.api.ConfigurationSyncDtos.*;
import com.hsmibot.common.api.ApiError;
import com.hsmibot.common.security.CurrentAccountResolver;
import io.swagger.v3.oas.annotations.*;
import io.swagger.v3.oas.annotations.media.*;
import io.swagger.v3.oas.annotations.responses.*;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import java.security.Principal;

@RestController @RequiredArgsConstructor
@RequestMapping("/api/houses/{houseId}/robots/{robotId}/configuration")
@Tag(name="Mapping") @SecurityRequirement(name="bearerAuth")
@ApiResponses({
    @ApiResponse(responseCode="400",description="Path ID không hợp lệ",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"INVALID_REQUEST\",\"message\":\"ID phải là số dương.\",\"fieldErrors\":{}}"))),
    @ApiResponse(responseCode="401",description="Thiếu JWT hợp lệ",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"UNAUTHORIZED\",\"message\":\"Vui lòng đăng nhập lại.\",\"fieldErrors\":{}}"))),
    @ApiResponse(responseCode="403",description="Không có membership ACTIVE; Sync Now chỉ OWNER, ADMIN không bypass",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"HOUSE_ACCESS_DENIED\",\"message\":\"Bạn không có quyền truy cập nhà này.\",\"fieldErrors\":{}}"))),
    @ApiResponse(responseCode="404",description="House/Robot không tồn tại hoặc Robot không thuộc House",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"ROBOT_NOT_FOUND\",\"message\":\"Không tìm thấy Robot.\",\"fieldErrors\":{}}"))),
    @ApiResponse(responseCode="409",description="ROBOT_MAP_UNAVAILABLE, CONFIG_SYNC_UNAVAILABLE, CONFIG_SYNC_CONFLICT hoặc CONFIG_SNAPSHOT_TOO_LARGE",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"ROBOT_MAP_UNAVAILABLE\",\"message\":\"Robot cần Map READY thuộc đúng House.\",\"fieldErrors\":{}}")))})
public class ConfigurationSyncController {
    private final ConfigurationSyncService service;
    private final CurrentAccountResolver accounts;
    private final ObjectProvider<ConfigurationSyncNotifier> notifier;

    @GetMapping("/status")
    @Operation(operationId="getRobotConfigurationStatus",summary="Xem trạng thái đồng bộ cấu hình Robot")
    @ApiResponse(responseCode="200",description="OWNER/MEMBER ACTIVE đọc trạng thái thật; không gửi Robot",content=@Content(mediaType="application/json",schema=@Schema(implementation=StatusResponse.class),examples=@ExampleObject(value="{\"data\":{\"robotId\":9,\"mapId\":3,\"mapName\":\"Classroom demo\",\"desiredVersion\":8,\"appliedVersion\":7,\"status\":\"PENDING_SYNC\",\"requestId\":null,\"pendingRequestId\":null,\"requestStatus\":null,\"lastSyncAt\":null,\"lastSyncError\":null,\"robotOnline\":false}}")))
    public StatusResponse status(@Parameter(hidden=true) Principal p,
        @Parameter(description="House có membership ACTIVE",required=true,example="3") @PathVariable Long houseId,
        @Parameter(description="Robot thuộc House",required=true,example="9") @PathVariable Long robotId) {
        return new StatusResponse(service.status(accounts.resolve(p,null),houseId,robotId));
    }

    @PostMapping("/sync")
    @Operation(operationId="requestRobotConfigurationSync",summary="Yêu cầu đồng bộ cấu hình Robot thủ công")
    @ApiResponses({
        @ApiResponse(responseCode="202",description="OWNER tạo request bền vững hoặc nhận lại request pending; không trả APPLIED trước ACK",content=@Content(mediaType="application/json",schema=@Schema(implementation=StatusResponse.class),examples=@ExampleObject(value="{\"data\":{\"robotId\":9,\"mapId\":3,\"mapName\":\"Classroom demo\",\"desiredVersion\":8,\"appliedVersion\":7,\"status\":\"ROBOT_OFFLINE\",\"requestId\":\"00000000-0000-4000-8000-000000000081\",\"pendingRequestId\":\"00000000-0000-4000-8000-000000000081\",\"requestStatus\":\"PENDING_SYNC\",\"lastSyncAt\":null,\"lastSyncError\":null,\"robotOnline\":false}}"))),
        @ApiResponse(responseCode="503",description="MAP_STORAGE_UNAVAILABLE: không đọc được file import gốc; không tạo snapshot giả",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"MAP_STORAGE_UNAVAILABLE\",\"message\":\"Không đọc được file bản đồ.\",\"fieldErrors\":{}}")))})
    public ResponseEntity<StatusResponse> sync(@Parameter(hidden=true) Principal p,
        @Parameter(description="House mà người gọi là OWNER ACTIVE",required=true,example="3") @PathVariable Long houseId,
        @Parameter(description="Robot của House đã ánh xạ MQTT",required=true,example="9") @PathVariable Long robotId) {
        var result=service.request(accounts.resolve(p,null),houseId,robotId); // transaction commits before any publication
        try{notifier.ifAvailable(ConfigurationSyncNotifier::notifyPending);}catch(RuntimeException ignored){ /* durable request retries */ }
        return ResponseEntity.accepted().body(new StatusResponse(result));
    }
}
