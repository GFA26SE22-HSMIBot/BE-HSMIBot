package com.hsmibot.robot.api;

import com.hsmibot.common.api.ApiError;
import com.hsmibot.common.api.ApiException;
import com.hsmibot.common.api.ApiResponse;
import com.hsmibot.robot.service.RobotCameraRelay;
import com.hsmibot.robot.service.RobotCameraSettings;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

@RestController
@RequestMapping("/api")
@Tag(name="Robot",description="Đăng ký robot của House và trạng thái từ MQTT telemetry; trạng thái chỉ để hiển thị, không cấp quyền điều khiển.")
@SecurityRequirement(name="bearerAuth")
public class RobotCameraController {
    private static final String JSON = "application/json";
    private static final String CAMERA_STATUS = "{\"robotId\":5,\"status\":\"AVAILABLE\",\"cameraConnected\":true,\"streamAvailable\":true,\"lastFrameAgeMs\":45}";
    private final RobotCameraRelay relay;
    private final RobotCameraSettings settings;
    public RobotCameraController(RobotCameraRelay relay, RobotCameraSettings settings) { this.relay = relay; this.settings = settings; }

    @Operation(operationId="streamRobotCamera",summary="Xem camera trực tiếp của robot (MJPEG)")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="200",description="multipart/x-mixed-replace, boundary hsmibotframe, mỗi phần là một ảnh image/jpeg. "
            + "Kết nối tự đóng khi camera ngừng gửi hình hoặc sau thời lượng tối đa của phiên (mặc định 10 phút); client mở lại để tiếp tục. "
            + "Gửi Bearer JWT trong header (fetch), không đặt token trong URL.",
            content=@Content(mediaType="multipart/x-mixed-replace",schema=@Schema(type="string",format="binary"))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="401",description="JWT thiếu hoặc hết hạn",content=@Content(mediaType=JSON,schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"UNAUTHORIZED\",\"message\":\"Vui lòng đăng nhập lại.\",\"fieldErrors\":{}}"))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="403",description="Không phải thành viên ACTIVE của House, ADMIN, hoặc MEMBER khi House tắt memberLiveViewEnabled",content=@Content(mediaType=JSON,schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"HOUSE_POLICY_DENIED\",\"message\":\"Chính sách House không cho phép thao tác này.\",\"fieldErrors\":{}}"))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="404",description="Không có robot (ROBOT_NOT_FOUND) hoặc robot chưa cấu hình camera (CAMERA_NOT_CONFIGURED)",content=@Content(mediaType=JSON,schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"CAMERA_NOT_CONFIGURED\",\"message\":\"Robot chưa được cấu hình camera trực tiếp.\",\"fieldErrors\":{}}"))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="503",description="Camera không gửi hình trong thời gian chờ (CAMERA_UNAVAILABLE) hoặc đủ số người xem (CAMERA_BUSY)",content=@Content(mediaType=JSON,schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"CAMERA_UNAVAILABLE\",\"message\":\"Không nhận được hình ảnh từ camera robot.\",\"fieldErrors\":{}}")))
    })
    @GetMapping("/robots/{robotId}/camera/stream")
    public void stream(@Parameter(hidden=true) @AuthenticationPrincipal Jwt jwt,
            @Parameter(description="ID robot trong database",required=true,example="5") @PathVariable Long robotId,
            @Parameter(hidden=true) HttpServletResponse response) throws IOException, InterruptedException {
        try (var viewer = relay.open(Long.valueOf(jwt.getSubject()), robotId)) {
            // Wait for a real frame before committing 200, so an offline camera is a JSON error, not an empty stream.
            byte[] frame = viewer.next(settings.getFrameTimeout().plus(settings.getConnectTimeout()));
            if (frame == null)
                throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "CAMERA_UNAVAILABLE", "Không nhận được hình ảnh từ camera robot.");
            response.setStatus(200);
            response.setContentType("multipart/x-mixed-replace; boundary=" + RobotCameraRelay.BOUNDARY);
            response.setHeader("Cache-Control", "no-store");
            response.setHeader("X-Accel-Buffering", "no"); // reverse proxies must not buffer a live stream
            var out = response.getOutputStream();
            long deadline = System.nanoTime() + settings.getMaxSession().toNanos();
            try {
                while (frame != null) {
                    part(out, frame);
                    frame = System.nanoTime() < deadline ? viewer.next(settings.getFrameTimeout()) : null;
                }
            } catch (IOException browserClosed) {
                // The viewer left; closing it below releases the shared upstream when nobody is watching.
            }
        }
    }

    private static void part(OutputStream out, byte[] jpeg) throws IOException {
        out.write(("--" + RobotCameraRelay.BOUNDARY + "\r\nContent-Type: image/jpeg\r\nContent-Length: " + jpeg.length + "\r\n\r\n")
                .getBytes(StandardCharsets.US_ASCII));
        out.write(jpeg);
        out.write("\r\n".getBytes(StandardCharsets.US_ASCII));
        out.flush();
    }

    public record CameraStatusDto(
            @Schema(description="ID robot trong database", example="5") Long robotId,
            @Schema(description="AVAILABLE (đang relay frame), STREAM_UNAVAILABLE (Robot trả lời /health nhưng chưa có viewer), CAMERA_DISCONNECTED (Robot không trả lời /health)", example="AVAILABLE") String status,
            @Schema(description="Robot camera trả lời /health trong thời gian chờ", example="true") boolean cameraConnected,
            @Schema(description="Backend có thể mở stream ngay", example="true") boolean streamAvailable,
            @Schema(description="Tuổi của frame gần nhất tính bằng ms", example="45") Long lastFrameAgeMs
    ) {}

    public record CameraStatusResponse(CameraStatusDto data) {}

    @Operation(operationId="getCameraStatus",summary="Xem trạng thái camera trực tiếp của robot")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="200",description="Trạng thái camera trực tiếp",content=@Content(mediaType="application/json",schema=@Schema(implementation=CameraStatusResponse.class),examples=@ExampleObject(value="{\"data\":"+CAMERA_STATUS+"}"))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="401",description="JWT thiếu hoặc hết hạn",content=@Content(mediaType=JSON,schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"UNAUTHORIZED\",\"message\":\"Vui lòng đăng nhập lại.\",\"fieldErrors\":{}}"))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="403",description="Không phải thành viên ACTIVE hoặc chính sách House từ chối",content=@Content(mediaType=JSON,schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"HOUSE_POLICY_DENIED\",\"message\":\"Chính sách House không cho phép thao tác này.\",\"fieldErrors\":{}}"))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="404",description="Không có robot hoặc chưa cấu hình camera",content=@Content(mediaType=JSON,schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"CAMERA_NOT_CONFIGURED\",\"message\":\"Robot chưa được cấu hình camera trực tiếp.\",\"fieldErrors\":{}}"))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="503",description="Camera trực tiếp bị tắt trên Backend",content=@Content(mediaType=JSON,schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"CAMERA_DISABLED\",\"message\":\"Camera trực tiếp đang tắt trên Backend.\",\"fieldErrors\":{}}")))
    })
    @GetMapping("/robots/{robotId}/camera/status")
    public ApiResponse<CameraStatusDto> cameraStatus(
            @Parameter(hidden=true) @AuthenticationPrincipal Jwt jwt,
            @Parameter(description="ID robot trong database",required=true,example="5") @PathVariable Long robotId) {
        Long accountId = Long.valueOf(jwt.getSubject());
        // Throws CAMERA_DISABLED / CAMERA_NOT_CONFIGURED before anything is reported, so reaching
        // this point already means the camera is enabled and configured for that robot.
        relay.getAccess().requireViewable(accountId, robotId);
        var state = relay.liveState(robotId);
        String status;
        boolean connected;
        boolean streamAvailable;
        if (state.upstreamActive() && state.lastFrameAgeMs() != null
                && state.lastFrameAgeMs() <= settings.getFrameTimeout().toMillis()) {
            status = "AVAILABLE"; // a viewer is attached and frames are arriving
            connected = true;
            streamAvailable = true;
        } else if (relay.cameraReachable(robotId)) {
            // Configured and answering GET /health, but not currently relaying frames. A bounded
            // probe is the only honest answer here; configuration alone proves nothing.
            status = "STREAM_UNAVAILABLE";
            connected = true;
            streamAvailable = true;
        } else {
            status = "CAMERA_DISCONNECTED";
            connected = false;
            streamAvailable = false;
        }
        return ApiResponse.of(new CameraStatusDto(
                robotId, status, connected, streamAvailable, state.lastFrameAgeMs()));
    }
}
