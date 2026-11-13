package com.hsmibot.workflow.controller;

import com.hsmibot.common.api.ApiResponse;
import com.hsmibot.workflow.dto.WorkflowDtos.*;
import com.hsmibot.workflow.entity.WorkflowStatus;
import com.hsmibot.workflow.service.WorkflowService;
import io.swagger.v3.oas.annotations.*;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import io.swagger.v3.oas.annotations.media.*;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import jakarta.validation.Valid;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping(value="/api/houses/{houseId}/workflows",produces="application/json")
@Tag(name="Workflow & Mission",description="Định nghĩa Workflow theo House; khả năng thực thi được công bố riêng theo handler và adapter.")
@SecurityRequirement(name="bearerAuth")
@ApiResponses({
 @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="400",description="Request hoặc JSON contract không hợp lệ",content=@Content(mediaType="application/json",schema=@Schema(implementation=com.hsmibot.common.api.ApiError.class),examples=@ExampleObject(value="{\"code\":\"INVALID_REQUEST\",\"message\":\"Nội dung yêu cầu không hợp lệ.\",\"fieldErrors\":{}}"))),
 @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="401",description="Thiếu hoặc sai Bearer JWT",content=@Content(mediaType="application/json",schema=@Schema(implementation=com.hsmibot.common.api.ApiError.class),examples=@ExampleObject(value="{\"code\":\"UNAUTHORIZED\",\"message\":\"Vui lòng đăng nhập lại.\",\"fieldErrors\":{}}"))),
 @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="403",description="Không có membership/quyền OWNER phù hợp",content=@Content(mediaType="application/json",schema=@Schema(implementation=com.hsmibot.common.api.ApiError.class),examples=@ExampleObject(value="{\"code\":\"HOUSE_OWNER_REQUIRED\",\"message\":\"Chỉ chủ sở hữu được thực hiện thao tác này.\",\"fieldErrors\":{}}"))),
 @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="404",description="Workflow/Task/Step không thuộc path",content=@Content(mediaType="application/json",schema=@Schema(implementation=com.hsmibot.common.api.ApiError.class),examples=@ExampleObject(value="{\"code\":\"WORKFLOW_NOT_FOUND\",\"message\":\"Không tìm thấy Workflow trong House.\",\"fieldErrors\":{}}"))),
 @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="409",description="Lifecycle, version hoặc validation conflict",content=@Content(mediaType="application/json",schema=@Schema(implementation=com.hsmibot.common.api.ApiError.class),examples=@ExampleObject(value="{\"code\":\"WORKFLOW_NOT_EDITABLE\",\"message\":\"Chỉ workflow DRAFT được chỉnh sửa.\",\"fieldErrors\":{}}")))
})
public class WorkflowController {
 private final WorkflowService service; private final com.hsmibot.mission.route.MissionRouteService routes;
 public WorkflowController(WorkflowService service,com.hsmibot.mission.route.MissionRouteService routes){this.service=service;this.routes=routes;}
 private Long id(Jwt jwt){return Long.valueOf(jwt.getSubject());}
 @PostMapping @Operation(operationId="createWorkflow",summary="Tạo Workflow DRAFT")
 @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="201",description="Đã tạo",useReturnTypeSchema=true,content=@Content(mediaType="application/json",examples=@ExampleObject(value="{\"data\":{\"workflowId\":1,\"versionNo\":1,\"status\":\"DRAFT\"}}")))
 public ResponseEntity<ApiResponse<WorkflowView>> create(@Parameter(hidden=true) @AuthenticationPrincipal Jwt jwt,@PathVariable Long houseId,@Valid @RequestBody WorkflowWrite body){return ResponseEntity.status(201).body(ApiResponse.of(service.create(id(jwt),houseId,body)));}
 @PostMapping("/composite") @Operation(operationId="createCompositeWorkflow",summary="Tạo Workflow trọn gói (kèm Tasks và Steps)")
 @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="201",description="Đã tạo Workflow trọn gói",useReturnTypeSchema=true,content=@Content(mediaType="application/json",examples=@ExampleObject(value="{\"data\":{\"workflowId\":1,\"versionNo\":1,\"status\":\"DRAFT\",\"tasks\":[]}}")))
 public ResponseEntity<ApiResponse<WorkflowView>> createComposite(@Parameter(hidden=true) @AuthenticationPrincipal Jwt jwt,@PathVariable Long houseId,@Valid @RequestBody WorkflowCompositeWrite body){return ResponseEntity.status(201).body(ApiResponse.of(service.createComposite(id(jwt),houseId,body)));}
 @GetMapping @Operation(operationId="listHouseWorkflows",summary="Danh sách Workflow")
 public ApiResponse<PageView<WorkflowView>> list(@Parameter(hidden=true) @AuthenticationPrincipal Jwt jwt,@PathVariable Long houseId,@RequestParam(required=false) WorkflowStatus status,@RequestParam(defaultValue="0") int page,@RequestParam(defaultValue="20") int size){return ApiResponse.of(service.list(id(jwt),houseId,status,page,size));}
 @GetMapping("/{workflowId}") @Operation(operationId="getWorkflowDefinition",summary="Xem toàn bộ Workflow")
 public ApiResponse<WorkflowView> get(@Parameter(hidden=true) @AuthenticationPrincipal Jwt jwt,@PathVariable Long houseId,@PathVariable Long workflowId){return ApiResponse.of(service.get(id(jwt),houseId,workflowId));}
 @PutMapping("/{workflowId}") @Operation(operationId="updateWorkflow",summary="Sửa Workflow DRAFT")
 public ApiResponse<WorkflowView> update(@Parameter(hidden=true) @AuthenticationPrincipal Jwt jwt,@PathVariable Long houseId,@PathVariable Long workflowId,@Valid @RequestBody WorkflowWrite body){return ApiResponse.of(service.update(id(jwt),houseId,workflowId,body));}
 @PutMapping("/{workflowId}/composite") @Operation(operationId="updateCompositeWorkflow",summary="Sửa Workflow trọn gói (kèm Tasks và Steps)")
 public ApiResponse<WorkflowView> updateComposite(@Parameter(hidden=true) @AuthenticationPrincipal Jwt jwt,@PathVariable Long houseId,@PathVariable Long workflowId,@Valid @RequestBody WorkflowCompositeWrite body){return ApiResponse.of(service.updateComposite(id(jwt),houseId,workflowId,body));}
 @DeleteMapping("/{workflowId}") @Operation(operationId="deleteWorkflow",summary="Xóa Workflow DRAFT")
 public ApiResponse<Deleted> delete(@Parameter(hidden=true) @AuthenticationPrincipal Jwt jwt,@PathVariable Long houseId,@PathVariable Long workflowId){return ApiResponse.of(service.delete(id(jwt),houseId,workflowId));}
 @PostMapping("/{workflowId}/versions") @Operation(operationId="createWorkflowVersion",summary="Tạo version mới")
 @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="201",description="Đã tạo version",useReturnTypeSchema=true,content=@Content(mediaType="application/json",examples=@ExampleObject(value="{\"data\":{\"workflowId\":2,\"versionNo\":2,\"status\":\"DRAFT\"}}")))
 public ResponseEntity<ApiResponse<WorkflowView>> version(@Parameter(hidden=true) @AuthenticationPrincipal Jwt jwt,@PathVariable Long houseId,@PathVariable Long workflowId){return ResponseEntity.status(201).body(ApiResponse.of(service.newVersion(id(jwt),houseId,workflowId)));}
 @PostMapping("/{workflowId}/validate") @Operation(operationId="validateWorkflow",summary="Kiểm tra Workflow")
 public ApiResponse<ValidationView> validate(@Parameter(hidden=true) @AuthenticationPrincipal Jwt jwt,@PathVariable Long houseId,@PathVariable Long workflowId){return ApiResponse.of(service.validate(id(jwt),houseId,workflowId));}
 @GetMapping("/{workflowId}/route-preview") @Operation(operationId="previewWorkflowRoute",summary="Xem trước lộ trình của Workflow",
  description="Chạy cùng bộ lập kế hoạch như khi Mission bắt đầu trên Map của Workflow (hoặc Map đang dùng): thứ tự target (PATROL_ZONE mở rộng thành các Endpoint), luật Zone và các lỗi sẽ chặn Mission. Không lưu gì; vị trí Robot chưa biết nên kiểm tra NO_STOP tại chỗ xuất phát chỉ là cảnh báo.")
 @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="200",description="Kế hoạch xem trước và các lỗi sẽ chặn Mission",useReturnTypeSchema=true,content=@Content(mediaType="application/json",examples=@ExampleObject(value="{\"data\":{\"workflowId\":1,\"valid\":false,\"plan\":{\"schemaVersion\":1,\"snapshotPolicy\":\"PREVIEW\",\"targets\":[]},\"issues\":[{\"code\":\"NO_STOP_TARGET\",\"message\":\"Điểm 'EP_0002' nằm trong/sát Zone cấm dừng 'ZONE_0003'; Robot sẽ dừng tại đó.\",\"workflowStepId\":12,\"targetSeq\":2}]}}")))
 public ApiResponse<com.hsmibot.mission.route.MissionRouteService.Preview> routePreview(@Parameter(hidden=true) @AuthenticationPrincipal Jwt jwt,@PathVariable Long houseId,@PathVariable Long workflowId){return ApiResponse.of(routes.preview(id(jwt),houseId,workflowId));}
 @PostMapping("/{workflowId}/activate") @Operation(operationId="activateWorkflow",summary="Kích hoạt Workflow")
 public ApiResponse<WorkflowView> activate(@Parameter(hidden=true) @AuthenticationPrincipal Jwt jwt,@PathVariable Long houseId,@PathVariable Long workflowId){return ApiResponse.of(service.activate(id(jwt),houseId,workflowId));}
 @PostMapping("/{workflowId}/deactivate") @Operation(operationId="deactivateWorkflow",summary="Vô hiệu hóa Workflow")
 public ApiResponse<WorkflowView> deactivate(@Parameter(hidden=true) @AuthenticationPrincipal Jwt jwt,@PathVariable Long houseId,@PathVariable Long workflowId){return ApiResponse.of(service.deactivate(id(jwt),houseId,workflowId));}
 @PostMapping("/{workflowId}/archive") @Operation(operationId="archiveWorkflow",summary="Lưu trữ Workflow")
 public ApiResponse<WorkflowView> archive(@Parameter(hidden=true) @AuthenticationPrincipal Jwt jwt,@PathVariable Long houseId,@PathVariable Long workflowId){return ApiResponse.of(service.archive(id(jwt),houseId,workflowId));}
 @PostMapping("/{workflowId}/tasks") @Operation(operationId="createWorkflowTask",summary="Thêm Task")
 @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="201",description="Đã tạo Task",useReturnTypeSchema=true,content=@Content(mediaType="application/json",examples=@ExampleObject(value="{\"data\":{\"taskId\":10,\"sequenceNo\":1}}")))
 public ResponseEntity<ApiResponse<TaskView>> addTask(@Parameter(hidden=true) @AuthenticationPrincipal Jwt jwt,@PathVariable Long houseId,@PathVariable Long workflowId,@Valid @RequestBody TaskWrite body){return ResponseEntity.status(201).body(ApiResponse.of(service.addTask(id(jwt),houseId,workflowId,body)));}
 @PutMapping("/{workflowId}/tasks/{taskId}") @Operation(operationId="updateWorkflowTask",summary="Sửa Task")
 public ApiResponse<TaskView> updateTask(@Parameter(hidden=true) @AuthenticationPrincipal Jwt jwt,@PathVariable Long houseId,@PathVariable Long workflowId,@PathVariable Long taskId,@Valid @RequestBody TaskWrite body){return ApiResponse.of(service.updateTask(id(jwt),houseId,workflowId,taskId,body));}
 @DeleteMapping("/{workflowId}/tasks/{taskId}") @Operation(operationId="deleteWorkflowTask",summary="Xóa Task")
 public ApiResponse<Deleted> deleteTask(@Parameter(hidden=true) @AuthenticationPrincipal Jwt jwt,@PathVariable Long houseId,@PathVariable Long workflowId,@PathVariable Long taskId){return ApiResponse.of(service.deleteTask(id(jwt),houseId,workflowId,taskId));}
 @PutMapping("/{workflowId}/tasks/order") @Operation(operationId="reorderWorkflowTasks",summary="Sắp xếp Task")
 public ApiResponse<WorkflowView> reorderTasks(@Parameter(hidden=true) @AuthenticationPrincipal Jwt jwt,@PathVariable Long houseId,@PathVariable Long workflowId,@Valid @RequestBody OrderWrite body){return ApiResponse.of(service.reorderTasks(id(jwt),houseId,workflowId,body));}
 @PostMapping("/{workflowId}/tasks/{taskId}/steps") @Operation(operationId="createWorkflowStep",summary="Thêm Step")
 @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="201",description="Đã tạo Step",useReturnTypeSchema=true,content=@Content(mediaType="application/json",examples=@ExampleObject(value="{\"data\":{\"stepId\":100,\"stepType\":\"NAVIGATE\",\"action\":\"MOVE_TO_POINT\"}}")))
 public ResponseEntity<ApiResponse<StepView>> addStep(@Parameter(hidden=true) @AuthenticationPrincipal Jwt jwt,@PathVariable Long houseId,@PathVariable Long workflowId,@PathVariable Long taskId,@Valid @RequestBody StepWrite body){return ResponseEntity.status(201).body(ApiResponse.of(service.addStep(id(jwt),houseId,workflowId,taskId,body)));}
 @PutMapping("/{workflowId}/tasks/{taskId}/steps/{stepId}") @Operation(operationId="updateWorkflowStep",summary="Sửa Step")
 public ApiResponse<StepView> updateStep(@Parameter(hidden=true) @AuthenticationPrincipal Jwt jwt,@PathVariable Long houseId,@PathVariable Long workflowId,@PathVariable Long taskId,@PathVariable Long stepId,@Valid @RequestBody StepWrite body){return ApiResponse.of(service.updateStep(id(jwt),houseId,workflowId,taskId,stepId,body));}
 @DeleteMapping("/{workflowId}/tasks/{taskId}/steps/{stepId}") @Operation(operationId="deleteWorkflowStep",summary="Xóa Step")
 public ApiResponse<Deleted> deleteStep(@Parameter(hidden=true) @AuthenticationPrincipal Jwt jwt,@PathVariable Long houseId,@PathVariable Long workflowId,@PathVariable Long taskId,@PathVariable Long stepId){return ApiResponse.of(service.deleteStep(id(jwt),houseId,workflowId,taskId,stepId));}
 @PutMapping("/{workflowId}/tasks/{taskId}/steps/order") @Operation(operationId="reorderWorkflowSteps",summary="Sắp xếp Step")
 public ApiResponse<WorkflowView> reorderSteps(@Parameter(hidden=true) @AuthenticationPrincipal Jwt jwt,@PathVariable Long houseId,@PathVariable Long workflowId,@PathVariable Long taskId,@Valid @RequestBody OrderWrite body){return ApiResponse.of(service.reorderSteps(id(jwt),houseId,workflowId,taskId,body));}
}
