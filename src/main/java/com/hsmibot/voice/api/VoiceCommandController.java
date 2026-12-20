package com.hsmibot.voice.api;

import com.hsmibot.common.api.ApiResponse;
import com.hsmibot.common.security.CurrentAccountResolver;
import com.hsmibot.voice.service.VoiceCommandService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;

@RestController
@RequestMapping("/api/houses/{houseId}/voice-commands")
@SecurityRequirement(name = "bearerAuth")
@Tag(name = "Voice Commands", description = "OWNER của House hoặc System Administrator phân tích transcript; yêu cầu tạo/chạy Mission còn tuân theo quyền của Mission service.")
public class VoiceCommandController {
    private final VoiceCommandService service;
    private final CurrentAccountResolver accounts;

    public VoiceCommandController(VoiceCommandService service, CurrentAccountResolver accounts) {
        this.service = service;
        this.accounts = accounts;
    }

    @GetMapping("/activity")
    @Operation(operationId = "getAssistantActivity", summary = "Kiểm tra robot có đang làm nhiệm vụ khi mở trợ lý")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Chỉ trả chi tiết nếu có quyền xem nhật ký",
            content = @Content(mediaType = "application/json", schema = @Schema(implementation = VoiceCommandDtos.ActivityResponse.class),
                examples = @ExampleObject(value = "{\"data\":{\"busy\":true,\"mission\":null}}"))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400", description = "Thiếu mã robot hoặc mã không hợp lệ",
            content = @Content(mediaType = "application/json", schema = @Schema(implementation = com.hsmibot.common.api.ApiError.class),
                examples = @ExampleObject(value = "{\"code\":\"INVALID_REQUEST\",\"message\":\"Thông tin không hợp lệ.\",\"fieldErrors\":{}}"))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401", description = "Chưa đăng nhập",
            content = @Content(mediaType = "application/json", schema = @Schema(implementation = com.hsmibot.common.api.ApiError.class),
                examples = @ExampleObject(value = "{\"code\":\"UNAUTHORIZED\",\"message\":\"Vui lòng đăng nhập lại.\",\"fieldErrors\":{}}"))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "403", description = "Cần là gia chủ hoặc thành viên được ra lệnh cho robot",
            content = @Content(mediaType = "application/json", schema = @Schema(implementation = com.hsmibot.common.api.ApiError.class),
                examples = @ExampleObject(value = "{\"code\":\"HOUSE_POLICY_DENIED\",\"message\":\"Bạn chưa được cấp quyền.\",\"fieldErrors\":{}}"))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "Không tìm thấy nhà hoặc robot trong nhà",
            content = @Content(mediaType = "application/json", schema = @Schema(implementation = com.hsmibot.common.api.ApiError.class),
                examples = @ExampleObject(value = "{\"code\":\"ROBOT_NOT_FOUND\",\"message\":\"Không tìm thấy robot trong nhà.\",\"fieldErrors\":{}}")))
    })
    public ApiResponse<VoiceCommandDtos.Activity> activity(
            @Parameter(hidden = true) Principal principal,
            @Parameter(hidden = true) @RequestHeader(value = "X-Account-Id", required = false) Long accountHeader,
            @Parameter(description = "Nhà đang sử dụng", example = "10") @PathVariable Long houseId,
            @Parameter(description = "Robot thuộc nhà đang sử dụng", example = "7") @RequestParam Long robotId) {
        return ApiResponse.of(service.activity(accounts.resolve(principal, accountHeader), houseId, robotId));
    }

    @PostMapping
    @Operation(operationId = "analyzeHouseVoiceCommand", summary = "Phân tích lệnh giọng nói và tùy chọn tạo Mission theo quyền Mission")
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400", description = "Transcript không hợp lệ", content = @Content(mediaType = "application/json", schema = @Schema(implementation = com.hsmibot.common.api.ApiError.class), examples = @ExampleObject(value = "{\"code\":\"INVALID_REQUEST\",\"message\":\"Transcript không hợp lệ.\",\"fieldErrors\":{}}"))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401", description = "Thiếu hoặc hết hạn Bearer JWT", content = @Content(mediaType = "application/json", schema = @Schema(implementation = com.hsmibot.common.api.ApiError.class), examples = @ExampleObject(value = "{\"code\":\"UNAUTHORIZED\",\"message\":\"Vui lòng đăng nhập lại.\",\"fieldErrors\":{}}"))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "403", description = "HOUSE_OWNER_REQUIRED cho USER; House không hoạt động hoặc tài khoản không hợp lệ", content = @Content(mediaType = "application/json", schema = @Schema(implementation = com.hsmibot.common.api.ApiError.class), examples = @ExampleObject(value = "{\"code\":\"HOUSE_OWNER_REQUIRED\",\"message\":\"Cần quyền chủ nhà.\",\"fieldErrors\":{}}"))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "HOUSE_NOT_FOUND", content = @Content(mediaType = "application/json", schema = @Schema(implementation = com.hsmibot.common.api.ApiError.class), examples = @ExampleObject(value = "{\"code\":\"HOUSE_NOT_FOUND\",\"message\":\"Không tìm thấy nhà.\",\"fieldErrors\":{}}"))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "409", description = "ACTIVE_MAP_NOT_SET hoặc ROBOT_MAP_UNAVAILABLE", content = @Content(mediaType = "application/json", schema = @Schema(implementation = com.hsmibot.common.api.ApiError.class), examples = @ExampleObject(value = "{\"code\":\"ACTIVE_MAP_NOT_SET\",\"message\":\"Chưa chọn bản đồ đang dùng.\",\"fieldErrors\":{}}"))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "503", description = "ROBOT_EXECUTION_UNAVAILABLE khi execution layer chưa sẵn sàng", content = @Content(mediaType = "application/json", schema = @Schema(implementation = com.hsmibot.common.api.ApiError.class), examples = @ExampleObject(value = "{\"code\":\"ROBOT_EXECUTION_UNAVAILABLE\",\"message\":\"Robot chưa sẵn sàng thực thi.\",\"fieldErrors\":{}}"))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Kết quả phân tích transcript",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = VoiceCommandDtos.Response.class),
                            examples = @ExampleObject(value = "{\"data\":{\"status\":\"ACCEPTED\",\"intent\":\"PATROL_LOCATION\",\"resolvedTarget\":{\"id\":\"ENDPOINT:12\",\"name\":\"Phòng ngủ 1\",\"type\":\"ENDPOINT\"},\"message\":\"Đã nhận dạng lệnh và vị trí. Lệnh chưa được gửi xuống Robot.\",\"options\":[],\"executionState\":\"NOT_DISPATCHED\"}}")))
    })
    public ApiResponse<VoiceCommandDtos.Response> analyze(
            @Parameter(hidden = true) Principal principal,
            @Parameter(hidden = true) @RequestHeader(value = "X-Account-Id", required = false) Long accountHeader,
            @Parameter(description = "Nhà thuộc tài khoản OWNER", example = "10") @PathVariable Long houseId,
            @Valid @RequestBody VoiceCommandDtos.Request request) {
        return ApiResponse.of(service.analyze(accounts.resolve(principal, accountHeader), houseId, request));
    }
}
