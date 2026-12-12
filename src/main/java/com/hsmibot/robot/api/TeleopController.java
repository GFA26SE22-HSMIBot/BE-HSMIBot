package com.hsmibot.robot.api;

import com.hsmibot.common.api.ApiError;
import com.hsmibot.common.api.ApiException;
import com.hsmibot.common.api.ApiResponse;
import com.hsmibot.robot.service.TeleopService;
import com.hsmibot.mission.api.MissionDtos;
import com.hsmibot.mission.entity.MissionStatus;
import com.hsmibot.mission.service.MissionService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.messaging.handler.annotation.DestinationVariable;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.messaging.handler.annotation.MessageMapping;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.util.Map;

@RestController
@Tag(name = "Robot", description = "Điều khiển Robot và Teleop thời gian thực")
@SecurityRequirement(name = "bearerAuth")
public class TeleopController {
    private static final String BAD_REQUEST = "{\"code\":\"VELOCITY_LIMIT_EXCEEDED\",\"message\":\"Vận tốc vượt quá giới hạn an toàn.\",\"fieldErrors\":{}}";
    private static final String UNAUTHORIZED = "{\"code\":\"UNAUTHORIZED\",\"message\":\"Vui lòng đăng nhập lại.\",\"fieldErrors\":{}}";
    private static final String FORBIDDEN = "{\"code\":\"HOUSE_ACCESS_DENIED\",\"message\":\"Bạn không có quyền truy cập nhà này.\",\"fieldErrors\":{}}";
    private static final String STALE = "{\"code\":\"TELEOP_FRAME_STALE\",\"message\":\"Lệnh Teleop tới Backend quá 350 ms nên đã bị bỏ; hãy nhấn lại.\",\"fieldErrors\":{}}";
    private static final String SESSION_NOT_FOUND = "{\"code\":\"TELEOP_SESSION_NOT_FOUND\",\"message\":\"Không tìm thấy phiên Teleop.\",\"fieldErrors\":{}}";
    private static final String STATUS_OK = "{\"data\":{\"sessionId\":\"web-7a8f9c20\",\"sequence\":12,\"accepted\":true,\"status\":\"ACTIVE\",\"observedAt\":\"2026-11-06T04:21:07.482Z\"}}";

    private final TeleopService teleopService;
    private final MissionService missionService;

    public TeleopController(TeleopService teleopService, MissionService missionService) {
        this.teleopService = teleopService;
        this.missionService = missionService;
    }

    @Schema(description = "Trạng thái tiền kiểm tra quyền bàn giao sang điều khiển tay")
    public record ControlPreflight(
            @Schema(description = "READY_FOR_TELEOP, NEEDS_CANCELLATION_CONFIRMATION, CANCELLATION_PENDING, CANCELLATION_DECLINED hoặc CANCELLATION_FAILED") String status,
            MissionDtos.View activeMission,
            String message) {}
    @Schema(description = "Xác nhận dừng nhiệm vụ để chuyển sang điều khiển tay")
    public record CancelForControlRequest(
            @jakarta.validation.constraints.NotNull @Schema(description = "Mission đang chiếm Robot", example = "71") Long missionId,
            @Schema(description = "Chỉ true khi người dùng đã xác nhận rõ ràng", example = "true") boolean confirmed) {}

