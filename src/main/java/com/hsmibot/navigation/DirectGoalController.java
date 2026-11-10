package com.hsmibot.navigation;

import com.hsmibot.common.api.ApiError;
import com.hsmibot.common.api.ApiResponse;
import com.hsmibot.navigation.NavigationDtos.*;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping(value="/api/houses/{houseId}/robots/{robotId}/navigation/goals",produces="application/json")
@Tag(name="Robot")
@SecurityRequirement(name="bearerAuth")
@ApiResponses({
 @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="401",description="JWT thiếu hoặc hết hạn",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value=DirectGoalController.UNAUTHORIZED))),
 @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="403",description="HOUSE_ACCESS_DENIED: không phải thành viên ACTIVE; MISSION_CONTROL_DENIED: MEMBER hủy goal của người khác",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"HOUSE_ACCESS_DENIED\",\"message\":\"Bạn không có quyền truy cập nhà này.\",\"fieldErrors\":{}}"))),
 @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="404",description="ROBOT_NOT_FOUND hoặc DIRECT_GOAL_NOT_FOUND",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"DIRECT_GOAL_NOT_FOUND\",\"message\":\"Không tìm thấy Direct Goal.\",\"fieldErrors\":{}}")))
})
public class DirectGoalController {
 static final String UNAUTHORIZED="{\"code\":\"UNAUTHORIZED\",\"message\":\"Vui lòng đăng nhập lại.\",\"fieldErrors\":{}}";
 static final String VIEW="{\"missionId\":900,\"houseId\":10,\"robotId\":3,\"mapId\":101,\"x\":1.25,\"y\":-0.5,\"yaw\":1.5708,"
   +"\"missionStatus\":\"RUNNING\",\"goalStatus\":\"RUNNING\",\"errorCode\":null,\"errorMessage\":null,"
   +"\"createdAt\":\"2026-11-10T12:00:00\",\"startedAt\":\"2026-11-10T12:00:00\",\"completedAt\":null}";
 private final DirectGoalService service;
 public DirectGoalController(DirectGoalService service){this.service=service;}

