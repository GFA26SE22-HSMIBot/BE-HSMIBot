package com.hsmibot.navigation;

import com.hsmibot.common.api.ApiError;
import com.hsmibot.common.api.ApiResponse;
import com.hsmibot.navigation.NavigationDtos.LocalizationRequestResponse;
import com.hsmibot.navigation.NavigationDtos.LocalizationRequestView;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping(value="/api/houses/{houseId}/robots/{robotId}/gateway",produces="application/json")
@Tag(name="Robot")
@SecurityRequirement(name="bearerAuth")
public class GatewayMaintenanceController {
 private static final String SENT="{\"data\":{\"requestId\":\"3f0c2a8e-6b1d-4c1e-9a55-0d7f1d7f6a01\",\"operation\":\"RESTART_GATEWAY\",\"status\":\"SENT\",\"code\":null,\"sentAt\":\"2026-12-07T12:00:00Z\",\"observedAt\":null}}";
 private final LocalizationService service;
 public GatewayMaintenanceController(LocalizationService service){this.service=service;}

 @Operation(operationId="restartRobotGateway",summary="Khởi động lại kết nối của Robot")
 @ApiResponses({
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="202",description="Đã gửi yêu cầu. Robot chỉ nhận khi đang rảnh; kết nối ngắt vài giây rồi tự lên lại. Theo dõi qua GET localization/requests/{requestId}",content=@Content(mediaType="application/json",schema=@Schema(implementation=LocalizationRequestResponse.class),examples=@ExampleObject(value=SENT))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="401",description="JWT thiếu hoặc hết hạn",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value=DirectGoalController.UNAUTHORIZED))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="403",description="Chỉ OWNER ACTIVE của House",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"HOUSE_OWNER_REQUIRED\",\"message\":\"Chỉ chủ sở hữu được thực hiện thao tác này.\",\"fieldErrors\":{}}"))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="404",description="ROBOT_NOT_FOUND",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"ROBOT_NOT_FOUND\",\"message\":\"Robot không thuộc House.\",\"fieldErrors\":{}}"))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="409",description="ROBOT_BUSY hoặc TELEOP_ACTIVE",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"ROBOT_BUSY\",\"message\":\"Robot đang chạy Mission.\",\"fieldErrors\":{}}"))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="503",description="ROBOT_OPERATION_UNAVAILABLE",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"ROBOT_OPERATION_UNAVAILABLE\",\"message\":\"Kênh MQTT tới Robot chưa sẵn sàng.\",\"fieldErrors\":{}}")))
 })
 @PostMapping("/restart") @ResponseStatus(HttpStatus.ACCEPTED)
 public ApiResponse<LocalizationRequestView> restart(@Parameter(hidden=true) @AuthenticationPrincipal Jwt jwt,
   @Parameter(description="ID House; chỉ OWNER",required=true,example="10") @PathVariable Long houseId,
   @Parameter(description="ID Robot thuộc House",required=true,example="9") @PathVariable Long robotId){
  return ApiResponse.of(service.restartGateway(Long.valueOf(jwt.getSubject()),houseId,robotId));
 }
}
