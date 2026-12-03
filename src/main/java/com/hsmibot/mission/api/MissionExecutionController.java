package com.hsmibot.mission.api;

import com.hsmibot.common.api.*;
import com.hsmibot.common.security.CurrentAccountResolver;
import com.hsmibot.mission.execution.MissionExecutionService;

import io.swagger.v3.oas.annotations.*;
import io.swagger.v3.oas.annotations.media.*;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.*;
import org.springframework.data.web.PageableDefault;
import org.springframework.web.bind.annotation.*;
import java.security.Principal;

@RestController @RequestMapping("/api/missions/{missionId}") @RequiredArgsConstructor
@Tag(name="Workflow & Mission") @SecurityRequirement(name="bearerAuth")
@ApiResponses({
 @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="401",description="JWT thiếu hoặc không hợp lệ",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"UNAUTHORIZED\",\"message\":\"Vui lòng đăng nhập lại.\",\"fieldErrors\":{}}"))),
 @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="403",description="Account/House không hợp lệ, ADMIN_HOUSE_ACCESS_DENIED hoặc HOUSE_POLICY_DENIED",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"HOUSE_POLICY_DENIED\",\"message\":\"Không có quyền xem lịch sử.\",\"fieldErrors\":{}}"))),
 @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="404",description="Không tìm thấy Mission",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"MISSION_NOT_FOUND\",\"message\":\"Không tìm thấy Mission.\",\"fieldErrors\":{}}")))
})
public class MissionExecutionController {
 private final MissionExecutionService execution;
 private final com.hsmibot.mission.route.MissionRouteService routes;
 private final CurrentAccountResolver accounts;
 @Schema(description="Envelope chi tiết thực thi; dữ liệu legacy có thể không có snapshot")
 public record DetailResponse(MissionExecutionService.Detail data) {}
 @Operation(operationId="getMissionExecution",summary="Xem chi tiết thực thi Mission")
 @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="200",description="Snapshot và các Step, input/output JSON dạng chuỗi; không gọi Robot",content=@Content(mediaType="application/json",schema=@Schema(implementation=DetailResponse.class),examples=@ExampleObject(value="{\"data\":{\"missionId\":1,\"status\":\"QUEUED\",\"snapshot\":null,\"context\":\"{}\",\"tasks\":[],\"steps\":[]}}")))
 @GetMapping("/execution") public ApiResponse<MissionExecutionService.Detail> detail(@Parameter(hidden=true) Principal principal,@Parameter(description="ID Mission; cần quyền HISTORY hiện tại trong House",example="1") @PathVariable Long missionId,@Parameter(description="Có trả executionSnapshot trong phản hồi (mặc định true; truyền false để giảm dung lượng JSON khi chỉ đọc danh sách bước).") @RequestParam(defaultValue="true") boolean includeSnapshot){return ApiResponse.of(execution.detail(accounts.resolve(principal,null),missionId,includeSnapshot));}

 @Schema(description="Envelope route plan của Mission")
 public record RouteResponse(com.hsmibot.mission.route.MissionRouteService.RouteView data) {}
 @Operation(operationId="getMissionRoutePlan",summary="Kế hoạch lộ trình, tiến độ và vị trí Robot của Mission")
 @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="200",description="Route plan đóng băng khi bắt đầu, tiến độ theo STEP_RESULT/telemetry, vị trí robot khi đang chạy; plan null khi Mission không có Step điều hướng. Không gọi Robot, không có dữ liệu giả.",content=@Content(mediaType="application/json",schema=@Schema(implementation=RouteResponse.class),examples=@ExampleObject(value="{\"data\":{\"missionId\":1,\"missionStatus\":\"RUNNING\",\"plan\":{\"schemaVersion\":1,\"planVersion\":1,\"snapshotPolicy\":\"FROZEN_AT_MISSION_START\",\"targets\":[{\"seq\":1,\"kind\":\"PATROL_ENDPOINT\",\"endpointKey\":\"EP_0001\",\"x\":1.0,\"y\":1.0,\"yaw\":0.0,\"policyIds\":[\"zone-3\"]}]},\"progress\":{\"currentTargetSeq\":1,\"targets\":[{\"seq\":1,\"status\":\"ACTIVE\",\"source\":\"TELEMETRY_PLAN_GOAL\"}]},\"live\":null,\"observedTrajectory\":{\"sampleIntervalSeconds\":60,\"points\":[]}}}")))
 @GetMapping("/route-plan") public ApiResponse<com.hsmibot.mission.route.MissionRouteService.RouteView> routePlan(@Parameter(hidden=true) Principal principal,@Parameter(description="ID Mission; cần quyền HISTORY hiện tại trong House",example="1") @PathVariable Long missionId){return ApiResponse.of(routes.view(accounts.resolve(principal,null),missionId));}
}
