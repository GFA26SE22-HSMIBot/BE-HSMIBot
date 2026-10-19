package com.hsmibot.workflow.library;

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

@RestController @Validated @RequestMapping(value="/api",produces="application/json")
@Tag(name="Workflow & Mission") @SecurityRequirement(name="bearerAuth")

@ApiResponses({
 @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="200",description="Thành công; trả dữ liệu theo schema của operation",useReturnTypeSchema=true,content=@Content(mediaType="application/json",examples=@ExampleObject(value="{\"data\":{}}"))),
 @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="400",description="INVALID_REQUEST hoặc validation field",content=@Content(schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"INVALID_REQUEST\",\"message\":\"Dữ liệu không hợp lệ.\",\"fieldErrors\":{}}"))),
 @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="401",description="UNAUTHORIZED hoặc REAUTHENTICATION_FAILED",content=@Content(schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"UNAUTHORIZED\",\"message\":\"Vui lòng đăng nhập lại.\",\"fieldErrors\":{}}"))),
 @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="403",description="SYSTEM_ADMIN_REQUIRED, ADMIN_HOUSE_ACCESS_DENIED, HOUSE_ACCESS_DENIED, HOUSE_OWNER_REQUIRED, REAUTHENTICATION_REQUIRED, HOUSE_POLICY_DENIED, INDEPENDENT_APPROVAL_REQUIRED, ACCOUNT_INACTIVE, EMAIL_NOT_VERIFIED",content=@Content(schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"HOUSE_ACCESS_DENIED\",\"message\":\"Bạn không có quyền truy cập nhà này.\",\"fieldErrors\":{}}"))),
 @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="404",description="Không tìm thấy tài nguyên trong phạm vi được phép",content=@Content(schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"BINDING_NOT_FOUND\",\"message\":\"Không tìm thấy Binding.\",\"fieldErrors\":{}}"))),
 @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="409",description="Xung đột trạng thái hoặc revision; OWNERSHIP_TRANSFER_CONFLICT, TARGET_NOT_ELIGIBLE, RECOVERY_APPROVAL_REQUIRED, LAST_ACTIVE_ADMIN, DATA_CONFLICT",content=@Content(schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"OWNERSHIP_TRANSFER_CONFLICT\",\"message\":\"House đã có yêu cầu đang chờ.\",\"fieldErrors\":{}}"))),
 @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="410",description="OWNERSHIP_TRANSFER_EXPIRED",content=@Content(schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"OWNERSHIP_TRANSFER_EXPIRED\",\"message\":\"Yêu cầu đã hết hạn.\",\"fieldErrors\":{}}")))
})
public class WorkflowBindingController {
private final WorkflowLibraryService service;private final CurrentAccountResolver accounts;
public WorkflowBindingController(WorkflowLibraryService service,CurrentAccountResolver accounts){this.service=service;this.accounts=accounts;}

@GetMapping("/workflow-library") @Operation(operationId="listPublishedWorkflowLibrary",summary="OWNER xem thư viện Version đã phát hành cho House")
public ApiResponse<Page<LibraryVersion>> library(@Parameter(hidden=true) Principal p,@Parameter(description="House mà tài khoản là OWNER",example="1",required=true) @RequestParam @Positive Long houseId,@Parameter(description="Trang từ 0") @RequestParam(defaultValue="0") @Min(0) int page,@Parameter(description="Số bản ghi 1..100") @RequestParam(defaultValue="20") @Min(1) @Max(100) int size){return ApiResponse.of(service.library(accounts.resolve(p,null),houseId,page,size));}
@GetMapping("/houses/{houseId}/workflow-bindings") @Operation(operationId="listHouseWorkflowBindings",summary="Xem Binding theo House; MEMBER chỉ thấy Binding được phép")
public ApiResponse<Page<HouseWorkflowBinding>> list(@Parameter(hidden=true) Principal p,@Parameter(description="ID House trong phạm vi được phép",example="1") @PathVariable @Positive Long houseId,@Parameter(description="Trang từ 0") @RequestParam(defaultValue="0") @Min(0) int page,@Parameter(description="Số bản ghi 1..100") @RequestParam(defaultValue="20") @Min(1) @Max(100) int size){return ApiResponse.of(service.bindings(accounts.resolve(p,null),houseId,page,size));}
@PostMapping("/houses/{houseId}/workflow-bindings") @Operation(operationId="createHouseWorkflowBinding",summary="OWNER cấu hình Version dùng chung cho House")
public ApiResponse<HouseWorkflowBinding> create(@Parameter(hidden=true) Principal p,@Parameter(description="ID House trong phạm vi được phép",example="1") @PathVariable @Positive Long houseId,@Valid @RequestBody LibraryDtos.BindingWrite b){return ApiResponse.of(service.bind(accounts.resolve(p,null),houseId,null,b));}
@PutMapping("/houses/{houseId}/workflow-bindings/{bindingId}") @Operation(operationId="updateHouseWorkflowBinding",summary="OWNER cập nhật Binding, giữ nguyên snapshot Mission cũ")
public ApiResponse<HouseWorkflowBinding> update(@Parameter(hidden=true) Principal p,@Parameter(description="ID House trong phạm vi được phép",example="1") @PathVariable @Positive Long houseId,@Parameter(description="ID Binding thuộc House",example="1") @PathVariable @Positive Long bindingId,@Valid @RequestBody LibraryDtos.BindingWrite b){return ApiResponse.of(service.bind(accounts.resolve(p,null),houseId,bindingId,b));}
@PostMapping("/houses/{houseId}/workflow-bindings/{bindingId}/disable") @Operation(operationId="disableHouseWorkflowBinding",summary="OWNER ngừng chạy Mission mới từ Binding")
public ApiResponse<java.util.Map<String,Boolean>> disable(@Parameter(hidden=true) Principal p,@Parameter(description="ID House trong phạm vi được phép",example="1") @PathVariable @Positive Long houseId,@Parameter(description="ID Binding thuộc House",example="1") @PathVariable @Positive Long bindingId){service.disable(accounts.resolve(p,null),houseId,bindingId);return ApiResponse.of(java.util.Map.of("disabled",true));}

}
