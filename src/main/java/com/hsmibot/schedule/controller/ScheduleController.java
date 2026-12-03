package com.hsmibot.schedule.controller;
import com.hsmibot.common.api.ApiResponse; import com.hsmibot.common.security.CurrentAccountResolver; import com.hsmibot.schedule.dto.ScheduleDtos.*; import com.hsmibot.schedule.service.ScheduleService; import io.swagger.v3.oas.annotations.*; import io.swagger.v3.oas.annotations.media.*; import io.swagger.v3.oas.annotations.security.SecurityRequirement; import io.swagger.v3.oas.annotations.tags.Tag; import jakarta.validation.Valid; import org.springframework.data.domain.*; import org.springframework.data.web.PageableDefault; import org.springframework.http.*; import org.springframework.web.bind.annotation.*; import java.security.Principal; import java.util.List;
import com.hsmibot.common.api.ApiError;
@RestController @RequestMapping(value="/api/houses/{houseId}/schedules",produces="application/json") @Tag(name="Workflow & Mission",description="Lịch kích hoạt Workflow theo House.") @SecurityRequirement(name="bearerAuth")
 public class ScheduleController {
 private static final String CONFLICT_EXAMPLE = """
     {"code":"SCHEDULE_CONFLICT","message":"Trùng với lịch “Tuần tra sáng”. Có thể đặt lượt này từ 03/12/2026 08:09:00 (Asia/Ho_Chi_Minh).","fieldErrors":{"conflictingScheduleId":"21","conflictingScheduleName":"Tuần tra sáng","candidateAt":"2026-12-03T01:07Z","conflictingAt":"2026-12-03T01:00Z","suggestedStartAt":"2026-12-03T01:09Z","minimumGapSeconds":"540","sameSchedule":"false"}}
     """;
 private static final String CONFLICT_RULE = "Lịch đang bật được kiểm tra trong 90 ngày từ lượt kế tiếp, gồm các lượt của chính lịch này và các lịch đang bật trên cùng Robot. SCHEDULE_CONFLICT trả giờ UTC và mốc gợi ý theo lượt xung đột.";
 private static final String UNAUTHORIZED = "{\"code\":\"UNAUTHORIZED\",\"message\":\"Vui lòng đăng nhập lại.\",\"fieldErrors\":{}}";
 private static final String OWNER_ONLY = "{\"code\":\"HOUSE_OWNER_REQUIRED\",\"message\":\"Chỉ chủ sở hữu được thực hiện thao tác này.\",\"fieldErrors\":{}}";
 private static final String HOUSE_DENIED = "{\"code\":\"HOUSE_ACCESS_DENIED\",\"message\":\"Bạn không có quyền truy cập nhà này.\",\"fieldErrors\":{}}";
 private static final String NOT_FOUND = "{\"code\":\"SCHEDULE_NOT_FOUND\",\"message\":\"Không tìm thấy Schedule trong House.\",\"fieldErrors\":{}}";
 private static final String WORKFLOW_NOT_FOUND = "{\"code\":\"WORKFLOW_NOT_FOUND\",\"message\":\"Workflow không thuộc House.\",\"fieldErrors\":{}}";
 private static final String INVALID_WINDOW = "{\"code\":\"INVALID_SCHEDULE_WINDOW\",\"message\":\"Thời điểm kết thúc phải sau thời điểm bắt đầu.\",\"fieldErrors\":{}}";
 private static final String WORKFLOW_INACTIVE = "{\"code\":\"WORKFLOW_NOT_ACTIVE\",\"message\":\"Workflow phải ACTIVE.\",\"fieldErrors\":{}}";
 private static final String JSON = "application/json";
 private final ScheduleService service; private final CurrentAccountResolver accounts; public ScheduleController(ScheduleService s,CurrentAccountResolver a){service=s;accounts=a;} private Long id(Principal p){return accounts.resolve(p,null);}
 @PostMapping @Operation(operationId="createHouseSchedule",summary="Tạo Schedule cho House")
 @io.swagger.v3.oas.annotations.responses.ApiResponses({
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="201",description="OWNER tạo Schedule ACTIVE hoặc PAUSED",useReturnTypeSchema=true,content=@Content(mediaType=JSON,examples=@ExampleObject(value="{\"data\":{\"scheduleId\":1,\"status\":\"ACTIVE\",\"busyDelaySeconds\":0}}"))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="400",description="Cấu hình hoặc thời gian bắt đầu/kết thúc không hợp lệ",content=@Content(mediaType=JSON,schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value=INVALID_WINDOW))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="401",description="Chưa xác thực",content=@Content(mediaType=JSON,schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value=UNAUTHORIZED))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="403",description="Cần quyền OWNER",content=@Content(mediaType=JSON,schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value=OWNER_ONLY))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="404",description="House, Workflow hoặc Robot không tìm thấy trong phạm vi được phép",content=@Content(mediaType=JSON,schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value=WORKFLOW_NOT_FOUND))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="409",description=CONFLICT_RULE+" Cũng trả khi Workflow hoặc lựa chọn Robot chưa hợp lệ.",content=@Content(mediaType=JSON,schema=@Schema(implementation=ApiError.class),examples={@ExampleObject(name="conflict",value=CONFLICT_EXAMPLE),@ExampleObject(name="inactive",value=WORKFLOW_INACTIVE)}))
 })
 public ResponseEntity<ApiResponse<View>> create(@Parameter(hidden=true) Principal p,
     @Parameter(description="House mà tài khoản là OWNER",example="1") @PathVariable Long houseId,
     @Valid @RequestBody Write b) {
  return ResponseEntity.status(201).body(ApiResponse.of(service.create(id(p),houseId,b)));
 }

 @GetMapping("/duration-estimate") @Operation(operationId="estimateHouseScheduleDuration",summary="Ước lượng thời lượng kịch bản")
 @io.swagger.v3.oas.annotations.responses.ApiResponses({
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="200",description="Thống kê tối đa 30 Mission COMPLETED. OWNER và MEMBER của House được xem.",useReturnTypeSchema=true,content=@Content(mediaType=JSON,examples=@ExampleObject(value="{\"data\":{\"sampleCount\":20,\"averageSeconds\":420,\"p90Seconds\":480,\"source\":\"HISTORY\",\"bufferSeconds\":60,\"reservationSeconds\":540}}"))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="400",description="Thiếu hoặc sai kiểu tham số",content=@Content(mediaType=JSON,schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"INVALID_REQUEST\",\"message\":\"Tham số yêu cầu không hợp lệ.\",\"fieldErrors\":{}}"))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="401",description="Chưa xác thực",content=@Content(mediaType=JSON,schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value=UNAUTHORIZED))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="403",description="Cần quyền OWNER hoặc MEMBER",content=@Content(mediaType=JSON,schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value=HOUSE_DENIED))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="404",description="Workflow hoặc Robot không thuộc House",content=@Content(mediaType=JSON,schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value=WORKFLOW_NOT_FOUND))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="409",description="Workflow chưa ACTIVE hoặc không xác định được Robot mặc định",content=@Content(mediaType=JSON,schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value=WORKFLOW_INACTIVE)))
 })
 public ApiResponse<DurationEstimate> estimate(@Parameter(hidden=true) Principal p,
     @Parameter(description="House mà tài khoản có membership ACTIVE",example="1") @PathVariable Long houseId,
     @Parameter(description="ID của phiên bản Workflow ACTIVE",example="12") @RequestParam Long workflowId,
     @Parameter(description="ID Robot. Bỏ trống khi House chỉ có một Robot.",example="21") @RequestParam(required=false) Long robotId) {
  return ApiResponse.of(service.durationEstimate(id(p),houseId,workflowId,robotId));
 }
 @GetMapping @Operation(operationId="listHouseSchedules",summary="Liệt kê Schedule của House")
 @io.swagger.v3.oas.annotations.responses.ApiResponses({
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="200",description="Danh sách Schedule theo trang (mặc định size=20, hỗ trợ lọc status và search). OWNER và MEMBER của House được xem.",useReturnTypeSchema=true,content=@Content(mediaType=JSON,examples=@ExampleObject(value="{\"data\":{\"content\":[],\"totalElements\":0,\"totalPages\":0,\"size\":9,\"number\":0}}"))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="401",description="Chưa xác thực",content=@Content(mediaType=JSON,schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value=UNAUTHORIZED))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="403",description="Cần quyền OWNER hoặc MEMBER",content=@Content(mediaType=JSON,schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value=HOUSE_DENIED)))
 })
 public ApiResponse<Page<View>> list(@Parameter(hidden=true) Principal p,
     @Parameter(description="House mà tài khoản có membership ACTIVE",example="1") @PathVariable Long houseId,
     @Parameter(description="Lọc trạng thái ACTIVE, PAUSED, EXPIRED hoặc FAILED; bỏ qua để lấy tất cả",example="ACTIVE") @RequestParam(required=false) String status,
     @Parameter(description="Tìm gần đúng theo tên hoặc mô tả lịch trình",example="tuần tra") @RequestParam(required=false) String search,
     @org.springdoc.core.annotations.ParameterObject @PageableDefault(size=20,sort="createdAt",direction=Sort.Direction.DESC) Pageable page){
  return ApiResponse.of(service.list(id(p),houseId,status,search,page));
 }
 @GetMapping("/{scheduleId}") @Operation(operationId="getHouseSchedule",summary="Xem Schedule") @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="200",description="Chi tiết Schedule",useReturnTypeSchema=true,content=@Content(mediaType="application/json",examples=@ExampleObject(value="{\"data\":{\"scheduleId\":1,\"timezone\":\"Asia/Ho_Chi_Minh\"}}"))) public ApiResponse<View> get(@Parameter(hidden=true) Principal p,@PathVariable Long houseId,@PathVariable Long scheduleId){return ApiResponse.of(service.get(id(p),houseId,scheduleId));}
 @PutMapping("/{scheduleId}") @Operation(operationId="updateHouseSchedule",summary="Sửa Schedule")
 @io.swagger.v3.oas.annotations.responses.ApiResponses({
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="200",description="OWNER cập nhật Schedule. Bỏ qua busyDelaySeconds để giữ thiết lập đã lưu.",useReturnTypeSchema=true,content=@Content(mediaType=JSON,examples=@ExampleObject(value="{\"data\":{\"scheduleId\":1,\"status\":\"PAUSED\",\"busyDelaySeconds\":300}}"))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="400",description="Cấu hình hoặc thời gian không hợp lệ",content=@Content(mediaType=JSON,schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value=INVALID_WINDOW))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="401",description="Chưa xác thực",content=@Content(mediaType=JSON,schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value=UNAUTHORIZED))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="403",description="Cần quyền OWNER",content=@Content(mediaType=JSON,schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value=OWNER_ONLY))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="404",description="Schedule, Workflow hoặc Robot không thuộc House",content=@Content(mediaType=JSON,schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value=NOT_FOUND))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="409",description=CONFLICT_RULE+" SCHEDULE_ACTIVE_EDIT_DENIED nếu lịch đang bật và applyWhileActive=false. Khi xung đột, lịch cũ tiếp tục chạy theo cấu hình cũ.",content=@Content(mediaType=JSON,schema=@Schema(implementation=ApiError.class),examples={@ExampleObject(name="conflict",value=CONFLICT_EXAMPLE),@ExampleObject(name="active",value="{\"code\":\"SCHEDULE_ACTIVE_EDIT_DENIED\",\"message\":\"Tạm dừng lịch trước khi sửa.\",\"fieldErrors\":{}}")} ))
 })
 public ApiResponse<View> update(@Parameter(hidden=true) Principal p,
     @Parameter(description="House mà tài khoản là OWNER",example="1") @PathVariable Long houseId,
     @Parameter(description="Schedule thuộc House",example="21") @PathVariable Long scheduleId,
     @Parameter(description="Cho phép lưu trực tiếp lịch đang bật trong một giao dịch.",example="true")
       @RequestParam(defaultValue="false") boolean applyWhileActive, @Valid @RequestBody Write b) {
  return ApiResponse.of(service.update(id(p),houseId,scheduleId,b,applyWhileActive));
 }

 @PostMapping("/{scheduleId}/enable") @Operation(operationId="enableHouseSchedule",summary="Bật Schedule")
 @io.swagger.v3.oas.annotations.responses.ApiResponses({
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="200",description="OWNER bật Schedule",useReturnTypeSchema=true,content=@Content(mediaType=JSON,examples=@ExampleObject(value="{\"data\":{\"scheduleId\":1,\"status\":\"ACTIVE\",\"busyDelaySeconds\":300}}"))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="400",description="Schedule cũ thiếu Workflow hoặc tham số không hợp lệ",content=@Content(mediaType=JSON,schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"WORKFLOW_REQUIRED\",\"message\":\"Cần workflowId.\",\"fieldErrors\":{}}"))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="401",description="Chưa xác thực",content=@Content(mediaType=JSON,schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value=UNAUTHORIZED))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="403",description="Cần quyền OWNER",content=@Content(mediaType=JSON,schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value=OWNER_ONLY))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="404",description="Schedule, Workflow hoặc Robot không thuộc House",content=@Content(mediaType=JSON,schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value=NOT_FOUND))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="409",description=CONFLICT_RULE+" Cũng trả khi Workflow hoặc lựa chọn Robot chưa hợp lệ.",content=@Content(mediaType=JSON,schema=@Schema(implementation=ApiError.class),examples={@ExampleObject(name="conflict",value=CONFLICT_EXAMPLE),@ExampleObject(name="inactive",value=WORKFLOW_INACTIVE)}))
 })
 public ApiResponse<View> enable(@Parameter(hidden=true) Principal p,
     @Parameter(description="House mà tài khoản là OWNER",example="1") @PathVariable Long houseId,
     @Parameter(description="Schedule thuộc House",example="21") @PathVariable Long scheduleId) {
  return ApiResponse.of(service.toggle(id(p),houseId,scheduleId,true));
 }
 @PostMapping("/{scheduleId}/disable") @Operation(operationId="disableHouseSchedule",summary="Tạm dừng Schedule") @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="200",description="Schedule PAUSED",useReturnTypeSchema=true,content=@Content(mediaType="application/json",examples=@ExampleObject(value="{\"data\":{\"status\":\"PAUSED\"}}"))) public ApiResponse<View> disable(@Parameter(hidden=true) Principal p,@PathVariable Long houseId,@PathVariable Long scheduleId){return ApiResponse.of(service.toggle(id(p),houseId,scheduleId,false));}
 @DeleteMapping("/{scheduleId}") @Operation(operationId="deleteHouseSchedule",summary="Xóa Schedule chưa chạy") @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="204",description="Đã xóa") public ResponseEntity<Void> delete(@Parameter(hidden=true) Principal p,@PathVariable Long houseId,@PathVariable Long scheduleId){service.delete(id(p),houseId,scheduleId);return ResponseEntity.noContent().build();}
 @GetMapping("/{scheduleId}/history") @Operation(operationId="listScheduleHistory",summary="Xem lịch sử kích hoạt Schedule") @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="200",description="Execution history",useReturnTypeSchema=true,content=@Content(mediaType="application/json",examples=@ExampleObject(value="{\"data\":[]}"))) public ApiResponse<List<Execution>> history(@Parameter(hidden=true) Principal p,@PathVariable Long houseId,@PathVariable Long scheduleId){return ApiResponse.of(service.history(id(p),houseId,scheduleId));}

 @GetMapping("/{scheduleId}/history/page")
 @Operation(operationId="listScheduleHistoryPage",summary="Phân trang lịch sử kích hoạt Schedule")
 @io.swagger.v3.oas.annotations.responses.ApiResponses({
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="200",description="Trang lịch sử kích hoạt của Schedule (mặc định size=10, mới nhất trước). OWNER và MEMBER của House được xem.",useReturnTypeSchema=true,content=@Content(mediaType=JSON,examples=@ExampleObject(value="{\"data\":{\"content\":[],\"totalElements\":0,\"totalPages\":0,\"size\":10,\"number\":0}}"))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="401",description="Chưa xác thực",content=@Content(mediaType=JSON,schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value=UNAUTHORIZED))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="403",description="Cần quyền OWNER hoặc MEMBER",content=@Content(mediaType=JSON,schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value=HOUSE_DENIED))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="404",description="Không tìm thấy Schedule trong House",content=@Content(mediaType=JSON,schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value=NOT_FOUND)))
 })
 public ApiResponse<Page<Execution>> historyPage(
     @Parameter(hidden=true) Principal p,
     @Parameter(description="House mà tài khoản có membership ACTIVE",example="1") @PathVariable Long houseId,
     @Parameter(description="Schedule thuộc House",example="21") @PathVariable Long scheduleId,
     @org.springdoc.core.annotations.ParameterObject @PageableDefault(size=10,sort="scheduledAt",direction=Sort.Direction.DESC) Pageable page) {
  return ApiResponse.of(service.historyPage(id(p),houseId,scheduleId,page));
 }
}

