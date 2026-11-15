package com.hsmibot.mapping.controller;

import com.hsmibot.common.api.ApiError;
import com.hsmibot.common.api.ApiResponse;
import com.hsmibot.mapping.dto.MappingDtos.BlueprintVersionView;
import com.hsmibot.mapping.dto.MappingDtos.BlueprintView;
import com.hsmibot.mapping.dto.MappingDtos.SaveBlueprintRequest;
import com.hsmibot.mapping.service.MapBlueprintService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping(value = "/api/houses/{houseId}/maps/{mapId}/blueprint", produces = "application/json")
@Tag(name = "Mapping")
@SecurityRequirement(name = "bearerAuth")
public class MapBlueprintController {

    private static final String ERR_INVALID = "{\"code\":\"INVALID_REQUEST\",\"message\":\"ID phải là số dương.\",\"fieldErrors\":{}}";
    private static final String ERR_UNAUTHORIZED = "{\"code\":\"UNAUTHORIZED\",\"message\":\"Vui lòng đăng nhập lại.\",\"fieldErrors\":{}}";
    private static final String ERR_DENIED = "{\"code\":\"HOUSE_ACCESS_DENIED\",\"message\":\"Bạn không có quyền truy cập nhà này.\",\"fieldErrors\":{}}";
    private static final String ERR_OWNER = "{\"code\":\"HOUSE_OWNER_REQUIRED\",\"message\":\"Chỉ chủ sở hữu được thực hiện thao tác này.\",\"fieldErrors\":{}}";
    private static final String ERR_MAP_NOT_FOUND = "{\"code\":\"MAP_NOT_FOUND\",\"message\":\"Không tìm thấy Map trong House này.\",\"fieldErrors\":{}}";
    private static final String EXAMPLE_BLUEPRINT = "{\"data\":{\"mapId\":102,\"houseId\":10,\"blueprintJson\":\"{\\\"version\\\":1,\\\"rooms\\\":[]}\",\"draftBlueprintJson\":\"{\\\"version\\\":1,\\\"rooms\\\":[]}\",\"draftStatus\":\"APPLIED\",\"appliedVersionId\":15,\"latestVersionId\":15,\"updatedAt\":\"2026-11-15T09:00:00Z\"}}";

    private final MapBlueprintService service;

    public MapBlueprintController(MapBlueprintService service) {
        this.service = service;
    }

    private static Long accountId(Jwt jwt) {
        return Long.valueOf(jwt.getSubject());
    }

