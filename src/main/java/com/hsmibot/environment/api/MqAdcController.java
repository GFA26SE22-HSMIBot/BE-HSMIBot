package com.hsmibot.environment.api;

import com.hsmibot.common.api.ApiResponse;
import com.hsmibot.environment.service.MqAdcMonitoring;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping(value = "/api/houses/{houseId}/mq-adc", produces = "application/json")
@Tag(name = "Cảm biến MQ", description = "Số đo ADC đã lọc, lịch sử và cấu hình ngưỡng MQ theo nhà.")
@SecurityRequirement(name = "bearerAuth")
public class MqAdcController {
    private static final String READING_RESPONSE = """
            {"data":[{"sensorType":"MQ2","unit":"ADC","adc":300,"status":"DISABLED",
              "observedAt":"2026-12-20T09:00:00Z",
              "policy":{"enabled":false,"direction":null,"warning":null,"critical":null,
                "warningClear":null,"criticalClear":null}}]}
            """;
    private static final String HISTORY_RESPONSE = """
            {"data":[{"adc":300,"status":"DISABLED","observedAt":"2026-12-20T09:00:00Z"}]}
            """;
    private static final String POLICY_RESPONSE = """
            {"data":{"enabled":false,"direction":"RISE","warning":400,"critical":600,"warningClear":350,"criticalClear":550}}
            """;
    private final MqAdcMonitoring adc;

    public MqAdcController(MqAdcMonitoring adc) { this.adc = adc; }

    @Operation(operationId = "getRobotMqAdcReadings", summary = "Xem số đo ADC mới nhất của robot")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Số đo và cấu hình từng cảm biến",
            useReturnTypeSchema = true, content = @Content(mediaType = "application/json",
            examples = @ExampleObject(value = READING_RESPONSE)))
    @GetMapping("/robots/{robotId}")
    public ApiResponse<List<MqAdcMonitoring.Reading>> readings(@Parameter(hidden = true) @AuthenticationPrincipal Jwt jwt,
            @PathVariable Long houseId, @PathVariable Long robotId) {
        return ApiResponse.of(adc.readings(Long.valueOf(jwt.getSubject()), houseId, robotId));
    }

    @Operation(operationId = "getRobotMqAdcHistory", summary = "Xem lịch sử ADC của cảm biến")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Các mẫu mới nhất của cảm biến",
            useReturnTypeSchema = true, content = @Content(mediaType = "application/json",
            examples = @ExampleObject(value = HISTORY_RESPONSE)))
    @GetMapping("/robots/{robotId}/{sensor}/history")
    public ApiResponse<List<MqAdcMonitoring.HistoryPoint>> history(@Parameter(hidden = true) @AuthenticationPrincipal Jwt jwt,
            @PathVariable Long houseId, @PathVariable Long robotId, @PathVariable MqAdcMonitoring.Sensor sensor) {
        return ApiResponse.of(adc.history(Long.valueOf(jwt.getSubject()), houseId, robotId, sensor));
    }

    @Operation(operationId = "updateMqAdcPolicy", summary = "Lưu ngưỡng ADC do chủ nhà cấu hình")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Cấu hình ngưỡng đã lưu",
            useReturnTypeSchema = true, content = @Content(mediaType = "application/json",
            examples = @ExampleObject(value = POLICY_RESPONSE)))
    @PutMapping("/policies/{sensor}")
    public ApiResponse<MqAdcMonitoring.Policy> policy(@Parameter(hidden = true) @AuthenticationPrincipal Jwt jwt, @PathVariable Long houseId,
            @PathVariable MqAdcMonitoring.Sensor sensor, @RequestBody MqAdcMonitoring.Policy policy) {
        return ApiResponse.of(adc.configure(Long.valueOf(jwt.getSubject()), houseId, sensor, policy));
    }
}
