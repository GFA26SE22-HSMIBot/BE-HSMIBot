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
@RequestMapping(value="/api/houses/{houseId}/robots/{robotId}/localization",produces="application/json")
@Tag(name="Robot")
@SecurityRequirement(name="bearerAuth")
@ApiResponses({
 @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="401",description="JWT thiếu hoặc hết hạn",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value=DirectGoalController.UNAUTHORIZED))),
 @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="404",description="ROBOT_NOT_FOUND hoặc LOCALIZATION_REQUEST_NOT_FOUND",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"ROBOT_NOT_FOUND\",\"message\":\"Robot không thuộc House.\",\"fieldErrors\":{}}")))
})
public class LocalizationController {
 private static final String SENT="{\"data\":{\"requestId\":\"3f0c2a8e-6b1d-4c1e-9a55-0d7f1d7f6a01\",\"operation\":\"SET_INITIAL_POSE\",\"status\":\"SENT\",\"code\":null,\"sentAt\":\"2026-11-10T12:00:00Z\",\"observedAt\":null}}";
 private static final String OWNER="{\"code\":\"HOUSE_OWNER_REQUIRED\",\"message\":\"Chỉ chủ sở hữu được thực hiện thao tác này.\",\"fieldErrors\":{}}";
 private static final String UNAVAILABLE="{\"code\":\"ROBOT_OPERATION_UNAVAILABLE\",\"message\":\"Kênh MQTT tới Robot chưa sẵn sàng.\",\"fieldErrors\":{}}";
 private static final String BUSY="{\"code\":\"ROBOT_BUSY\",\"message\":\"Robot đang chạy Mission.\",\"fieldErrors\":{}}";
 private final LocalizationService service;
 public LocalizationController(LocalizationService service){this.service=service;}

