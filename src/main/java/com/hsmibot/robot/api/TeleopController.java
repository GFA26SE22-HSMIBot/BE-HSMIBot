package com.hsmibot.robot.api;

import com.hsmibot.common.api.ApiError;
import com.hsmibot.common.api.ApiException;
import com.hsmibot.common.api.ApiResponse;
import com.hsmibot.robot.service.TeleopService;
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

    public TeleopController(TeleopService teleopService) {
        this.teleopService = teleopService;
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
