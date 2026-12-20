package com.hsmibot.environment.api;

import com.hsmibot.common.api.ApiResponse;
import com.hsmibot.environment.service.MqAdcMonitoring;
import java.util.List;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/houses/{houseId}/mq-adc")
public class MqAdcController {
    private final MqAdcMonitoring adc;

    public MqAdcController(MqAdcMonitoring adc) { this.adc = adc; }

    @GetMapping("/robots/{robotId}")
    public ApiResponse<List<MqAdcMonitoring.Reading>> readings(@AuthenticationPrincipal Jwt jwt,
            @PathVariable Long houseId, @PathVariable Long robotId) {
        return ApiResponse.of(adc.readings(Long.valueOf(jwt.getSubject()), houseId, robotId));
    }

    @GetMapping("/robots/{robotId}/{sensor}/history")
    public ApiResponse<List<MqAdcMonitoring.HistoryPoint>> history(@AuthenticationPrincipal Jwt jwt,
            @PathVariable Long houseId, @PathVariable Long robotId, @PathVariable MqAdcMonitoring.Sensor sensor) {
        return ApiResponse.of(adc.history(Long.valueOf(jwt.getSubject()), houseId, robotId, sensor));
    }

    @PutMapping("/policies/{sensor}")
    public ApiResponse<MqAdcMonitoring.Policy> policy(@AuthenticationPrincipal Jwt jwt, @PathVariable Long houseId,
            @PathVariable MqAdcMonitoring.Sensor sensor, @RequestBody MqAdcMonitoring.Policy policy) {
        return ApiResponse.of(adc.configure(Long.valueOf(jwt.getSubject()), houseId, sensor, policy));
    }
}
