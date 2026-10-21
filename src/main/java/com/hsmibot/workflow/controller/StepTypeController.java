package com.hsmibot.workflow.controller;

import com.hsmibot.common.api.ApiError;
import com.hsmibot.common.api.ApiResponse;
import com.hsmibot.workflow.dto.StepTypeDtos.StepTypeView;
import com.hsmibot.workflow.service.StepTypeCatalogService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.*;
import java.util.List;

@RestController
@RequestMapping(value = "/api/step-types", produces = "application/json")
@Tag(name = "Workflow & Mission")
@SecurityRequirement(name = "bearerAuth")
public class StepTypeController {
    private final StepTypeCatalogService service;
    public StepTypeController(StepTypeCatalogService service) { this.service = service; }

    @GetMapping
    @Operation(operationId = "listStepTypes", summary = "Liệt kê Step Type và Action")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Danh mục Step Type", content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiResponse.class), examples = @ExampleObject(value = "{\"data\":[{\"stepType\":\"NAVIGATE\",\"displayName\":\"Điều hướng\",\"actions\":[{\"action\":\"MOVE_TO_POINT\",\"owner\":\"ROBOT\",\"executable\":true,\"description\":\"Di chuyển robot tới Endpoint.\",\"fields\":[]}]}]}"))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401", description = "Chưa xác thực", content = @Content(mediaType = "application/json", schema = @Schema(ref = "#/components/schemas/ApiError"), examples = @ExampleObject(value = "{\"code\":\"UNAUTHORIZED\",\"message\":\"Vui lòng đăng nhập.\",\"fieldErrors\":{}}")))
    })
    public ApiResponse<List<StepTypeView>> list() { return ApiResponse.of(service.list()); }

    @GetMapping("/{stepType}")
    @Operation(operationId = "getStepType", summary = "Xem chi tiết Step Type")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Chi tiết Step Type", content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiResponse.class), examples = @ExampleObject(value = "{\"data\":{\"stepType\":\"NAVIGATE\",\"displayName\":\"Điều hướng\",\"actions\":[]}}"))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401", description = "Chưa xác thực", content = @Content(mediaType = "application/json", schema = @Schema(ref = "#/components/schemas/ApiError"), examples = @ExampleObject(value = "{\"code\":\"UNAUTHORIZED\",\"message\":\"Vui lòng đăng nhập.\",\"fieldErrors\":{}}"))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "Không tìm thấy Step Type", content = @Content(mediaType = "application/json", schema = @Schema(ref = "#/components/schemas/ApiError"), examples = @ExampleObject(value = "{\"code\":\"STEP_TYPE_NOT_FOUND\",\"message\":\"Không tìm thấy Step Type.\",\"fieldErrors\":{}}")))
    })
    public ApiResponse<StepTypeView> get(@PathVariable String stepType) { return ApiResponse.of(service.get(stepType)); }
}
