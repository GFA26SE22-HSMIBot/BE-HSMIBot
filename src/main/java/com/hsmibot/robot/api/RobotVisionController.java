package com.hsmibot.robot.api;

import com.hsmibot.common.api.ApiError;
import com.hsmibot.common.api.ApiException;
import com.hsmibot.common.api.ApiResponse;
import com.hsmibot.robot.service.RobotCameraAccess;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;

@RestController
@Tag(name = "Robot")
@SecurityRequirement(name = "bearerAuth")
public class RobotVisionController {
    private final RobotCameraAccess access;
    private final byte[] signingKey;

    public RobotVisionController(RobotCameraAccess access, @Value("${VISION_WS_SIGNING_KEY:}") String signingKey) {
        this.access = access;
        this.signingKey = signingKey.getBytes(StandardCharsets.UTF_8);
    }

    public record Ticket(
            @Schema(description = "Vé WebSocket giới hạn theo robot, truyền trong danh sách subprotocol", requiredMode = Schema.RequiredMode.REQUIRED)
            String token,
            @Schema(description = "Thời điểm hết hạn UTC", requiredMode = Schema.RequiredMode.REQUIRED)
            Instant expiresAt) {}

    public record TicketEnvelope(Ticket data) {}

    @Operation(operationId = "createRobotVisionTicket", summary = "Cấp vé xem nhận diện trực tiếp")
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Vé có thời hạn 120 giây",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = TicketEnvelope.class),
                            examples = @ExampleObject(value = "{\"data\":{\"token\":\"vision-ticket\",\"expiresAt\":\"2027-01-01T00:02:00Z\"}}"))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401", description = "Cần đăng nhập",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class),
                            examples = @ExampleObject(value = "{\"code\":\"UNAUTHORIZED\",\"message\":\"Vui lòng đăng nhập lại.\",\"fieldErrors\":{}}"))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "403", description = "Thiếu quyền xem camera của House",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class),
                            examples = @ExampleObject(value = "{\"code\":\"HOUSE_POLICY_DENIED\",\"message\":\"Chính sách House không cho phép thao tác này.\",\"fieldErrors\":{}}"))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "Robot hoặc camera chưa được cấu hình",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class),
                            examples = @ExampleObject(value = "{\"code\":\"ROBOT_NOT_FOUND\",\"message\":\"Không tìm thấy robot.\",\"fieldErrors\":{}}"))),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "503", description = "Camera hoặc nhận diện trực tiếp chưa bật",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class),
                            examples = @ExampleObject(value = "{\"code\":\"VISION_REALTIME_DISABLED\",\"message\":\"Nhận diện trực tiếp chưa được bật.\",\"fieldErrors\":{}}")))
    })
    @PostMapping(value = "/api/robots/{robotId}/vision-ticket", produces = "application/json")
    public ResponseEntity<ApiResponse<Ticket>> ticket(
            @Parameter(hidden = true) @AuthenticationPrincipal Jwt jwt,
            @Parameter(description = "ID robot cần xem", required = true, example = "5") @PathVariable Long robotId) {
        access.requireViewable(Long.valueOf(jwt.getSubject()), robotId);
        if (signingKey.length < 32) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "VISION_REALTIME_DISABLED",
                    "Nhận diện trực tiếp chưa được bật.");
        }
        long expires = Instant.now().getEpochSecond() + 120;
        String payload = robotId + "." + expires + "." + UUID.randomUUID().toString().replace("-", "");
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.of(new Ticket(payload + "." + signature(payload), Instant.ofEpochSecond(expires))));
    }

    private String signature(String payload) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(signingKey, "HmacSHA256"));
            return Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(mac.doFinal(payload.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException failure) {
            throw new IllegalStateException("Vision WebSocket signing failed", failure);
        }
    }
}
