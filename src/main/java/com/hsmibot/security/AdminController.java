package com.hsmibot.security;

import com.hsmibot.common.api.*;
import com.hsmibot.common.security.CurrentAccountResolver;
import com.hsmibot.security.*;
import com.hsmibot.house.service.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.validation.annotation.Validated;
import org.springframework.data.domain.Page;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import io.swagger.v3.oas.annotations.*;
import io.swagger.v3.oas.annotations.tags.Tag;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.media.*;
import java.security.Principal;
import java.util.UUID;

@RestController @Validated @RequestMapping(value="/api/admin",produces="application/json")
@Tag(name="System Administration") @SecurityRequirement(name="bearerAuth")

@ApiResponses({
 @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="200",description="Thành công; trả dữ liệu theo schema của operation",useReturnTypeSchema=true,content=@Content(mediaType="application/json",examples=@ExampleObject(value="{\"data\":{}}"))),
 @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="400",description="INVALID_REQUEST hoặc validation field",content=@Content(schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"INVALID_REQUEST\",\"message\":\"Dữ liệu không hợp lệ.\",\"fieldErrors\":{}}"))),
 @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="401",description="UNAUTHORIZED hoặc REAUTHENTICATION_FAILED",content=@Content(schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"UNAUTHORIZED\",\"message\":\"Vui lòng đăng nhập lại.\",\"fieldErrors\":{}}"))),
 @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="403",description="SYSTEM_ADMIN_REQUIRED, ADMIN_HOUSE_ACCESS_DENIED, HOUSE_ACCESS_DENIED, HOUSE_OWNER_REQUIRED, REAUTHENTICATION_REQUIRED, HOUSE_POLICY_DENIED, INDEPENDENT_APPROVAL_REQUIRED, ACCOUNT_INACTIVE, EMAIL_NOT_VERIFIED",content=@Content(schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"HOUSE_ACCESS_DENIED\",\"message\":\"Bạn không có quyền truy cập nhà này.\",\"fieldErrors\":{}}"))),
 @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="404",description="Không tìm thấy tài nguyên trong phạm vi được phép",content=@Content(schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"ACCOUNT_NOT_FOUND\",\"message\":\"Không tìm thấy tài khoản.\",\"fieldErrors\":{}}"))),
 @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="409",description="Xung đột trạng thái hoặc revision; OWNERSHIP_TRANSFER_CONFLICT, TARGET_NOT_ELIGIBLE, RECOVERY_APPROVAL_REQUIRED, LAST_ACTIVE_ADMIN, DATA_CONFLICT",content=@Content(schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"OWNERSHIP_TRANSFER_CONFLICT\",\"message\":\"House đã có yêu cầu đang chờ.\",\"fieldErrors\":{}}"))),
 @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="410",description="OWNERSHIP_TRANSFER_EXPIRED",content=@Content(schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"OWNERSHIP_TRANSFER_EXPIRED\",\"message\":\"Yêu cầu đã hết hạn.\",\"fieldErrors\":{}}")))
})
public class AdminController {
private final AdminService service;private final OwnershipService ownership;private final CurrentAccountResolver accounts;
public AdminController(AdminService service,OwnershipService ownership,CurrentAccountResolver accounts){this.service=service;this.ownership=ownership;this.accounts=accounts;}

@GetMapping("/accounts") @Operation(operationId="listSystemAccounts",summary="ADMIN xem danh sách tài khoản")
public ApiResponse<Page<AdminService.AccountView>> list(@Parameter(hidden=true) Principal p,@Parameter(description="Trang từ 0",example="0") @RequestParam(defaultValue="0") @Min(0) int page,@Parameter(description="Số bản ghi 1..100",example="20") @RequestParam(defaultValue="20") @Min(1) @Max(100) int size){return ApiResponse.of(service.list(accounts.resolve(p,null),page,size));}
@GetMapping("/accounts/{accountId}") @Operation(operationId="getSystemAccount",summary="ADMIN xem tài khoản, không có dữ liệu House")
public ApiResponse<AdminService.AccountView> get(@Parameter(hidden=true) Principal p,@Parameter(description="ID Account",example="1") @PathVariable @Positive Long accountId){return ApiResponse.of(service.get(accounts.resolve(p,null),accountId));}
@PostMapping("/accounts/{accountId}/deactivate") @Operation(operationId="deactivateSystemAccount",summary="ADMIN vô hiệu hóa tài khoản và thu hồi refresh session")
public ApiResponse<AdminService.AccountView> deactivate(@Parameter(hidden=true) Principal p,@Parameter(description="ID Account",example="1") @PathVariable @Positive Long accountId,@Valid @RequestBody AdminService.Change b){return ApiResponse.of(service.status(accounts.resolve(p,null),accountId,b,false));}
@PostMapping("/accounts/{accountId}/reactivate") @Operation(operationId="reactivateSystemAccount",summary="ADMIN khôi phục vòng đời tài khoản đã bị khóa")
public ApiResponse<AdminService.AccountView> reactivate(@Parameter(hidden=true) Principal p,@Parameter(description="ID Account",example="1") @PathVariable @Positive Long accountId,@Valid @RequestBody AdminService.Change b){return ApiResponse.of(service.status(accounts.resolve(p,null),accountId,b,true));}
@GetMapping("/audit-events") @Operation(operationId="listSecurityAuditEvents",summary="ADMIN xem audit quản trị chỉ đọc")
public ApiResponse<Page<SecurityAuditEvent>> audit(@Parameter(hidden=true) Principal p,@Parameter(description="Trang từ 0") @RequestParam(defaultValue="0") @Min(0) int page,@Parameter(description="Số bản ghi 1..100") @RequestParam(defaultValue="20") @Min(1) @Max(100) int size){return ApiResponse.of(service.audit(accounts.resolve(p,null),page,size));}
@GetMapping("/system-settings/{key}") @Operation(operationId="getSystemSetting",summary="ADMIN xem cấu hình hệ thống được phép")
public ApiResponse<AdminService.Setting> setting(@Parameter(hidden=true) Principal p,@Parameter(description="Key được hỗ trợ: maintenance.message",example="maintenance.message") @PathVariable String key){return ApiResponse.of(service.getSetting(accounts.resolve(p,null),key));}
@PutMapping("/system-settings/{key}") @Operation(operationId="updateSystemSetting",summary="ADMIN cập nhật cấu hình hệ thống được phép")
public ApiResponse<AdminService.Setting> setting(@Parameter(hidden=true) Principal p,@Parameter(description="Key được hỗ trợ: maintenance.message",example="maintenance.message") @PathVariable String key,@Valid @RequestBody AdminService.Setting b){return ApiResponse.of(service.setting(accounts.resolve(p,null),key,b));}
@PostMapping("/ownership-recoveries") @Operation(operationId="requestOwnershipRecovery",summary="ADMIN mở hồ sơ khôi phục OWNER")
public ApiResponse<OwnershipService.View> recover(@Parameter(hidden=true) Principal p,@Valid @RequestBody OwnershipService.Recovery b){return ApiResponse.of(ownership.recover(accounts.resolve(p,null),b));}
@PostMapping("/ownership-recoveries/{requestId}/approve") @Operation(operationId="approveOwnershipRecovery",summary="ADMIN khác phê duyệt khôi phục OWNER")
public ApiResponse<OwnershipService.View> approve(@Parameter(hidden=true) Principal p,@Parameter(description="UUID yêu cầu chuyển hoặc khôi phục quyền") @PathVariable UUID requestId,@Valid @RequestBody OwnershipService.Confirm b){return ApiResponse.of(ownership.approve(accounts.resolve(p,null),requestId,b));}
@PostMapping("/ownership-recoveries/{requestId}/cancel") @Operation(operationId="cancelOwnershipRecovery",summary="ADMIN hủy hồ sơ khôi phục OWNER")
public ApiResponse<OwnershipService.View> cancel(@Parameter(hidden=true) Principal p,@Parameter(description="UUID yêu cầu chuyển hoặc khôi phục quyền") @PathVariable UUID requestId){return ApiResponse.of(ownership.cancelRecovery(accounts.resolve(p,null),requestId));}

}
