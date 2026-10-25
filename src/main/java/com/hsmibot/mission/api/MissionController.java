package com.hsmibot.mission.api;

import com.hsmibot.common.api.ApiResponse;
import com.hsmibot.common.security.CurrentAccountResolver;
import com.hsmibot.mission.entity.MissionStatus;
import com.hsmibot.mission.service.MissionService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.data.domain.*;
import org.springframework.data.web.PageableDefault;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import java.security.Principal;
import java.time.LocalDateTime;
import java.util.List;

@RestController @RequestMapping("/api")
@Tag(name="Workflow & Mission", description="Mission, trạng thái, sự kiện và lịch sử vận hành robot.")
@SecurityRequirement(name="bearerAuth")
@ApiResponses({
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="400", description="Dữ liệu hoặc bộ lọc không hợp lệ", content=@Content(mediaType="application/json", schema=@Schema(implementation=com.hsmibot.common.api.ApiError.class), examples=@ExampleObject(value="{\"code\":\"INVALID_REQUEST\",\"message\":\"Tham số yêu cầu không hợp lệ.\",\"fieldErrors\":{}}"))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="401", description="Thiếu, sai hoặc hết hạn Bearer JWT", content=@Content(mediaType="application/json", schema=@Schema(implementation=com.hsmibot.common.api.ApiError.class), examples=@ExampleObject(value="{\"code\":\"UNAUTHORIZED\",\"message\":\"Vui lòng đăng nhập lại.\",\"fieldErrors\":{}}"))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="403", description="ADMIN_HOUSE_ACCESS_DENIED, HOUSE_POLICY_DENIED, BINDING_REQUIRED, BINDING_EXECUTION_DENIED, MISSION_CONTROL_DENIED, MISSION_PARAMETERS_DENIED, HOUSE_OWNER_REQUIRED hoặc membership/Account không hoạt động", content=@Content(mediaType="application/json", schema=@Schema(implementation=com.hsmibot.common.api.ApiError.class), examples=@ExampleObject(value="{\"code\":\"HOUSE_ACCESS_DENIED\",\"message\":\"Bạn không có quyền truy cập nhà này.\",\"fieldErrors\":{}}"))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="404", description="Không tìm thấy Mission, Robot hoặc Zone phù hợp", content=@Content(mediaType="application/json", schema=@Schema(implementation=com.hsmibot.common.api.ApiError.class), examples=@ExampleObject(value="{\"code\":\"MISSION_NOT_FOUND\",\"message\":\"Không tìm thấy Mission.\",\"fieldErrors\":{}}"))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="409", description="Chuyển trạng thái/Binding không hợp lệ; ROBOT_BUSY, ROBOT_RECONCILIATION_REQUIRED, WORKFLOW_ACTION_NOT_EXECUTABLE, MISSION_EXECUTION_SOURCE_REQUIRED, MISSION_PAUSE_UNSUPPORTED, MISSION_REQUEST_KEY_CONFLICT hoặc khóa event trùng", content=@Content(mediaType="application/json", schema=@Schema(implementation=com.hsmibot.common.api.ApiError.class), examples={
        @ExampleObject(name="transition", value="{\"code\":\"MISSION_INVALID_TRANSITION\",\"message\":\"Không thể chuyển Mission từ CANCELLED sang RUNNING\",\"fieldErrors\":{}}"),
        @ExampleObject(name="eventKey", value="{\"code\":\"MISSION_EVENT_KEY_CONFLICT\",\"message\":\"Khóa sự kiện đã được sử dụng cho Mission khác.\",\"fieldErrors\":{}}")
    }))
    ,@io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="503",description="ROBOT_EXECUTION_UNAVAILABLE: chưa cấu hình adapter Robot",content=@Content(mediaType="application/json",schema=@Schema(implementation=com.hsmibot.common.api.ApiError.class),examples=@ExampleObject(value="{\"code\":\"ROBOT_EXECUTION_UNAVAILABLE\",\"message\":\"Chưa cấu hình bộ thực thi Robot.\",\"fieldErrors\":{}}")))
})
public class MissionController {
    private final MissionService service; private final CurrentAccountResolver accounts;
    public MissionController(MissionService service, CurrentAccountResolver accounts){this.service=service;this.accounts=accounts;}
    private Long id(@Parameter(hidden=true) Principal p,Long header){return accounts.resolve(p,header);}

