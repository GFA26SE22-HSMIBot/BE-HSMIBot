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

@RestController @Validated @RequestMapping(value="/api/auth",produces="application/json")
@Tag(name="Authentication") @SecurityRequirement(name="bearerAuth")

@ApiResponses({
 @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="200",description="Thành công; trả dữ liệu theo schema của operation",useReturnTypeSchema=true,content=@Content(mediaType="application/json",examples=@ExampleObject(value="{\"data\":{}}"))),
 @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="400",description="INVALID_REQUEST hoặc validation field",content=@Content(schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"INVALID_REQUEST\",\"message\":\"Dữ liệu không hợp lệ.\",\"fieldErrors\":{}}"))),
 @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="401",description="UNAUTHORIZED hoặc REAUTHENTICATION_FAILED",content=@Content(schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"UNAUTHORIZED\",\"message\":\"Vui lòng đăng nhập lại.\",\"fieldErrors\":{}}"))),
 @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="403",description="SYSTEM_ADMIN_REQUIRED, ADMIN_HOUSE_ACCESS_DENIED, HOUSE_ACCESS_DENIED, HOUSE_OWNER_REQUIRED, REAUTHENTICATION_REQUIRED, HOUSE_POLICY_DENIED, INDEPENDENT_APPROVAL_REQUIRED, ACCOUNT_INACTIVE, EMAIL_NOT_VERIFIED",content=@Content(schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"HOUSE_ACCESS_DENIED\",\"message\":\"Bạn không có quyền truy cập nhà này.\",\"fieldErrors\":{}}")))
})
public class ReauthenticationController {
private final ReauthenticationService service;private final CurrentAccountResolver accounts;
public ReauthenticationController(ReauthenticationService service,CurrentAccountResolver accounts){this.service=service;this.accounts=accounts;}

@PostMapping("/reauthenticate") @Operation(operationId="reauthenticateAccount",summary="Xác thực lại; tối đa 5 lần mỗi 15 phút")
@io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="429",description="REAUTHENTICATION_RATE_LIMITED",content=@Content(schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"REAUTHENTICATION_RATE_LIMITED\",\"message\":\"Bạn đã thử quá nhiều lần. Vui lòng thử lại sau.\",\"fieldErrors\":{}}")))
@io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="503",description="GOOGLE_SERVICE_UNAVAILABLE",content=@Content(schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"GOOGLE_SERVICE_UNAVAILABLE\",\"message\":\"Chưa thể kết nối dịch vụ Google.\",\"fieldErrors\":{}}")))
public ApiResponse<ReauthenticationService.Proof> issue(@Parameter(hidden=true) Principal p,@Valid @RequestBody ReauthenticationService.Request b){return ApiResponse.of(service.issue(accounts.resolve(p,null),b));}

}
