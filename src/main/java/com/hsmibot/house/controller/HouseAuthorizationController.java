package com.hsmibot.house.controller;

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

@RestController @Validated @RequestMapping(value="/api/houses/{houseId}",produces="application/json")
@Tag(name="House Management") @SecurityRequirement(name="bearerAuth")

@ApiResponses({
 @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="200",description="Thành công; trả dữ liệu theo schema của operation",useReturnTypeSchema=true,content=@Content(mediaType="application/json",examples=@ExampleObject(value="{\"data\":{}}"))),
 @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="400",description="INVALID_REQUEST hoặc validation field",content=@Content(schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"INVALID_REQUEST\",\"message\":\"Dữ liệu không hợp lệ.\",\"fieldErrors\":{}}"))),
 @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="401",description="UNAUTHORIZED hoặc REAUTHENTICATION_FAILED",content=@Content(schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"UNAUTHORIZED\",\"message\":\"Vui lòng đăng nhập lại.\",\"fieldErrors\":{}}"))),
 @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="403",description="SYSTEM_ADMIN_REQUIRED, ADMIN_HOUSE_ACCESS_DENIED, HOUSE_ACCESS_DENIED, HOUSE_OWNER_REQUIRED, REAUTHENTICATION_REQUIRED, HOUSE_POLICY_DENIED, INDEPENDENT_APPROVAL_REQUIRED, ACCOUNT_INACTIVE, EMAIL_NOT_VERIFIED",content=@Content(schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"HOUSE_ACCESS_DENIED\",\"message\":\"Bạn không có quyền truy cập nhà này.\",\"fieldErrors\":{}}"))),
 @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="404",description="Không tìm thấy tài nguyên trong phạm vi được phép",content=@Content(schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"OWNERSHIP_REQUEST_NOT_FOUND\",\"message\":\"Không tìm thấy yêu cầu.\",\"fieldErrors\":{}}"))),
 @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="409",description="Xung đột trạng thái hoặc revision; OWNERSHIP_TRANSFER_CONFLICT, TARGET_NOT_ELIGIBLE, RECOVERY_APPROVAL_REQUIRED, LAST_ACTIVE_ADMIN, DATA_CONFLICT",content=@Content(schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"OWNERSHIP_TRANSFER_CONFLICT\",\"message\":\"House đã có yêu cầu đang chờ.\",\"fieldErrors\":{}}"))),
 @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="410",description="OWNERSHIP_TRANSFER_EXPIRED",content=@Content(schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"OWNERSHIP_TRANSFER_EXPIRED\",\"message\":\"Yêu cầu đã hết hạn.\",\"fieldErrors\":{}}")))
})
public class HouseAuthorizationController {
private final HousePolicyService policies;private final CurrentAccountResolver accounts;
public HouseAuthorizationController(HousePolicyService policies,CurrentAccountResolver accounts){this.policies=policies;this.accounts=accounts;}

@GetMapping("/access-policy") @Operation(operationId="getHouseAccessPolicy",summary="Xem chính sách chung của MEMBER")
public ApiResponse<HousePolicyService.Policy> policy(@Parameter(hidden=true) Principal p,@Parameter(description="ID House trong phạm vi được phép",example="1") @PathVariable @Positive Long houseId){return ApiResponse.of(policies.get(accounts.resolve(p,null),houseId));}
@PutMapping("/access-policy") @Operation(operationId="updateHouseAccessPolicy",summary="OWNER cập nhật chính sách MEMBER")
public ApiResponse<HousePolicyService.Policy> policy(@Parameter(hidden=true) Principal p,@Parameter(description="ID House trong phạm vi được phép",example="1") @PathVariable @Positive Long houseId,@Valid @RequestBody HousePolicyService.Policy b){return ApiResponse.of(policies.update(accounts.resolve(p,null),houseId,b));}

}