    @Operation(operationId="listHouseRobots",summary="Danh sách Robot thuộc House")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="200",description="Danh sách Robot thuộc House",content=@Content(mediaType="application/json",schema=@Schema(implementation=MissionDtos.RobotListResponse.class),examples=@ExampleObject(value="{\"data\":[{\"robotId\":7,\"houseId\":1,\"robotName\":\"HSMIBot-01\",\"serialNumber\":\"HSMI-001\",\"model\":\"HSMIBot Pro\",\"status\":\"IDLE\",\"batteryLevel\":95.0}]}")))
    @GetMapping("/houses/{houseId}/robots")
    public ApiResponse<List<MissionDtos.RobotSummaryView>> listRobots(@Parameter(hidden=true) Principal p,@Parameter(hidden=true) @RequestHeader(value="X-Account-Id",required=false) Long header,@Parameter(description="House của USER có membership ACTIVE",example="1") @PathVariable Long houseId){return ApiResponse.of(service.listRobots(id(p,header),houseId));}

    @Operation(operationId="createMission",summary="Tạo Mission")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="201",description="Mission QUEUED, snapshot, Task/Step và reservation đã lưu với Binding; Idempotency-Key trả lại Mission cũ",content=@Content(mediaType="application/json",schema=@Schema(implementation=MissionDtos.ViewResponse.class),examples=@ExampleObject(value="{\"data\":{\"id\":1,\"status\":\"QUEUED\"}}")))
    @PostMapping("/houses/{houseId}/missions") @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<MissionDtos.View> create(@Parameter(hidden=true) Principal p,@Parameter(hidden=true) @RequestHeader(value="X-Account-Id",required=false) Long header,@Parameter(description="House của USER có membership ACTIVE; MEMBER tạo Mission qua Binding được phép", example="1") @PathVariable Long houseId,@Parameter(description="Khóa chống tạo trùng, 1..128 ký tự chữ/số/_.:-; cùng robot và tài khoản, nội dung khác trả 409",example="run-20261018-001") @RequestHeader(value="Idempotency-Key",required=false) String requestKey,@Valid @RequestBody MissionDtos.Create body){return ApiResponse.of(service.create(id(p,header),houseId,body,requestKey));}

    @Operation(operationId="listMissions",summary="Liệt kê Mission")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="200",description="Danh sách Mission",content=@Content(mediaType="application/json",schema=@Schema(implementation=MissionDtos.MissionPage.class),examples=@ExampleObject(value="{\"content\":[],\"totalElements\":0,\"totalPages\":0,\"size\":20,\"number\":0}")))
    @GetMapping("/houses/{houseId}/missions")
    public Page<MissionDtos.View> list(@Parameter(hidden=true) Principal p,@Parameter(hidden=true) @RequestHeader(value="X-Account-Id",required=false) Long header,@Parameter(description="House của USER có membership ACTIVE; MEMBER tạo Mission qua Binding được phép", example="1") @PathVariable Long houseId,@Parameter(description="Trạng thái QUEUED, RUNNING, PAUSED (legacy), CANCEL_REQUESTED, RECONCILING, COMPLETED, FAILED hoặc CANCELLED (hỗ trợ nhiều trạng thái phân tách dấu phẩy); bỏ qua để lấy tất cả") @RequestParam(required=false) String status,@Parameter(description="Từ khóa tìm theo tên hoặc loại Mission; tùy chọn") @RequestParam(required=false) String search,@Parameter(description="Lọc Robot trong House; bỏ qua để lấy tất cả") @RequestParam(required=false) Long robotId,@Parameter(description="Thời điểm bắt đầu bao gồm, ISO local date-time UTC; tùy chọn", example="2026-10-18T00:00:00") @RequestParam(required=false) @DateTimeFormat(iso=DateTimeFormat.ISO.DATE_TIME) LocalDateTime from,@Parameter(description="Thời điểm kết thúc không bao gồm, sau from; tùy chọn", example="2026-10-19T00:00:00") @RequestParam(required=false) @DateTimeFormat(iso=DateTimeFormat.ISO.DATE_TIME) LocalDateTime to,@org.springdoc.core.annotations.ParameterObject @PageableDefault(size=20,sort="createdAt",direction=Sort.Direction.DESC) Pageable page){return service.list(id(p,header),houseId,status,search,robotId,from,to,page);}

    @Operation(operationId="getMission",summary="Xem Mission")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="200",description="Mission",content=@Content(mediaType="application/json",schema=@Schema(implementation=MissionDtos.ViewResponse.class),examples=@ExampleObject(value="{\"data\":{\"id\":1,\"status\":\"QUEUED\"}}")))
    @GetMapping("/missions/{missionId}") public ApiResponse<MissionDtos.View> get(@Parameter(hidden=true) Principal p,@Parameter(hidden=true) @RequestHeader(value="X-Account-Id",required=false) Long header,@Parameter(description="Mission thuộc House mà tài khoản có membership ACTIVE", example="1") @PathVariable Long missionId){return ApiResponse.of(service.get(id(p,header),missionId));}

    @Operation(operationId="startMission",summary="Bắt đầu Mission")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="200",description="Executor bắt đầu Mission QUEUED qua Binding; kết quả phản ánh trạng thái thực thi hiện tại",content=@Content(mediaType="application/json",schema=@Schema(implementation=MissionDtos.ViewResponse.class),examples=@ExampleObject(value="{\"data\":{\"id\":1,\"status\":\"RUNNING\"}}")))
    @PostMapping("/missions/{missionId}/start") public ApiResponse<MissionDtos.View> start(@Parameter(hidden=true) Principal p,@Parameter(hidden=true) @RequestHeader(value="X-Account-Id",required=false) Long header,@Parameter(description="Mission thuộc House mà tài khoản có membership ACTIVE", example="1") @PathVariable Long missionId){return ApiResponse.of(service.transition(id(p,header),missionId,MissionStatus.RUNNING,null));}

    @Operation(operationId="pauseMission",summary="Tạm dừng Mission")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="409",description="MISSION_PAUSE_UNSUPPORTED: chưa hỗ trợ pause/resume",content=@Content(mediaType="application/json",schema=@Schema(implementation=com.hsmibot.common.api.ApiError.class),examples=@ExampleObject(value="{\"code\":\"MISSION_PAUSE_UNSUPPORTED\",\"message\":\"Chưa hỗ trợ pause/resume thực thi Robot.\",\"fieldErrors\":{}}")))
    @PostMapping("/missions/{missionId}/pause") public ApiResponse<MissionDtos.View> pause(@Parameter(hidden=true) Principal p,@Parameter(hidden=true) @RequestHeader(value="X-Account-Id",required=false) Long header,@Parameter(description="Mission thuộc House mà tài khoản có membership ACTIVE", example="1") @PathVariable Long missionId){return ApiResponse.of(service.transition(id(p,header),missionId,MissionStatus.PAUSED,null));}

    @Operation(operationId="resumeMission",summary="Tiếp tục Mission")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="409",description="MISSION_PAUSE_UNSUPPORTED: chưa hỗ trợ pause/resume",content=@Content(mediaType="application/json",schema=@Schema(implementation=com.hsmibot.common.api.ApiError.class),examples=@ExampleObject(value="{\"code\":\"MISSION_PAUSE_UNSUPPORTED\",\"message\":\"Chưa hỗ trợ pause/resume thực thi Robot.\",\"fieldErrors\":{}}")))
    @PostMapping("/missions/{missionId}/resume") public ApiResponse<MissionDtos.View> resume(@Parameter(hidden=true) Principal p,@Parameter(hidden=true) @RequestHeader(value="X-Account-Id",required=false) Long header,@Parameter(description="Mission thuộc House mà tài khoản có membership ACTIVE", example="1") @PathVariable Long missionId){return ApiResponse.of(service.transition(id(p,header),missionId,MissionStatus.PAUSED,null));}

    @Operation(operationId="cancelMission",summary="Hủy Mission")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="200",description="Hủy cục bộ nếu chưa dispatch; nếu đã dispatch trả trạng thái CANCEL_REQUESTED/RECONCILING đến khi có terminal result",content=@Content(mediaType="application/json",schema=@Schema(implementation=MissionDtos.ViewResponse.class),examples=@ExampleObject(value="{\"data\":{\"id\":1,\"status\":\"CANCELLED\"}}")))
    @PostMapping("/missions/{missionId}/cancel") public ApiResponse<MissionDtos.View> cancel(@Parameter(hidden=true) Principal p,@Parameter(hidden=true) @RequestHeader(value="X-Account-Id",required=false) Long header,@Parameter(description="Mission thuộc House mà tài khoản có membership ACTIVE", example="1") @PathVariable Long missionId,@Parameter(description="Lý do hủy tùy chọn; tối đa 500 ký tự; yêu cầu hủy qua execution port; không coi ACK là đã hủy") @RequestParam(required=false) @jakarta.validation.constraints.Size(max=500) String reason){return ApiResponse.of(service.transition(id(p,header),missionId,MissionStatus.CANCELLED,reason));}

    @Operation(operationId="listMissionHistory",summary="Xem lịch sử trạng thái Mission")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="200",description="Lịch sử trạng thái",content=@Content(mediaType="application/json",schema=@Schema(implementation=MissionDtos.HistoryPage.class),examples=@ExampleObject(value="{\"content\":[],\"totalElements\":0,\"totalPages\":0,\"size\":20,\"number\":0}")))
    @GetMapping("/missions/{missionId}/history") public Page<MissionDtos.HistoryView> history(@Parameter(hidden=true) Principal p,@Parameter(hidden=true) @RequestHeader(value="X-Account-Id",required=false) Long header,@Parameter(description="Mission thuộc House mà tài khoản có membership ACTIVE", example="1") @PathVariable Long missionId,@org.springdoc.core.annotations.ParameterObject @PageableDefault(size=20,sort="occurredAt",direction=Sort.Direction.DESC) Pageable page){return service.history(id(p,header),missionId,page);}

    @Operation(operationId="recordMissionEvent",summary="Ghi nhận sự kiện Mission")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="201",description="Event đã ghi nhận",content=@Content(mediaType="application/json",schema=@Schema(implementation=MissionDtos.EventResponse.class),examples=@ExampleObject(value="{\"data\":{\"id\":1,\"eventType\":\"WAYPOINT_REACHED\"}}")))
    @PostMapping("/missions/{missionId}/events") @ResponseStatus(HttpStatus.CREATED) public ApiResponse<MissionDtos.EventView> event(@Parameter(hidden=true) Principal p,@Parameter(hidden=true) @RequestHeader(value="X-Account-Id",required=false) Long header,@Parameter(description="Mission thuộc House mà tài khoản có membership ACTIVE", example="1") @PathVariable Long missionId,@Valid @RequestBody MissionDtos.Event body){return ApiResponse.of(service.appendEvent(id(p,header),missionId,body));}

    @Operation(operationId="listMissionEvents",summary="Lọc lịch sử sự kiện Mission")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="200",description="Lịch sử event",content=@Content(mediaType="application/json",schema=@Schema(implementation=MissionDtos.EventPage.class),examples=@ExampleObject(value="{\"content\":[],\"totalElements\":0,\"totalPages\":0,\"size\":20,\"number\":0}")))
    @GetMapping("/houses/{houseId}/mission-events") public Page<MissionDtos.EventView> events(@Parameter(hidden=true) Principal p,@Parameter(hidden=true) @RequestHeader(value="X-Account-Id",required=false) Long header,@Parameter(description="House của USER có membership ACTIVE; MEMBER tạo Mission qua Binding được phép", example="1") @PathVariable Long houseId,@Parameter(description="Lọc chính xác loại sự kiện; bỏ qua để lấy tất cả", example="WAYPOINT_REACHED") @RequestParam(required=false) String eventType,@Parameter(description="Lọc mức độ sự kiện (INFO, WARNING, HIGH, CRITICAL; hỗ trợ phân tách dấu phẩy); tùy chọn", example="WARNING") @RequestParam(required=false) String severity,@Parameter(description="Lọc theo ID Mission; tùy chọn", example="1") @RequestParam(required=false) Long missionId,@Parameter(description="Thời điểm bắt đầu bao gồm, ISO local date-time UTC; tùy chọn", example="2026-10-18T00:00:00") @RequestParam(required=false) @DateTimeFormat(iso=DateTimeFormat.ISO.DATE_TIME) LocalDateTime from,@Parameter(description="Thời điểm kết thúc không bao gồm, sau from; tùy chọn", example="2026-10-19T00:00:00") @RequestParam(required=false) @DateTimeFormat(iso=DateTimeFormat.ISO.DATE_TIME) LocalDateTime to,@org.springdoc.core.annotations.ParameterObject @PageableDefault(size=20,sort="occurredAt",direction=Sort.Direction.DESC) Pageable page){return service.eventList(id(p,header),houseId,eventType,severity,missionId,from,to,page);}
}
