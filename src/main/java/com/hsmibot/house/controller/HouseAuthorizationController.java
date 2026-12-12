package com.hsmibot.house.controller;

import com.hsmibot.common.api.*;
import com.hsmibot.common.security.CurrentAccountResolver;
import com.hsmibot.house.service.*;
import io.swagger.v3.oas.annotations.*;
import io.swagger.v3.oas.annotations.media.*;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.util.List;

@RestController
@Validated
@RequestMapping(value = "/api/houses/{houseId}", produces = "application/json")
@Tag(name = "House Management")
@SecurityRequirement(name = "bearerAuth")
@ApiResponses({
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Thành công; trả dữ liệu theo schema của operation", useReturnTypeSchema = true, content = @Content(mediaType = "application/json", examples = @ExampleObject(value = "{\"data\":{}}"))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400", description = "INVALID_REQUEST hoặc validation field", content = @Content(schema = @Schema(implementation = ApiError.class), examples = @ExampleObject(value = "{\"code\":\"INVALID_REQUEST\",\"message\":\"Dữ liệu không hợp lệ.\",\"fieldErrors\":{}}"))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401", description = "UNAUTHORIZED hoặc REAUTHENTICATION_FAILED", content = @Content(schema = @Schema(implementation = ApiError.class), examples = @ExampleObject(value = "{\"code\":\"UNAUTHORIZED\",\"message\":\"Vui lòng đăng nhập lại.\",\"fieldErrors\":{}}"))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "403", description = "SYSTEM_ADMIN_REQUIRED, ADMIN_HOUSE_ACCESS_DENIED, HOUSE_ACCESS_DENIED, HOUSE_OWNER_REQUIRED, REAUTHENTICATION_REQUIRED, HOUSE_POLICY_DENIED, INDEPENDENT_APPROVAL_REQUIRED, ACCOUNT_INACTIVE, EMAIL_NOT_VERIFIED", content = @Content(schema = @Schema(implementation = ApiError.class), examples = @ExampleObject(value = "{\"code\":\"HOUSE_ACCESS_DENIED\",\"message\":\"Bạn không có quyền truy cập nhà này.\",\"fieldErrors\":{}}"))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "Không tìm thấy tài nguyên trong phạm vi được phép", content = @Content(schema = @Schema(implementation = ApiError.class), examples = @ExampleObject(value = "{\"code\":\"HOUSE_MEMBER_NOT_FOUND\",\"message\":\"Không tìm thấy thành viên.\",\"fieldErrors\":{}}"))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "409", description = "Xung đột trạng thái hoặc revision; POLICY_REVISION_CONFLICT, CANNOT_MODIFY_OWNER_PERMISSIONS, DATA_CONFLICT", content = @Content(schema = @Schema(implementation = ApiError.class), examples = @ExampleObject(value = "{\"code\":\"POLICY_REVISION_CONFLICT\",\"message\":\"Phân quyền đã thay đổi; vui lòng tải lại.\",\"fieldErrors\":{}}"))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "410", description = "OWNERSHIP_TRANSFER_EXPIRED", content = @Content(schema = @Schema(implementation = ApiError.class), examples = @ExampleObject(value = "{\"code\":\"OWNERSHIP_TRANSFER_EXPIRED\",\"message\":\"Yêu cầu đã hết hạn.\",\"fieldErrors\":{}}")))
})
public class HouseAuthorizationController {
    private final HousePolicyService policies;
    private final CurrentAccountResolver accounts;

    public HouseAuthorizationController(HousePolicyService policies, CurrentAccountResolver accounts) {
        this.policies = policies;
        this.accounts = accounts;
    }

    @GetMapping("/access-policy")
    @Operation(operationId = "getHouseAccessPolicy", summary = "Xem chính sách chung hoặc quyền hiệu lực của tài khoản gọi")
    public ApiResponse<HousePolicyService.Policy> policy(
            @Parameter(hidden = true) Principal p,
            @Parameter(description = "ID House trong phạm vi được phép", example = "1") @PathVariable @Positive Long houseId) {
        return ApiResponse.of(policies.get(accounts.resolve(p, null), houseId));
    }

    @PutMapping("/access-policy")
    @Operation(operationId = "updateHouseAccessPolicy", summary = "OWNER cập nhật chính sách mặc định cho MEMBER mới")
    public ApiResponse<HousePolicyService.Policy> policy(
            @Parameter(hidden = true) Principal p,
            @Parameter(description = "ID House trong phạm vi được phép", example = "1") @PathVariable @Positive Long houseId,
            @Valid @RequestBody HousePolicyService.Policy b) {
        return ApiResponse.of(policies.update(accounts.resolve(p, null), houseId, b));
    }

    @GetMapping("/member-permissions")
    @Operation(operationId = "listMemberPermissions", summary = "OWNER xem bảng phân quyền 7 chức năng của từng thành viên")
    public ApiResponse<List<HousePolicyService.MemberPermissionView>> listMemberPermissions(
            @Parameter(hidden = true) Principal p,
            @Parameter(description = "ID House thuộc quyền sở hữu", example = "1") @PathVariable @Positive Long houseId) {
        return ApiResponse.of(policies.listMemberPermissions(accounts.resolve(p, null), houseId));
    }

    @GetMapping("/member-permissions/me")
    @Operation(operationId = "getMyMemberPermissions", summary = "Thành viên xem các quyền chức năng hiệu lực của chính mình")
    public ApiResponse<HousePolicyService.MemberPermissionView> myPermissions(
            @Parameter(hidden = true) Principal p,
            @Parameter(description = "ID House trong phạm vi được phép", example = "1") @PathVariable @Positive Long houseId) {
        return ApiResponse.of(policies.getMyPermissions(accounts.resolve(p, null), houseId));
    }

    @PutMapping("/member-permissions/{houseMemberId}")
    @Operation(operationId = "updateMemberPermissions", summary = "OWNER cập nhật 7 quyền chức năng cho một thành viên")
    public ApiResponse<HousePolicyService.MemberPermissionView> updateMemberPermissions(
            @Parameter(hidden = true) Principal p,
            @Parameter(description = "ID House thuộc quyền sở hữu", example = "1") @PathVariable @Positive Long houseId,
            @Parameter(description = "ID membership của thành viên cần cấu hình", example = "2") @PathVariable @Positive Long houseMemberId,
            @Valid @RequestBody HousePolicyService.MemberPermissionUpdate body) {
        return ApiResponse.of(policies.updateMemberPermissions(accounts.resolve(p, null), houseId, houseMemberId, body));
    }
}
