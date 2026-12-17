package com.hsmibot.robot.api;

import com.hsmibot.common.api.ApiError;
import com.hsmibot.common.api.ApiResponse;
import com.hsmibot.robot.service.RobotService;
import com.hsmibot.robot.service.RobotTelemetryService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import java.util.List;

@RestController
@RequestMapping(value="/api",produces="application/json")
@Tag(name="Robot",description="Đăng ký robot của House và trạng thái từ MQTT telemetry; trạng thái chỉ để hiển thị, không cấp quyền điều khiển.")
@SecurityRequirement(name="bearerAuth")
public class RobotController {
    private static final String ROBOT = "{\"robotId\":5,\"houseId\":1,\"robotName\":\"HSMIBot phòng khách\",\"serialNumber\":\"HSMI-PI5-0001\","
            + "\"model\":\"HSMIBot-MK1\",\"status\":\"OFFLINE\",\"currentMapId\":3,\"lastSeenAt\":null}";
    private static final String STATUS = "{\"robotId\":5,\"online\":true,\"source\":\"MQTT\",\"lastSeenAt\":\"2026-10-28T12:00:01Z\","
            + "\"sentAt\":\"2026-10-28T12:00:00.950Z\",\"pose\":{\"frameId\":\"map\",\"x\":1.25,\"y\":-0.4,\"yaw\":1.57,\"ageMs\":120},"
            + "\"batteryMillivolts\":7900,\"batteryVoltage\":7.90,\"batteryLevel\":null,"
            + "\"navigation\":{\"armed\":true,\"faulted\":false,\"graphReady\":true},"
            + "\"plan\":{\"frameId\":\"map\",\"ageMs\":300,\"points\":[{\"x\":1.25,\"y\":-0.4},{\"x\":1.6,\"y\":-0.1},{\"x\":2.0,\"y\":0.3}]},"
            + "\"environment\":{\"receivedAt\":\"2026-10-28T12:00:01Z\",\"sampleAgeMs\":420,"
            + "\"mq2RawAdc\":{\"status\":\"LIVE\",\"value\":213,\"unit\":\"ADC_COUNT\",\"metric\":\"SMOKE\",\"ageMs\":1420},"
            + "\"mq135RawAdc\":{\"status\":\"LIVE\",\"value\":198,\"unit\":\"ADC_COUNT\",\"metric\":\"AIR_QUALITY\",\"ageMs\":1420},"
            + "\"temperatureC\":{\"status\":\"LIVE\",\"value\":27.4,\"unit\":\"CELSIUS\",\"metric\":\"TEMPERATURE\",\"ageMs\":1420},"
            + "\"humidityPct\":{\"status\":\"UNAVAILABLE\",\"value\":null,\"unit\":\"PERCENT\",\"metric\":\"HUMIDITY\",\"ageMs\":null}},"
            + "\"localization\":{\"status\":\"UNVERIFIED\",\"startPose\":\"CONFIGURED\",\"amcl\":\"ACTIVE\",\"ageMs\":400,"
            + "\"covariance\":{\"x\":0.21,\"y\":0.18,\"yaw\":0.12},\"live\":true},"
            + "\"mode\":{\"mode\":\"NAVIGATION\",\"state\":\"ACTIVE\",\"activeMap\":\"map_apartment_20261104\",\"previousMap\":null,"
            + "\"maps\":[\"map_apartment_20261104\"],\"lastRequestId\":null,\"lastResult\":\"MODE_ACTIVE\",\"ageMs\":800,\"live\":true},"
            + "\"host\":{\"ageMs\":0,\"hostname\":\"hsmibot\",\"model\":\"Raspberry Pi 5 Model B Rev 1.0\",\"serial\":\"d83add36a1b2c3d4\","
            + "\"cpuCount\":4,\"cpuPercent\":18.4,\"cpuTempC\":47.2,\"memoryPercent\":41.5,\"uptimeSeconds\":86421}}";
    private static final String UNAUTHORIZED = "{\"code\":\"UNAUTHORIZED\",\"message\":\"Vui lòng đăng nhập lại.\",\"fieldErrors\":{}}";
    private static final String DENIED = "{\"code\":\"HOUSE_ACCESS_DENIED\",\"message\":\"Bạn không có quyền truy cập nhà này.\",\"fieldErrors\":{}}";
    private final RobotService robots;
    private final RobotTelemetryService telemetry;
    public RobotController(RobotService robots, RobotTelemetryService telemetry) { this.robots = robots; this.telemetry = telemetry; }