 @Operation(operationId="setRobotInitialPose",summary="Đặt pose khởi tạo cho Robot")
 @ApiResponses({
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="202",description="OPERATION SET_INITIAL_POSE đã gửi (hết hạn sau 10 giây); kết quả qua GET request hoặc robot.operation.ack; không làm localization READY",content=@Content(mediaType="application/json",schema=@Schema(implementation=LocalizationRequestResponse.class),examples=@ExampleObject(value=SENT))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="400",description="VALIDATION_FAILED, INVALID_REQUEST hoặc COORDINATE_OUT_OF_BOUNDS",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"COORDINATE_OUT_OF_BOUNDS\",\"message\":\"Tọa độ nằm ngoài Map.\",\"fieldErrors\":{}}"))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="403",description="Chỉ OWNER ACTIVE của House",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value=OWNER))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="409",description="ROBOT_MAP_UNAVAILABLE, MAP_MISMATCH, MAP_ROTATION_UNSUPPORTED, GOAL_IN_KEEP_OUT_ZONE, ROBOT_BUSY hoặc TELEOP_ACTIVE",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value=BUSY))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="503",description="ROBOT_OPERATION_UNAVAILABLE: MQTT tắt, không phải Robot được cấu hình hoặc kênh chưa sẵn sàng",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value=UNAVAILABLE)))
 })
 @PostMapping("/initial-pose") @ResponseStatus(HttpStatus.ACCEPTED)
 public ApiResponse<LocalizationRequestView> initialPose(@Parameter(hidden=true) @AuthenticationPrincipal Jwt jwt,
   @Parameter(description="ID House; chỉ OWNER",required=true,example="10") @PathVariable Long houseId,
   @Parameter(description="ID Robot thuộc House",required=true,example="3") @PathVariable Long robotId,
   @Valid @RequestBody InitialPoseRequest body){
  return ApiResponse.of(service.initialPose(Long.valueOf(jwt.getSubject()),houseId,robotId,body));
 }

 @Operation(operationId="confirmRobotLocalization",summary="Yêu cầu Robot xác nhận localization")
 @ApiResponses({
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="202",description="OPERATION CONFIRM_LOCALIZATION đã gửi; Robot chỉ xác nhận khi có bằng chứng AMCL/scan/TF/START và covariance đạt",content=@Content(mediaType="application/json",schema=@Schema(implementation=LocalizationRequestResponse.class),examples=@ExampleObject(value="{\"data\":{\"requestId\":\"8d2b6c1e-4f3a-4b7e-9c11-2a6f0e5d9b30\",\"operation\":\"CONFIRM_LOCALIZATION\",\"status\":\"SENT\",\"code\":null,\"sentAt\":\"2026-11-10T12:00:05Z\",\"observedAt\":null}}"))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="403",description="Chỉ OWNER ACTIVE của House",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value=OWNER))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="409",description="ROBOT_BUSY hoặc TELEOP_ACTIVE",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value=BUSY))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="503",description="ROBOT_OPERATION_UNAVAILABLE",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value=UNAVAILABLE)))
 })
 @PostMapping("/confirm") @ResponseStatus(HttpStatus.ACCEPTED)
 public ApiResponse<LocalizationRequestView> confirm(@Parameter(hidden=true) @AuthenticationPrincipal Jwt jwt,
   @Parameter(description="ID House; chỉ OWNER",required=true,example="10") @PathVariable Long houseId,
   @Parameter(description="ID Robot thuộc House",required=true,example="3") @PathVariable Long robotId){
  return ApiResponse.of(service.confirm(Long.valueOf(jwt.getSubject()),houseId,robotId));
 }

 @Operation(operationId="autoLocalizeRobot",summary="Yêu cầu Robot tự xác định vị trí trên Map")
 @ApiResponses({
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="202",description="OPERATION AUTO_LOCALIZE đã gửi (hết hạn sau 10 giây). Robot so khớp scan LiDAR với Map đang dùng rồi gửi /initialpose: ACK AUTO_LOCALIZE_PUBLISHED, hoặc từ chối AUTO_LOCALIZE_NO_MATCH, AUTO_LOCALIZE_AMBIGUOUS, AUTO_LOCALIZE_TIMEOUT, SCAN_UNAVAILABLE. Không ghi START, không làm localization READY",content=@Content(mediaType="application/json",schema=@Schema(implementation=LocalizationRequestResponse.class),examples=@ExampleObject(value="{\"data\":{\"requestId\":\"5b7e1c2d-9a4f-4e3b-8c6d-1f2a3b4c5d6e\",\"operation\":\"AUTO_LOCALIZE\",\"status\":\"SENT\",\"code\":null,\"sentAt\":\"2026-11-14T07:00:00Z\",\"observedAt\":null}}"))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="403",description="Chỉ OWNER ACTIVE của House",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value=OWNER))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="409",description="ROBOT_BUSY, TELEOP_ACTIVE hoặc ROBOT_MODE_MAPPING",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value=BUSY))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="503",description="ROBOT_OPERATION_UNAVAILABLE",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value=UNAVAILABLE)))
 })
 @PostMapping("/auto") @ResponseStatus(HttpStatus.ACCEPTED)
 public ApiResponse<LocalizationRequestView> autoLocalize(@Parameter(hidden=true) @AuthenticationPrincipal Jwt jwt,
   @Parameter(description="ID House; chỉ OWNER",required=true,example="10") @PathVariable Long houseId,
   @Parameter(description="ID Robot thuộc House",required=true,example="3") @PathVariable Long robotId){
  return ApiResponse.of(service.autoLocalize(Long.valueOf(jwt.getSubject()),houseId,robotId));
 }

 @Operation(operationId="getRobotLocalizationRequest",summary="Xem kết quả yêu cầu localization")
 @ApiResponses({
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="200",description="SENT, ACCEPTED, REJECTED hoặc EXPIRED (không có ACK sau 15 giây); chỉ lưu trong bộ nhớ, mất khi Backend khởi động lại",content=@Content(mediaType="application/json",schema=@Schema(implementation=LocalizationRequestResponse.class),examples=@ExampleObject(value="{\"data\":{\"requestId\":\"3f0c2a8e-6b1d-4c1e-9a55-0d7f1d7f6a01\",\"operation\":\"SET_INITIAL_POSE\",\"status\":\"ACCEPTED\",\"code\":\"INITIAL_POSE_PUBLISHED\",\"sentAt\":\"2026-11-10T12:00:00Z\",\"observedAt\":\"2026-11-10T12:00:00.300Z\"}}"))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="403",description="Không phải thành viên ACTIVE của House",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"HOUSE_ACCESS_DENIED\",\"message\":\"Bạn không có quyền truy cập nhà này.\",\"fieldErrors\":{}}")))
 })
 @GetMapping("/requests/{requestId}")
 public ApiResponse<LocalizationRequestView> get(@Parameter(hidden=true) @AuthenticationPrincipal Jwt jwt,
   @Parameter(description="ID House; thành viên ACTIVE",required=true,example="10") @PathVariable Long houseId,
   @Parameter(description="ID Robot thuộc House",required=true,example="3") @PathVariable Long robotId,
   @Parameter(description="requestId UUID trả về khi gửi",required=true,example="3f0c2a8e-6b1d-4c1e-9a55-0d7f1d7f6a01") @PathVariable String requestId){
  return ApiResponse.of(service.get(Long.valueOf(jwt.getSubject()),houseId,robotId,requestId));
 }
}
