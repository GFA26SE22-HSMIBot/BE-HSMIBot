package com.hsmibot.house.controller;

import com.hsmibot.common.api.ApiError;
import com.hsmibot.common.api.ApiResponse;
import com.hsmibot.common.security.CurrentAccountResolver;
import com.hsmibot.house.dto.NavigationSpeedDtos.View;
import com.hsmibot.house.dto.NavigationSpeedDtos.Write;
import com.hsmibot.house.service.HouseNavigationSpeedService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.security.Principal;

@RestController
@Validated
@RequestMapping(value = "/api/houses/{houseId}/navigation-speed", produces = "application/json")
@Tag(name = "House Management")
@SecurityRequirement(name = "bearerAuth")
@ApiResponses({
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Thành công",
        content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiResponse.class),
            examples = @ExampleObject(value = "{\"data\":{\"houseId\":1,\"normalMaxLinear\":0.20,\"normalMaxAngular\":0.50,\"restrictedMaxLinear\":0.15,\"restrictedMaxAngular\":0.50}}"))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400", description = "INVALID_NAVIGATION_SPEED hoặc validation field",
        content = @Content(schema = @Schema(implementation = ApiError.class),
            examples = @ExampleObject(value = "{\"code\":\"INVALID_NAVIGATION_SPEED\",\"message\":\"Tốc độ di chuyển khu vực giới hạn không được cao hơn khu vực thường.\",\"fieldErrors\":{}}"))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401", description = "UNAUTHORIZED",
        content = @Content(schema = @Schema(implementation = ApiError.class),
            examples = @ExampleObject(value = "{\"code\":\"UNAUTHORIZED\",\"message\":\"Vui lòng đăng nhập lại.\",\"fieldErrors\":{}}"))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "403", description = "HOUSE_ACCESS_DENIED hoặc HOUSE_OWNER_REQUIRED",
        content = @Content(schema = @Schema(implementation = ApiError.class),
            examples = @ExampleObject(value = "{\"code\":\"HOUSE_OWNER_REQUIRED\",\"message\":\"Chỉ chủ sở hữu được thực hiện thao tác này.\",\"fieldErrors\":{}}"))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "HOUSE_NOT_FOUND",
        content = @Content(schema = @Schema(implementation = ApiError.class),
            examples = @ExampleObject(value = "{\"code\":\"HOUSE_NOT_FOUND\",\"message\":\"Không tìm thấy nhà.\",\"fieldErrors\":{}}")))
})
public class HouseNavigationSpeedController {
    private final HouseNavigationSpeedService service;
    private final CurrentAccountResolver accounts;

    public HouseNavigationSpeedController(HouseNavigationSpeedService service, CurrentAccountResolver accounts) {
        this.service = service;
        this.accounts = accounts;
    }

    @GetMapping
    @Operation(operationId = "getHouseNavigationSpeed", summary = "Xem tốc độ nhiệm vụ của House")
    public ApiResponse<View> get(
            @Parameter(hidden = true) Principal principal,
            @Parameter(description = "ID House trong phạm vi được phép", example = "1") @PathVariable @Positive Long houseId) {
        return ApiResponse.of(service.get(accounts.resolve(principal, null), houseId));
    }

    @PutMapping
    @Operation(operationId = "updateHouseNavigationSpeed", summary = "OWNER lưu tốc độ nhiệm vụ của House")
    public ApiResponse<View> put(
            @Parameter(hidden = true) Principal principal,
            @Parameter(description = "ID House thuộc quyền sở hữu", example = "1") @PathVariable @Positive Long houseId,
            @Valid @RequestBody Write request) {
        return ApiResponse.of(service.update(accounts.resolve(principal, null), houseId, request));
    }
}