    @Operation(operationId="createHouseRobot",summary="Đăng ký robot cho House")
    @io.swagger.v3.oas.annotations.responses.ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="201",description="Robot OFFLINE, gắn Map READY hiện có của House",useReturnTypeSchema=true,content=@Content(examples=@ExampleObject(value="{\"data\":"+ROBOT+"}"))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="400",description="Thiếu tên hoặc serial",content=@Content(schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"VALIDATION_FAILED\",\"message\":\"Thông tin không hợp lệ.\",\"fieldErrors\":{\"serialNumber\":\"must not be blank\"}}"))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="401",description="JWT thiếu hoặc hết hạn",content=@Content(schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value=UNAUTHORIZED))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="403",description="Chỉ OWNER ACTIVE của House",content=@Content(schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"HOUSE_OWNER_REQUIRED\",\"message\":\"Chỉ chủ sở hữu được thực hiện thao tác này.\",\"fieldErrors\":{}}"))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="409",description="Serial đã đăng ký",content=@Content(schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"ROBOT_SERIAL_EXISTS\",\"message\":\"Số serial robot đã được đăng ký.\",\"fieldErrors\":{}}")))
    })
    @PostMapping("/houses/{houseId}/robots") @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<RobotService.View> create(@Parameter(hidden=true) @AuthenticationPrincipal Jwt jwt,
            @Parameter(description="ID House",required=true,example="1") @PathVariable Long houseId,
            @Valid @RequestBody RobotService.Create body) {
        return ApiResponse.of(robots.create(Long.valueOf(jwt.getSubject()), houseId, body));
    }

    @Operation(operationId="listHouseRobots",summary="Liệt kê robot của House")
    @io.swagger.v3.oas.annotations.responses.ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="200",description="Robot theo thứ tự ID",useReturnTypeSchema=true,content=@Content(examples=@ExampleObject(value="{\"data\":["+ROBOT+"]}"))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="401",description="JWT thiếu hoặc hết hạn",content=@Content(schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value=UNAUTHORIZED))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="403",description="Không phải thành viên ACTIVE của House",content=@Content(schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value=DENIED)))
    })
    @GetMapping("/houses/{houseId}/robots")
    public ApiResponse<List<RobotService.View>> list(@Parameter(hidden=true) @AuthenticationPrincipal Jwt jwt,
            @Parameter(description="ID House",required=true,example="1") @PathVariable Long houseId) {
        return ApiResponse.of(robots.list(Long.valueOf(jwt.getSubject()), houseId));
    }

    @Operation(operationId="getRobotStatus",summary="Xem trạng thái online, vị trí và pin của robot")
    @io.swagger.v3.oas.annotations.responses.ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="200",description="online=false khi quá cửa sổ telemetry; source=DATABASE khi Backend chưa nhận telemetry từ lúc khởi động",useReturnTypeSchema=true,content=@Content(examples=@ExampleObject(value="{\"data\":"+STATUS+"}"))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="401",description="JWT thiếu hoặc hết hạn",content=@Content(schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value=UNAUTHORIZED))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="403",description="Không phải thành viên ACTIVE của House chứa robot",content=@Content(schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value=DENIED))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="404",description="Không có robot",content=@Content(schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"ROBOT_NOT_FOUND\",\"message\":\"Không tìm thấy robot.\",\"fieldErrors\":{}}")))
    })
    @GetMapping("/robots/{robotId}/status")
    public ApiResponse<RobotTelemetryService.Status> status(@Parameter(hidden=true) @AuthenticationPrincipal Jwt jwt,
            @Parameter(description="ID robot trong database",required=true,example="5") @PathVariable Long robotId) {
        return ApiResponse.of(telemetry.status(Long.valueOf(jwt.getSubject()), robotId));
    }

    @Operation(operationId="listHouseRobotStatus",summary="Liệt kê trạng thái các robot của House")
    @io.swagger.v3.oas.annotations.responses.ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="200",description="Robot theo thứ tự ID; client đọc lại định kỳ để cập nhật",useReturnTypeSchema=true,content=@Content(examples=@ExampleObject(value="{\"data\":["+STATUS+"]}"))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="401",description="JWT thiếu hoặc hết hạn",content=@Content(schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value=UNAUTHORIZED))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="403",description="Không phải thành viên ACTIVE của House",content=@Content(schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value=DENIED)))
    })
    @GetMapping("/houses/{houseId}/robots/status")
    public ApiResponse<List<RobotTelemetryService.Status>> houseStatus(@Parameter(hidden=true) @AuthenticationPrincipal Jwt jwt,
            @Parameter(description="ID House",required=true,example="1") @PathVariable Long houseId) {
        return ApiResponse.of(telemetry.houseStatus(Long.valueOf(jwt.getSubject()), houseId));
    }
}
