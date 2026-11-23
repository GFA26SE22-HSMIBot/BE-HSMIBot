package com.hsmibot.mapping.controller;

import com.hsmibot.common.api.ApiError;
import com.hsmibot.common.api.ApiResponse;
import com.hsmibot.mapping.dto.MappingDtos.*;
import com.hsmibot.mapping.service.MapActivationService;
import com.hsmibot.mapping.service.MappingService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import java.util.List;

@RestController
@RequestMapping(value="/api/houses/{houseId}/maps",produces="application/json")
@Tag(name="Mapping")
@SecurityRequirement(name="bearerAuth")
@ApiResponses({
 @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="401",description="JWT thiếu hoặc hết hạn",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value=HouseMapsController.UNAUTHORIZED))),
 @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="404",description="HOUSE_NOT_FOUND",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"HOUSE_NOT_FOUND\",\"message\":\"Không tìm thấy nhà.\",\"fieldErrors\":{}}")))
})
public class HouseMapsController {
 static final String UNAUTHORIZED="{\"code\":\"UNAUTHORIZED\",\"message\":\"Vui lòng đăng nhập lại.\",\"fieldErrors\":{}}";
 private static final String DENIED="{\"code\":\"HOUSE_ACCESS_DENIED\",\"message\":\"Bạn không có quyền truy cập nhà này.\",\"fieldErrors\":{}}";
 private static final String OWNER="{\"code\":\"HOUSE_OWNER_REQUIRED\",\"message\":\"Chỉ chủ sở hữu được thực hiện thao tác này.\",\"fieldErrors\":{}}";
 private static final String UNAVAILABLE="{\"code\":\"ROBOT_OPERATION_UNAVAILABLE\",\"message\":\"Kênh MQTT tới Robot của House chưa sẵn sàng.\",\"fieldErrors\":{}}";
 private static final String MAP="{\"mapId\":102,\"houseId\":10,\"mapName\":\"Tầng 2\",\"robotMapKey\":\"home_20261110\",\"frameId\":\"map\",\"status\":\"READY\",\"resolution\":0.05,\"originX\":-10.0,\"originY\":-10.0,\"originYaw\":0,\"width\":384,\"height\":384,\"imageUrl\":\"/api/maps/102/image\",\"imageSha256\":\"9f2c4e0a1b3d5f7092a4c6e8b0d2f4a6c8e0a2b4d6f8091a3c5e7f9b1d3f5a7c\",\"active\":true,\"previousActive\":false,\"zoneCount\":2,\"endpointCount\":4,\"groupCount\":1}";
 private static final String PENDING="{\"data\":{\"activeMapId\":101,\"previousActiveMapId\":null,\"pending\":{\"mapId\":102,\"requestId\":\"3f0c2a8e-6b1d-4c1e-9a55-0d7f1d7f6a01\",\"status\":\"PENDING\",\"code\":null,\"sentAt\":\"2026-11-10T12:00:00Z\"},\"robotActiveMap\":\"map_apartment_20261104\",\"robotActiveMapSha256\":\"5d41402abc4b2a76b9719d911017c592ae2bd2a4e4b1f2f8c6d7e8f9a0b1c2d3\",\"consistent\":true}}";
 private static final String DIRECT="{\"data\":{\"activeMapId\":102,\"previousActiveMapId\":101,\"pending\":null,\"robotActiveMap\":null,\"robotActiveMapSha256\":null,\"consistent\":false}}";
 private static final String CONFLICT_CODES="ROBOT_BUSY (Mission QUEUED/đang chạy/RECONCILING, kể cả Direct Goal), TELEOP_ACTIVE, ROBOT_MODE_MAPPING (MAPPING hoặc SWITCHING), MAP_NOT_READY, MAP_HASH_UNKNOWN, MAP_ALREADY_ACTIVE (trừ khi telemetry live báo Robot đang dùng map/hash khác — khi đó cho phép gửi lại APPLY_MAP), ACTIVATION_PENDING";
 private final MappingService mapping;
 private final MapActivationService activation;
 public HouseMapsController(MappingService mapping,MapActivationService activation){this.mapping=mapping;this.activation=activation;}
 private static Long id(Jwt jwt){return Long.valueOf(jwt.getSubject());}
 private static ResponseEntity<ApiResponse<ActivationView>> accepted(MapActivationService.Result r){
  return ResponseEntity.status(r.requestId()==null?HttpStatus.OK:HttpStatus.ACCEPTED).body(ApiResponse.of(r.view()));
 }

