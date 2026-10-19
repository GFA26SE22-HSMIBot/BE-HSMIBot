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

@RestController @Validated @RequestMapping(value="/api/admin/workflow-definitions",produces="application/json")
@Tag(name="System Administration") @SecurityRequirement(name="bearerAuth")

@ApiResponses({
 @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="200",description="Thành công; trả dữ liệu theo schema của operation",useReturnTypeSchema=true,content=@Content(mediaType="application/json",examples=@ExampleObject(value="{\"data\":{}}"))),
 @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="400",description="INVALID_REQUEST hoặc validation field",content=@Content(schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"INVALID_REQUEST\",\"message\":\"Dữ liệu không hợp lệ.\",\"fieldErrors\":{}}"))),
 @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="401",description="UNAUTHORIZED hoặc REAUTHENTICATION_FAILED",content=@Content(schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"UNAUTHORIZED\",\"message\":\"Vui lòng đăng nhập lại.\",\"fieldErrors\":{}}"))),
 @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="403",description="SYSTEM_ADMIN_REQUIRED, ADMIN_HOUSE_ACCESS_DENIED, HOUSE_ACCESS_DENIED, HOUSE_OWNER_REQUIRED, REAUTHENTICATION_REQUIRED, HOUSE_POLICY_DENIED, INDEPENDENT_APPROVAL_REQUIRED, ACCOUNT_INACTIVE, EMAIL_NOT_VERIFIED",content=@Content(schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"HOUSE_ACCESS_DENIED\",\"message\":\"Bạn không có quyền truy cập nhà này.\",\"fieldErrors\":{}}"))),
 @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="404",description="Không tìm thấy tài nguyên trong phạm vi được phép",content=@Content(schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"VERSION_NOT_FOUND\",\"message\":\"Không tìm thấy Version.\",\"fieldErrors\":{}}"))),
 @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="409",description="Xung đột trạng thái hoặc revision; OWNERSHIP_TRANSFER_CONFLICT, TARGET_NOT_ELIGIBLE, RECOVERY_APPROVAL_REQUIRED, LAST_ACTIVE_ADMIN, DATA_CONFLICT",content=@Content(schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"OWNERSHIP_TRANSFER_CONFLICT\",\"message\":\"House đã có yêu cầu đang chờ.\",\"fieldErrors\":{}}"))),
 @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="410",description="OWNERSHIP_TRANSFER_EXPIRED",content=@Content(schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"OWNERSHIP_TRANSFER_EXPIRED\",\"message\":\"Yêu cầu đã hết hạn.\",\"fieldErrors\":{}}")))
})
public class WorkflowLibraryAdminController {
private final WorkflowLibraryService service;private final CurrentAccountResolver accounts;
public WorkflowLibraryAdminController(WorkflowLibraryService service,CurrentAccountResolver accounts){this.service=service;this.accounts=accounts;}

@GetMapping @Operation(operationId="listSharedWorkflowDefinitions",summary="ADMIN xem Definition dùng chung")
public ApiResponse<Page<LibraryDefinition>> list(@Parameter(hidden=true) Principal p,@Parameter(description="Trang từ 0") @RequestParam(defaultValue="0") @Min(0) int page,@Parameter(description="Số bản ghi 1..100") @RequestParam(defaultValue="20") @Min(1) @Max(100) int size){return ApiResponse.of(service.definitions(accounts.resolve(p,null),page,size));}
@PostMapping @Operation(operationId="createSharedWorkflowDefinition",summary="ADMIN tạo Definition dùng chung")
public ApiResponse<LibraryDefinition> create(@Parameter(hidden=true) Principal p,@Valid @RequestBody LibraryDtos.DefinitionWrite b){return ApiResponse.of(service.create(accounts.resolve(p,null),b));}
@GetMapping("/{definitionId}/versions") @Operation(operationId="listSharedWorkflowVersions",summary="ADMIN xem các Version của Definition")
public ApiResponse<java.util.List<LibraryVersion>> versions(@Parameter(hidden=true) Principal p,@Parameter(description="ID Definition",example="1") @PathVariable @Positive Long definitionId){return ApiResponse.of(service.versions(accounts.resolve(p,null),definitionId));}
@PostMapping("/{definitionId}/versions") @Operation(operationId="createSharedWorkflowVersion",summary="ADMIN tạo Version DRAFT tiếp theo")
public ApiResponse<LibraryVersion> version(@Parameter(hidden=true) Principal p,@Parameter(description="ID Definition",example="1") @PathVariable @Positive Long definitionId,@Valid @RequestBody LibraryDtos.Blueprint b){return ApiResponse.of(service.version(accounts.resolve(p,null),definitionId,b));}
@PutMapping("/{definitionId}/versions/{versionId}") @Operation(operationId="updateSharedWorkflowVersion",summary="ADMIN sửa nội dung Version DRAFT")
public ApiResponse<LibraryVersion> update(@Parameter(hidden=true) Principal p,@Parameter(description="ID Definition",example="1") @PathVariable @Positive Long definitionId,@Parameter(description="ID Version thuộc Definition",example="1") @PathVariable @Positive Long versionId,@Valid @RequestBody LibraryDtos.Blueprint b){return ApiResponse.of(service.update(accounts.resolve(p,null),definitionId,versionId,b));}
@PostMapping("/{definitionId}/versions/{versionId}/publish") @Operation(operationId="publishSharedWorkflowVersion",summary="ADMIN phát hành Version và khóa nội dung")
public ApiResponse<LibraryVersion> publish(@Parameter(hidden=true) Principal p,@Parameter(description="ID Definition",example="1") @PathVariable @Positive Long definitionId,@Parameter(description="ID Version thuộc Definition",example="1") @PathVariable @Positive Long versionId){return ApiResponse.of(service.publish(accounts.resolve(p,null),definitionId,versionId));}
@PostMapping("/{definitionId}/versions/{versionId}/withdraw") @Operation(operationId="withdrawSharedWorkflowVersion",summary="ADMIN ngừng cung cấp Version cho Binding và Mission mới")
public ApiResponse<LibraryVersion> withdraw(@Parameter(hidden=true) Principal p,@Parameter(description="ID Definition",example="1") @PathVariable @Positive Long definitionId,@Parameter(description="ID Version thuộc Definition",example="1") @PathVariable @Positive Long versionId){return ApiResponse.of(service.withdraw(accounts.resolve(p,null),definitionId,versionId));}

}