 @Operation(operationId="createDirectGoal",summary="Gửi Robot tới một điểm trên Map")
 @ApiResponses({
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="201",description="Mission Direct Goal đã tạo và bắt đầu; Idempotency-Key trùng trả lại goal cũ",content=@Content(mediaType="application/json",schema=@Schema(implementation=DirectGoalResponse.class),examples=@ExampleObject(value="{\"data\":"+VIEW+"}"))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="400",description="VALIDATION_FAILED, INVALID_REQUEST hoặc COORDINATE_OUT_OF_BOUNDS (ngoài raster Map)",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"COORDINATE_OUT_OF_BOUNDS\",\"message\":\"Tọa độ nằm ngoài Map.\",\"fieldErrors\":{}}"))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="409",description="ROBOT_MAP_UNAVAILABLE, MAP_MISMATCH, MAP_ROTATION_UNSUPPORTED, GOAL_IN_KEEP_OUT_ZONE, ROBOT_BUSY, TELEOP_ACTIVE, CONFIG_SYNC_IN_PROGRESS hoặc MISSION_REQUEST_KEY_CONFLICT",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples={
   @ExampleObject(name="busy",value="{\"code\":\"ROBOT_BUSY\",\"message\":\"Robot đang có Mission chờ hoặc đang chạy.\",\"fieldErrors\":{}}"),
   @ExampleObject(name="keepOut",value="{\"code\":\"GOAL_IN_KEEP_OUT_ZONE\",\"message\":\"Điểm nằm trong Zone cấm vào 'ZONE_A'.\",\"fieldErrors\":{}}")})),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="503",description="ROBOT_EXECUTION_UNAVAILABLE: chưa cấu hình MQTT cho Robot",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"ROBOT_EXECUTION_UNAVAILABLE\",\"message\":\"Chưa cấu hình MQTT cho Robot này.\",\"fieldErrors\":{}}")))
 })
 @PostMapping @ResponseStatus(HttpStatus.CREATED)
 public ApiResponse<DirectGoalView> create(@Parameter(hidden=true) @AuthenticationPrincipal Jwt jwt,
   @Parameter(description="ID House; thành viên ACTIVE (OWNER hoặc MEMBER)",required=true,example="10") @PathVariable Long houseId,
   @Parameter(description="ID Robot thuộc House",required=true,example="3") @PathVariable Long robotId,
   @Parameter(description="Khóa chống tạo trùng, 1..128 ký tự chữ/số/_.:-; cùng robot và tài khoản, nội dung khác trả 409",example="goal-20261110-001") @RequestHeader(value="Idempotency-Key",required=false) String requestKey,
   @Valid @RequestBody DirectGoalRequest body){
  return ApiResponse.of(service.create(Long.valueOf(jwt.getSubject()),houseId,robotId,body,requestKey));
 }

 @Operation(operationId="getCurrentDirectGoal",summary="Xem Direct Goal gần nhất của Robot")
 @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="200",description="Direct Goal mới nhất, kể cả đã kết thúc",content=@Content(mediaType="application/json",schema=@Schema(implementation=DirectGoalResponse.class),examples=@ExampleObject(value="{\"data\":"+VIEW+"}")))
 @GetMapping("/current")
 public ApiResponse<DirectGoalView> current(@Parameter(hidden=true) @AuthenticationPrincipal Jwt jwt,
   @Parameter(description="ID House; thành viên ACTIVE",required=true,example="10") @PathVariable Long houseId,
   @Parameter(description="ID Robot thuộc House",required=true,example="3") @PathVariable Long robotId){
  return ApiResponse.of(service.current(Long.valueOf(jwt.getSubject()),houseId,robotId));
 }

 @Operation(operationId="getDirectGoal",summary="Xem một Direct Goal")
 @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="200",description="Direct Goal",content=@Content(mediaType="application/json",schema=@Schema(implementation=DirectGoalResponse.class),examples=@ExampleObject(value="{\"data\":"+VIEW+"}")))
 @GetMapping("/{missionId}")
 public ApiResponse<DirectGoalView> get(@Parameter(hidden=true) @AuthenticationPrincipal Jwt jwt,
   @Parameter(description="ID House; thành viên ACTIVE",required=true,example="10") @PathVariable Long houseId,
   @Parameter(description="ID Robot thuộc House",required=true,example="3") @PathVariable Long robotId,
   @Parameter(description="missionId của Direct Goal",required=true,example="900") @PathVariable Long missionId){
  return ApiResponse.of(service.get(Long.valueOf(jwt.getSubject()),houseId,robotId,missionId));
 }

 @Operation(operationId="cancelDirectGoal",summary="Hủy Direct Goal")
 @ApiResponses({
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="200",description="Chưa gửi: CANCELED ngay; đã gửi: CANCELING đến khi Robot báo kết quả; không bao giờ báo SUCCEEDED vì hủy",content=@Content(mediaType="application/json",schema=@Schema(implementation=DirectGoalResponse.class),examples=@ExampleObject(value="{\"data\":{\"missionId\":900,\"houseId\":10,\"robotId\":3,\"mapId\":101,\"x\":1.25,\"y\":-0.5,\"yaw\":1.5708,\"missionStatus\":\"CANCEL_REQUESTED\",\"goalStatus\":\"CANCELING\",\"errorCode\":null,\"errorMessage\":null,\"createdAt\":\"2026-11-10T12:00:00\",\"startedAt\":\"2026-11-10T12:00:00\",\"completedAt\":null}}"))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="400",description="Lý do quá 500 ký tự",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"INVALID_REQUEST\",\"message\":\"Lý do tối đa 500 ký tự.\",\"fieldErrors\":{}}"))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="409",description="MISSION_INVALID_TRANSITION: goal đã kết thúc",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"MISSION_INVALID_TRANSITION\",\"message\":\"Mission đã kết thúc.\",\"fieldErrors\":{}}")))
 })
 @PostMapping("/{missionId}/cancel")
 public ApiResponse<DirectGoalView> cancel(@Parameter(hidden=true) @AuthenticationPrincipal Jwt jwt,
   @Parameter(description="ID House; OWNER hủy mọi goal, MEMBER chỉ goal của mình",required=true,example="10") @PathVariable Long houseId,
   @Parameter(description="ID Robot thuộc House",required=true,example="3") @PathVariable Long robotId,
   @Parameter(description="missionId của Direct Goal",required=true,example="900") @PathVariable Long missionId,
   @Parameter(description="Lý do hủy tùy chọn, tối đa 500 ký tự") @RequestParam(required=false) String reason){
  return ApiResponse.of(service.cancel(Long.valueOf(jwt.getSubject()),houseId,robotId,missionId,reason));
 }
}