 @Operation(operationId="listHouseMaps",summary="Danh sách Map của House")
 @ApiResponses({
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="200",description="Mọi Map của House theo mapId tăng dần; active/previousActive và số Zone/Endpoint/Group",content=@Content(mediaType="application/json",schema=@Schema(implementation=HouseMapListResponse.class),examples=@ExampleObject(value="{\"data\":["+MAP+"]}"))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="403",description="Không phải thành viên ACTIVE của House",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value=DENIED)))
 })
 @GetMapping
 public ApiResponse<List<HouseMapView>> list(@Parameter(hidden=true) @AuthenticationPrincipal Jwt jwt,
   @Parameter(description="ID House; thành viên ACTIVE",required=true,example="10") @PathVariable Long houseId){
  return ApiResponse.of(mapping.list(id(jwt),houseId));
 }

 @Operation(operationId="getActiveHouseMap",summary="Xem Map đang dùng của House")
 @ApiResponses({
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="200",description="Active Map",content=@Content(mediaType="application/json",schema=@Schema(implementation=HouseMapResponse.class),examples=@ExampleObject(value="{\"data\":"+MAP+"}"))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="403",description="Không phải thành viên ACTIVE của House",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value=DENIED))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="404",description="HOUSE_NOT_FOUND hoặc ACTIVE_MAP_NOT_SET",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"ACTIVE_MAP_NOT_SET\",\"message\":\"House chưa có Map đang dùng.\",\"fieldErrors\":{}}")))
 })
 @GetMapping("/active")
 public ApiResponse<HouseMapView> active(@Parameter(hidden=true) @AuthenticationPrincipal Jwt jwt,
   @Parameter(description="ID House; thành viên ACTIVE",required=true,example="10") @PathVariable Long houseId){
  return ApiResponse.of(mapping.active(id(jwt),houseId));
 }

 @Operation(operationId="getHouseMapActivation",summary="Xem trạng thái kích hoạt Map")
 @ApiResponses({
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="200",description="pending là yêu cầu gần nhất (chỉ trong bộ nhớ, null sau khi Backend khởi động lại); robotActiveMap* lấy từ telemetry mode còn mới",content=@Content(mediaType="application/json",schema=@Schema(implementation=ActivationResponse.class),examples=@ExampleObject(value=PENDING))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="403",description="Không phải thành viên ACTIVE của House",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value=DENIED)))
 })
 @GetMapping("/activation")
 public ApiResponse<ActivationView> activation(@Parameter(hidden=true) @AuthenticationPrincipal Jwt jwt,
   @Parameter(description="ID House; thành viên ACTIVE",required=true,example="10") @PathVariable Long houseId){
  return ApiResponse.of(activation.view(id(jwt),houseId));
 }

 @Operation(operationId="activateHouseMap",summary="Kích hoạt Map cho Robot của House")
 @ApiResponses({
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="200",description="House chưa có Robot: Map trở thành Map đang dùng ngay, không gửi lệnh",content=@Content(mediaType="application/json",schema=@Schema(implementation=ActivationResponse.class),examples=@ExampleObject(value=DIRECT))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="202",description="OPERATION APPLY_MAP {name, imageSha256} đã gửi; Map đang dùng chỉ đổi khi telemetry mode xác nhận MAP_APPLIED cùng requestId, tên và SHA-256 trong 300 giây",content=@Content(mediaType="application/json",schema=@Schema(implementation=ActivationResponse.class),examples=@ExampleObject(value=PENDING))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="400",description="INVALID_REQUEST",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"INVALID_REQUEST\",\"message\":\"ID phải là số dương.\",\"fieldErrors\":{}}"))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="403",description="Chỉ OWNER ACTIVE của House",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value=OWNER))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="404",description="HOUSE_NOT_FOUND hoặc MAP_NOT_FOUND (Map không thuộc House)",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"MAP_NOT_FOUND\",\"message\":\"Map không thuộc House.\",\"fieldErrors\":{}}"))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="409",description=CONFLICT_CODES,content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples={
   @ExampleObject(name="ROBOT_BUSY",value="{\"code\":\"ROBOT_BUSY\",\"message\":\"Robot của House đang có Mission chờ, đang chạy hoặc chưa rõ kết quả.\",\"fieldErrors\":{}}"),
   @ExampleObject(name="ACTIVATION_PENDING",value="{\"code\":\"ACTIVATION_PENDING\",\"message\":\"House đang chờ Robot xác nhận một lần kích hoạt Map.\",\"fieldErrors\":{}}"),
   @ExampleObject(name="MAP_HASH_UNKNOWN",value="{\"code\":\"MAP_HASH_UNKNOWN\",\"message\":\"Chưa xác định được SHA-256 của file bản đồ; không thể kích hoạt an toàn.\",\"fieldErrors\":{}}")})),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="503",description="ROBOT_OPERATION_UNAVAILABLE",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value=UNAVAILABLE)))
 })
 @PostMapping("/{mapId}/activate")
 public ResponseEntity<ApiResponse<ActivationView>> activate(@Parameter(hidden=true) @AuthenticationPrincipal Jwt jwt,
   @Parameter(description="ID House; chỉ OWNER",required=true,example="10") @PathVariable Long houseId,
   @Parameter(description="ID Map thuộc House",required=true,example="102") @PathVariable Long mapId){
  return accepted(activation.activate(id(jwt),houseId,mapId));
 }

 @Operation(operationId="rollbackHouseMap",summary="Quay lại Map trước đó của House")
 @ApiResponses({
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="200",description="House chưa có Robot: Map trước đó trở thành Map đang dùng ngay",content=@Content(mediaType="application/json",schema=@Schema(implementation=ActivationResponse.class),examples=@ExampleObject(value=DIRECT))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="202",description="Kích hoạt previousActiveMapId qua cùng APPLY_MAP và cùng điều kiện xác nhận",content=@Content(mediaType="application/json",schema=@Schema(implementation=ActivationResponse.class),examples=@ExampleObject(value=PENDING))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="403",description="Chỉ OWNER ACTIVE của House",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value=OWNER))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="409",description="NO_PREVIOUS_MAP hoặc "+CONFLICT_CODES,content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"NO_PREVIOUS_MAP\",\"message\":\"House không có Map trước đó để quay lại.\",\"fieldErrors\":{}}"))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="503",description="ROBOT_OPERATION_UNAVAILABLE",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value=UNAVAILABLE)))
 })
 @PostMapping("/rollback")
 public ResponseEntity<ApiResponse<ActivationView>> rollback(@Parameter(hidden=true) @AuthenticationPrincipal Jwt jwt,
   @Parameter(description="ID House; chỉ OWNER",required=true,example="10") @PathVariable Long houseId){
  return accepted(activation.rollback(id(jwt),houseId));
 }
}
