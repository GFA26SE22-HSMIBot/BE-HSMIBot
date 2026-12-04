package com.hsmibot.person;

import com.hsmibot.common.api.ApiResponse;
import com.hsmibot.common.security.CurrentAccountResolver;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import io.swagger.v3.oas.annotations.media.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;

@RestController
@RequestMapping("/api/houses/{houseId}/person-detection")
@Tag(name = "House Management")
@SecurityRequirement(name = "bearerAuth")
public class PersonConfigurationController {
    private final PersonConfigurationService service;
    private final CurrentAccountResolver accounts;

    public PersonConfigurationController(PersonConfigurationService service, CurrentAccountResolver accounts) {
        this.service = service;
        this.accounts = accounts;
    }

    public record Update(@NotNull Boolean enabled) {}

    @GetMapping
    @Operation(summary = "Xem cấu hình giám sát người của House")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", content = @Content(mediaType = "application/json", schema = @Schema(implementation = com.hsmibot.common.api.ApiResponse.class), examples = @ExampleObject(value = "{\"data\":{\"enabled\":false,\"sourceMode\":\"AUTO\",\"samplingFps\":1}}")))
    public ApiResponse<PersonConfigurationService.View> get(Principal principal, @PathVariable Long houseId) {
        return ApiResponse.of(service.get(accounts.resolve(principal, null), houseId));
    }

    @PutMapping
    @Operation(summary = "Chủ nhà bật hoặc tắt giám sát người")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", content = @Content(mediaType = "application/json", schema = @Schema(implementation = com.hsmibot.common.api.ApiResponse.class), examples = @ExampleObject(value = "{\"data\":{\"enabled\":true,\"sourceMode\":\"AUTO\",\"samplingFps\":1}}")))
    public ApiResponse<PersonConfigurationService.View> put(Principal principal, @PathVariable Long houseId,
            @Valid @RequestBody Update request) {
        return ApiResponse.of(service.update(accounts.resolve(principal, null), houseId, request.enabled()));
    }

    @GetMapping("/robots/{robotId}/status")
    @Operation(summary = "Xem trạng thái thực tế của bộ phát hiện người")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", content = @Content(mediaType = "application/json", schema = @Schema(implementation = com.hsmibot.common.api.ApiResponse.class), examples = @ExampleObject(value = "{\"data\":{\"status\":\"RUNNING\",\"source\":\"RGB\"}}")))
    public ApiResponse<PersonConfigurationService.WorkerStatus> status(Principal principal,
            @PathVariable Long houseId, @PathVariable Long robotId) {
        return ApiResponse.of(service.status(accounts.resolve(principal, null), houseId, robotId));
    }
}