    @Operation(operationId = "getTeleopControlPreflight", summary = "Kiểm tra Mission trước khi điều khiển tay")
    @io.swagger.v3.oas.annotations.responses.ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Robot rảnh hoặc trả về Mission cần người dùng xác nhận hủy", content = @Content(schema = @Schema(implementation = ControlPreflight.class), examples = {
                @ExampleObject(name = "READY_FOR_TELEOP", value = "{\"data\":{\"status\":\"READY_FOR_TELEOP\",\"activeMission\":null,\"message\":\"Robot sẵn sàng nhận điều khiển tay.\"}}"),
                @ExampleObject(name = "NEEDS_CANCELLATION_CONFIRMATION", value = "{\"data\":{\"status\":\"NEEDS_CANCELLATION_CONFIRMATION\",\"activeMission\":{\"id\":71,\"name\":\"Tuần tra\",\"status\":\"RUNNING\"},\"message\":\"Robot đang thực hiện nhiệm vụ.\"}}")
        })),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "403", description = "Tài khoản không có quyền truy cập House", content = @Content(schema = @Schema(implementation = ApiError.class), examples = @ExampleObject(value = "{\"code\":\"HOUSE_ACCESS_DENIED\",\"message\":\"Bạn không có quyền truy cập nhà này.\",\"fieldErrors\":{}}"))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "Không tìm thấy Robot trong House", content = @Content(schema = @Schema(implementation = ApiError.class), examples = @ExampleObject(value = "{\"code\":\"ROBOT_NOT_FOUND\",\"message\":\"Robot không thuộc House.\",\"fieldErrors\":{}}")))
    })
    @GetMapping(value = "/api/houses/{houseId}/robots/{robotId}/teleop/preflight", produces = "application/json")
    public ApiResponse<ControlPreflight> controlPreflight(
            @Parameter(description = "House đang chọn", example = "1") @PathVariable Long houseId,
            @Parameter(description = "Robot cần điều khiển", example = "7") @PathVariable Long robotId,
            @Parameter(hidden = true) @AuthenticationPrincipal Jwt jwt) {
        long accountId = Long.parseLong(jwt.getSubject());
        var active = missionService.activeTeleopMission(accountId, houseId, robotId).orElse(null);
        return ApiResponse.of(active == null
                ? new ControlPreflight("READY_FOR_TELEOP", null, "Robot sẵn sàng nhận điều khiển tay.")
                : new ControlPreflight("NEEDS_CANCELLATION_CONFIRMATION", active,
                        "Robot đang thực hiện nhiệm vụ. Cần xác nhận hủy trước khi điều khiển tay."));
    }

    @Operation(operationId = "cancelMissionForTeleop", summary = "Xác nhận hủy Mission để điều khiển tay")
    @io.swagger.v3.oas.annotations.responses.ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Từ chối, đang chờ hủy, hủy xong hoặc không thể hủy", content = @Content(schema = @Schema(implementation = ControlPreflight.class), examples = {
                @ExampleObject(name = "CANCELLATION_PENDING", value = "{\"data\":{\"status\":\"CANCELLATION_PENDING\",\"activeMission\":{\"id\":71,\"status\":\"CANCEL_REQUESTED\"},\"message\":\"Đang chờ Robot xác nhận đã dừng nhiệm vụ.\"}}"),
                @ExampleObject(name = "READY_FOR_TELEOP", value = "{\"data\":{\"status\":\"READY_FOR_TELEOP\",\"activeMission\":{\"id\":71,\"status\":\"CANCELLED\"},\"message\":\"Nhiệm vụ đã dừng; có thể bắt đầu điều khiển tay.\"}}")
        })),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "403", description = "Tài khoản không có quyền hủy Mission", content = @Content(schema = @Schema(implementation = ApiError.class), examples = @ExampleObject(value = "{\"code\":\"MISSION_CONTROL_DENIED\",\"message\":\"Không có quyền hủy nhiệm vụ này.\",\"fieldErrors\":{}}"))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "Không tìm thấy Mission", content = @Content(schema = @Schema(implementation = ApiError.class), examples = @ExampleObject(value = "{\"code\":\"MISSION_NOT_FOUND\",\"message\":\"Không tìm thấy nhiệm vụ.\",\"fieldErrors\":{}}")))
    })
    @PostMapping(value = "/api/houses/{houseId}/robots/{robotId}/teleop/preflight/cancel", produces = "application/json")
    public ApiResponse<ControlPreflight> cancelForTeleop(
            @PathVariable Long houseId, @PathVariable Long robotId,
            @Valid @RequestBody CancelForControlRequest request,
            @Parameter(hidden = true) @AuthenticationPrincipal Jwt jwt) {
        long accountId = Long.parseLong(jwt.getSubject());
        // Apply the same OWNER/Robot scope check as the preflight before exposing a Mission
        // or accepting even a declined cancellation decision.
        missionService.activeTeleopMission(accountId, houseId, robotId);
        var current = missionService.getForControl(accountId, request.missionId());
        if (!houseId.equals(current.houseId()) || !robotId.equals(current.robotId())) {
            return ApiResponse.of(new ControlPreflight("CANCELLATION_FAILED", current,
                    "Nhiệm vụ không thuộc Robot đã chọn; chưa chuyển sang điều khiển tay."));
        }
        if (!request.confirmed()) {
            return ApiResponse.of(new ControlPreflight("CANCELLATION_DECLINED", current,
                    "Nhiệm vụ hiện tại được giữ nguyên."));
        }
        if ("CANCELLED".equals(current.status())) {
            return ApiResponse.of(new ControlPreflight("READY_FOR_TELEOP", current, "Nhiệm vụ đã dừng."));
        }
        if (java.util.Set.of("COMPLETED", "FAILED").contains(current.status())) {
            return ApiResponse.of(new ControlPreflight("CANCELLATION_FAILED", current,
                    "Nhiệm vụ đã kết thúc nhưng không được xác nhận đã hủy; chưa chuyển sang điều khiển tay."));
        }
        var updated = missionService.transition(accountId, current.id(), MissionStatus.CANCELLED,
                "Người dùng xác nhận dừng nhiệm vụ để chuyển sang điều khiển tay.");
        return ApiResponse.of("CANCELLED".equals(updated.status())
                ? new ControlPreflight("READY_FOR_TELEOP", updated, "Nhiệm vụ đã dừng; có thể bắt đầu thao tác điều khiển tay.")
                : new ControlPreflight("CANCELLATION_PENDING", updated,
                        "Đang chờ Robot xác nhận đã dừng nhiệm vụ; chưa chuyển sang điều khiển tay."));
    }

    @Operation(operationId = "postTeleop", summary = "Lái Robot bằng phím điều hướng hoặc D-Pad")
    @io.swagger.v3.oas.annotations.responses.ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Lệnh vận tốc đã được tiếp nhận và phát qua MQTT", content = @Content(schema = @Schema(implementation = ApiResponse.class), examples = @ExampleObject(value = "{\"data\":{\"queued\":true,\"robotId\":1,\"sessionId\":\"web-7a8f9c20\",\"sequence\":12,\"linearX\":0.15,\"angularZ\":0.0}}"))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400", description = "Vận tốc vượt quá giới hạn an toàn", content = @Content(schema = @Schema(implementation = ApiError.class), examples = @ExampleObject(value = BAD_REQUEST))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401", description = "Chưa đăng nhập", content = @Content(schema = @Schema(implementation = ApiError.class), examples = @ExampleObject(value = UNAUTHORIZED))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "403", description = "Không có quyền truy cập nhà", content = @Content(schema = @Schema(implementation = ApiError.class), examples = @ExampleObject(value = FORBIDDEN))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "503", description = "TELEOP_FRAME_STALE: lệnh đã quá 350 ms kể từ khi Backend nhận nên không được phát; TELEOP_UNAVAILABLE: kênh MQTT hoặc kiểm tra quyền không khả dụng", content = @Content(schema = @Schema(implementation = ApiError.class), examples = @ExampleObject(value = STALE)))
    })
    @PostMapping(value = "/api/houses/{houseId}/teleop", produces = "application/json")
    public ApiResponse<Map<String, Object>> postTeleop(
            @Parameter(description = "ID House", required = true, example = "1") @PathVariable Long houseId,
            @Valid @RequestBody TeleopRequest request,
            @Parameter(hidden = true) @AuthenticationPrincipal Jwt jwt) {
        long ingressNanos = System.nanoTime();
        long accountId = Long.parseLong(jwt.getSubject());
        var result = teleopService.dispatchTeleop(accountId, houseId, request, ingressNanos);
        return ApiResponse.of(Map.of("queued", true, "robotId", result.robotId(), "sessionId", request.sessionId(),
                "sequence", request.sequence(), "linearX", request.linearX(), "angularZ", request.angularZ()));
    }

    @MessageMapping("/houses/{houseId}/teleop")
    public void websocketTeleop(@DestinationVariable Long houseId,
                                @Valid @Payload TeleopRequest request,
                                @Header(name = TeleopService.INGRESS_HEADER, required = false) Long ingressNanos,
                                Principal principal) {
        if (principal instanceof JwtAuthenticationToken jwt) {
            long accountId = Long.parseLong(jwt.getToken().getSubject());
            try {
                teleopService.dispatchTeleop(accountId, houseId, request,
                        ingressNanos == null ? System.nanoTime() : ingressNanos);
            } catch (ApiException ex) {
                // A late frame of a held key is superseded by the next one; reporting it would end the hold.
                if ("TELEOP_FRAME_STALE".equals(ex.code())) return;
                teleopService.publishError(houseId, request.sessionId(), request.sequence(), ex.code(), ex.getMessage());
            }
        }
    }

    @Operation(operationId = "getTeleopStatus", summary = "Xem ACK Teleop gần nhất từ Robot")
    @io.swagger.v3.oas.annotations.responses.ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "ACK Teleop gần nhất của phiên", content = @Content(schema = @Schema(implementation = ApiResponse.class), examples = @ExampleObject(value = STATUS_OK))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401", description = "Chưa đăng nhập", content = @Content(schema = @Schema(implementation = ApiError.class), examples = @ExampleObject(value = UNAUTHORIZED))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "403", description = "Không có quyền truy cập nhà", content = @Content(schema = @Schema(implementation = ApiError.class), examples = @ExampleObject(value = FORBIDDEN))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "Phiên Teleop không tồn tại", content = @Content(schema = @Schema(implementation = ApiError.class), examples = @ExampleObject(value = SESSION_NOT_FOUND)))
    })
    @GetMapping(value = "/api/houses/{houseId}/teleop/status", produces = "application/json")
    public ApiResponse<TeleopService.TeleopStatus> teleopStatus(
            @Parameter(description = "ID House", required = true, example = "1") @PathVariable Long houseId,
            @Parameter(description = "Phiên Teleop do Web sinh", required = true, example = "web-7a8f9c20") @RequestParam String sessionId,
            @Parameter(hidden = true) @AuthenticationPrincipal Jwt jwt) {
        return ApiResponse.of(teleopService.status(Long.parseLong(jwt.getSubject()), houseId, sessionId));
    }
}