    @Operation(operationId = "getMapBlueprint", summary = "Lấy bản vẽ 2D của Map")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Thành công", useReturnTypeSchema = true, content = @Content(mediaType = "application/json", examples = @ExampleObject(value = EXAMPLE_BLUEPRINT))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400", description = "INVALID_REQUEST", content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class), examples = @ExampleObject(value = ERR_INVALID))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401", description = "UNAUTHORIZED", content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class), examples = @ExampleObject(value = ERR_UNAUTHORIZED))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "403", description = "HOUSE_ACCESS_DENIED", content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class), examples = @ExampleObject(value = ERR_DENIED))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "HOUSE_NOT_FOUND, MAP_NOT_FOUND", content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class), examples = @ExampleObject(value = ERR_MAP_NOT_FOUND)))
    })
    @GetMapping
    public ApiResponse<BlueprintView> getBlueprint(
            @Parameter(hidden = true) @AuthenticationPrincipal Jwt jwt,
            @Parameter(description = "ID House; MEMBER hoặc OWNER đều xem được", required = true, example = "10") @PathVariable Long houseId,
            @Parameter(description = "ID bản đồ SLAM thuộc House", required = true, example = "102") @PathVariable Long mapId) {
        return ApiResponse.of(service.getBlueprint(accountId(jwt), houseId, mapId));
    }

    @Operation(operationId = "saveMapBlueprint", summary = "Lưu nháp hoặc áp dụng bản vẽ 2D")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Lưu thành công", useReturnTypeSchema = true, content = @Content(mediaType = "application/json", examples = @ExampleObject(value = EXAMPLE_BLUEPRINT))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400", description = "INVALID_REQUEST hoặc VALIDATION_FAILED", content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class), examples = @ExampleObject(value = "{\"code\":\"VALIDATION_FAILED\",\"message\":\"Bản vẽ 2D phải là JSON object hợp lệ.\",\"fieldErrors\":{}}"))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401", description = "UNAUTHORIZED", content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class), examples = @ExampleObject(value = ERR_UNAUTHORIZED))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "403", description = "HOUSE_OWNER_REQUIRED hoặc HOUSE_ACCESS_DENIED", content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class), examples = @ExampleObject(value = ERR_OWNER))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "HOUSE_NOT_FOUND, MAP_NOT_FOUND", content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class), examples = @ExampleObject(value = ERR_MAP_NOT_FOUND)))
    })
    @PutMapping(consumes = "application/json")
    public ApiResponse<BlueprintView> saveBlueprint(
            @Parameter(hidden = true) @AuthenticationPrincipal Jwt jwt,
            @Parameter(description = "ID House; chỉ OWNER", required = true, example = "10") @PathVariable Long houseId,
            @Parameter(description = "ID bản đồ SLAM thuộc House", required = true, example = "102") @PathVariable Long mapId,
            @Valid @RequestBody SaveBlueprintRequest request) {
        return ApiResponse.of(service.saveBlueprint(accountId(jwt), houseId, mapId, request));
    }

    @Operation(operationId = "listMapBlueprintVersions", summary = "Danh sách lịch sử phiên bản bản vẽ 2D")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Thành công", useReturnTypeSchema = true, content = @Content(mediaType = "application/json", examples = @ExampleObject(value = "{\"data\":[]}"))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400", description = "INVALID_REQUEST", content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class), examples = @ExampleObject(value = ERR_INVALID))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401", description = "UNAUTHORIZED", content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class), examples = @ExampleObject(value = ERR_UNAUTHORIZED))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "403", description = "HOUSE_ACCESS_DENIED", content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class), examples = @ExampleObject(value = ERR_DENIED))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "HOUSE_NOT_FOUND, MAP_NOT_FOUND", content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class), examples = @ExampleObject(value = ERR_MAP_NOT_FOUND)))
    })
    @GetMapping("/versions")
    public ApiResponse<List<BlueprintVersionView>> listVersions(
            @Parameter(hidden = true) @AuthenticationPrincipal Jwt jwt,
            @Parameter(description = "ID House; MEMBER hoặc OWNER đều xem được", required = true, example = "10") @PathVariable Long houseId,
            @Parameter(description = "ID bản đồ SLAM thuộc House", required = true, example = "102") @PathVariable Long mapId) {
        return ApiResponse.of(service.listVersions(accountId(jwt), houseId, mapId));
    }

    @Operation(operationId = "restoreMapBlueprintVersion", summary = "Khôi phục một phiên bản bản vẽ 2D cũ")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Khôi phục thành công", useReturnTypeSchema = true, content = @Content(mediaType = "application/json", examples = @ExampleObject(value = EXAMPLE_BLUEPRINT))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400", description = "INVALID_REQUEST", content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class), examples = @ExampleObject(value = ERR_INVALID))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401", description = "UNAUTHORIZED", content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class), examples = @ExampleObject(value = ERR_UNAUTHORIZED))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "403", description = "HOUSE_OWNER_REQUIRED hoặc HOUSE_ACCESS_DENIED", content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class), examples = @ExampleObject(value = ERR_OWNER))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "HOUSE_NOT_FOUND, MAP_NOT_FOUND, BLUEPRINT_VERSION_NOT_FOUND", content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class), examples = @ExampleObject(value = "{\"code\":\"BLUEPRINT_VERSION_NOT_FOUND\",\"message\":\"Không tìm thấy phiên bản bản vẽ 2D.\",\"fieldErrors\":{}}")))
    })
    @PostMapping("/versions/{versionId}/restore")
    public ApiResponse<BlueprintView> restoreVersion(
            @Parameter(hidden = true) @AuthenticationPrincipal Jwt jwt,
            @Parameter(description = "ID House; chỉ OWNER", required = true, example = "10") @PathVariable Long houseId,
            @Parameter(description = "ID bản đồ SLAM thuộc House", required = true, example = "102") @PathVariable Long mapId,
            @Parameter(description = "ID phiên bản cần khôi phục", required = true, example = "15") @PathVariable Long versionId) {
        return ApiResponse.of(service.restoreVersion(accountId(jwt), houseId, mapId, versionId));
    }
}
