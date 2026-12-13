package com.hsmibot.mapping.studio;

import com.hsmibot.common.api.ApiError;
import com.hsmibot.common.api.ApiResponse;
import com.hsmibot.mapping.dto.MappingDtos.MapView;
import com.hsmibot.mapping.studio.MappingStudioDtos.*;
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
import jakarta.validation.Valid;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import java.util.List;

@RestController
@RequestMapping(value="/api/houses/{houseId}/robots/{robotId}",produces="application/json")
@Tag(name="Mapping")
@SecurityRequirement(name="bearerAuth")
@ApiResponses({
 @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="401",description="JWT thiếu hoặc hết hạn",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value=MappingStudioController.UNAUTHORIZED))),
 @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="404",description="ROBOT_NOT_FOUND",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"ROBOT_NOT_FOUND\",\"message\":\"Robot không thuộc House.\",\"fieldErrors\":{}}")))
})
public class MappingStudioController {
 static final String UNAUTHORIZED="{\"code\":\"UNAUTHORIZED\",\"message\":\"Vui lòng đăng nhập lại.\",\"fieldErrors\":{}}";
 private static final String OWNER="{\"code\":\"HOUSE_OWNER_REQUIRED\",\"message\":\"Chỉ chủ sở hữu được thực hiện thao tác này.\",\"fieldErrors\":{}}";
 private static final String DENIED="{\"code\":\"HOUSE_ACCESS_DENIED\",\"message\":\"Bạn không có quyền truy cập nhà này.\",\"fieldErrors\":{}}";
 private static final String UNAVAILABLE="{\"code\":\"ROBOT_OPERATION_UNAVAILABLE\",\"message\":\"Kênh MQTT tới Robot chưa sẵn sàng.\",\"fieldErrors\":{}}";
 private static final String BUSY="{\"code\":\"ROBOT_BUSY\",\"message\":\"Robot đang có Mission chờ hoặc đang chạy.\",\"fieldErrors\":{}}";
 private static final String MODE_MAPPING="{\"code\":\"ROBOT_MODE_MAPPING\",\"message\":\"Robot đang ở chế độ Mapping hoặc đang chuyển chế độ.\",\"fieldErrors\":{}}";
 private static final String MODE_NAVIGATION="{\"code\":\"ROBOT_MODE_NAVIGATION\",\"message\":\"Robot đang ở chế độ Navigation.\",\"fieldErrors\":{}}";
 private static final String NAME="{\"code\":\"MAP_NAME_INVALID\",\"message\":\"Tên map cần khớp ^[a-z][a-z0-9_]{2,47}$.\",\"fieldErrors\":{}}";
 private static final String START_SENT="{\"data\":{\"requestId\":\"3f0c2a8e-6b1d-4c1e-9a55-0d7f1d7f6a01\",\"operation\":\"START_MAPPING\",\"status\":\"SENT\",\"code\":null,\"sentAt\":\"2026-11-10T12:00:00Z\",\"observedAt\":null}}";
 private static final String STOP_SENT="{\"data\":{\"requestId\":\"3f0c2a8e-6b1d-4c1e-9a55-0d7f1d7f6a01\",\"operation\":\"STOP_MAPPING\",\"status\":\"SENT\",\"code\":null,\"sentAt\":\"2026-11-10T12:00:00Z\",\"observedAt\":null}}";
 private static final String SAVE_SENT="{\"data\":{\"requestId\":\"3f0c2a8e-6b1d-4c1e-9a55-0d7f1d7f6a01\",\"operation\":\"SAVE_MAP\",\"status\":\"SENT\",\"code\":null,\"sentAt\":\"2026-11-10T12:00:00Z\",\"observedAt\":null}}";
 private static final String APPLY_SENT="{\"data\":{\"requestId\":\"3f0c2a8e-6b1d-4c1e-9a55-0d7f1d7f6a01\",\"operation\":\"APPLY_MAP\",\"status\":\"SENT\",\"code\":null,\"sentAt\":\"2026-11-10T12:00:00Z\",\"observedAt\":null}}";
 private static final String ROLLBACK_SENT="{\"data\":{\"requestId\":\"3f0c2a8e-6b1d-4c1e-9a55-0d7f1d7f6a01\",\"operation\":\"ROLLBACK_MAP\",\"status\":\"SENT\",\"code\":null,\"sentAt\":\"2026-11-10T12:00:00Z\",\"observedAt\":null}}";
 private final MappingStudioService service;
 public MappingStudioController(MappingStudioService service){this.service=service;}
 private static Long id(Jwt jwt){return Long.valueOf(jwt.getSubject());}

 @Operation(operationId="getRobotMappingStatus",summary="Xem trạng thái Mapping Studio của Robot")
 @ApiResponses({
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="200",description="mode lấy từ telemetry (null với Robot cũ); preview/houseMap null khi chưa có",content=@Content(mediaType="application/json",schema=@Schema(implementation=StatusResponse.class),examples=@ExampleObject(value="{\"data\":{\"robotId\":3,\"mode\":{\"mode\":\"MAPPING\",\"state\":\"ACTIVE\",\"activeMap\":\"map_apartment_20261104\",\"activeMapSha256\":null,\"previousMap\":null,\"maps\":[\"map_apartment_20261104\"],\"lastRequestId\":\"3f0c2a8e-6b1d-4c1e-9a55-0d7f1d7f6a01\",\"lastResult\":\"MODE_ACTIVE\",\"ageMs\":800,\"live\":true},\"preview\":{\"sequence\":42,\"resolution\":0.05,\"originX\":-10.0,\"originY\":-10.0,\"width\":384,\"height\":384,\"receivedAt\":\"2026-11-10T12:00:01Z\",\"ageMs\":1200},\"houseMap\":{\"mapId\":101,\"robotMapKey\":\"map_apartment_20261104\",\"status\":\"READY\",\"imageSha256\":null},\"mapMismatch\":false}}"))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="403",description="Không phải thành viên ACTIVE của House",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value=DENIED)))
 })
 @GetMapping("/mapping/status")
 public ApiResponse<StatusView> status(@Parameter(hidden=true) @AuthenticationPrincipal Jwt jwt,
   @Parameter(description="ID House; thành viên ACTIVE",required=true,example="10") @PathVariable Long houseId,
   @Parameter(description="ID Robot thuộc House",required=true,example="3") @PathVariable Long robotId){
  return ApiResponse.of(service.status(id(jwt),houseId,robotId));
 }

 @Operation(operationId="startRobotMapping",summary="Chuyển Robot sang chế độ Mapping (tay hoặc tự động)")
 @ApiResponses({
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="202",description="OPERATION START_MAPPING đã gửi; kết quả qua GET .../localization/requests/{requestId}, robot.operation.ack và telemetry mode",content=@Content(mediaType="application/json",schema=@Schema(implementation=LocalizationRequestResponse.class),examples=@ExampleObject(value=START_SENT))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="400",description="DRIVE_MODE_INVALID",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"DRIVE_MODE_INVALID\",\"message\":\"driveMode chỉ nhận AUTO hoặc MANUAL.\",\"fieldErrors\":{}}"))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="403",description="Chỉ OWNER ACTIVE của House",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value=OWNER))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="409",description="ROBOT_BUSY (Mission QUEUED/đang chạy), TELEOP_ACTIVE hoặc ROBOT_MODE_MAPPING (telemetry đang MAPPING/SWITCHING)",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples={@ExampleObject(name="ROBOT_BUSY",value=BUSY),@ExampleObject(name="ROBOT_MODE_MAPPING",value=MODE_MAPPING)})),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="503",description="ROBOT_OPERATION_UNAVAILABLE",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value=UNAVAILABLE)))
 })
 @PostMapping("/mapping/start") @ResponseStatus(HttpStatus.ACCEPTED)
 public ApiResponse<LocalizationRequestView> start(@Parameter(hidden=true) @AuthenticationPrincipal Jwt jwt,
   @Parameter(description="ID House; chỉ OWNER",required=true,example="10") @PathVariable Long houseId,
   @Parameter(description="ID Robot thuộc House",required=true,example="3") @PathVariable Long robotId,
   @io.swagger.v3.oas.annotations.parameters.RequestBody(required=false,description="Tuỳ chọn; thiếu hoặc {} = MANUAL",
     content=@Content(schema=@Schema(implementation=StartMappingRequest.class),
       examples=@ExampleObject(value="{\"driveMode\":\"AUTO\"}")))
   @org.springframework.web.bind.annotation.RequestBody(required=false) StartMappingRequest body){
  return ApiResponse.of(service.start(id(jwt),houseId,robotId,body));
 }

 @Operation(operationId="stopRobotMapping",summary="Dừng Mapping và quay lại Navigation")
 @ApiResponses({
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="202",description="OPERATION STOP_MAPPING đã gửi; map chưa lưu bị bỏ",content=@Content(mediaType="application/json",schema=@Schema(implementation=LocalizationRequestResponse.class),examples=@ExampleObject(value=STOP_SENT))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="403",description="Chỉ OWNER ACTIVE của House",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value=OWNER))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="409",description="ROBOT_BUSY, TELEOP_ACTIVE, ROBOT_MODE_NAVIGATION (telemetry còn mới báo NAVIGATION) hoặc ROBOT_MODE_MAPPING (đang chuyển chế độ)",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value=MODE_NAVIGATION))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="503",description="ROBOT_OPERATION_UNAVAILABLE",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value=UNAVAILABLE)))
 })
 @PostMapping("/mapping/stop") @ResponseStatus(HttpStatus.ACCEPTED)
 public ApiResponse<LocalizationRequestView> stop(@Parameter(hidden=true) @AuthenticationPrincipal Jwt jwt,
   @Parameter(description="ID House; chỉ OWNER",required=true,example="10") @PathVariable Long houseId,
   @Parameter(description="ID Robot thuộc House",required=true,example="3") @PathVariable Long robotId){
  return ApiResponse.of(service.stop(id(jwt),houseId,robotId));
 }

 @Operation(operationId="saveRobotMap",summary="Lưu map đang quét trên Robot")
 @ApiResponses({
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="202",description="OPERATION SAVE_MAP {name} đã gửi; MAP_SAVED/MAP_EXISTS báo qua telemetry mode; Gateway tải bundle lên saved-maps",content=@Content(mediaType="application/json",schema=@Schema(implementation=LocalizationRequestResponse.class),examples=@ExampleObject(value=SAVE_SENT))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="400",description="MAP_NAME_INVALID hoặc VALIDATION_FAILED",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value=NAME))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="403",description="Chỉ OWNER ACTIVE của House",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value=OWNER))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="409",description="ROBOT_MODE_NAVIGATION hoặc ROBOT_MODE_MAPPING (đang chuyển chế độ)",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value=MODE_NAVIGATION))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="503",description="ROBOT_OPERATION_UNAVAILABLE",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value=UNAVAILABLE)))
 })
 @PostMapping("/mapping/save") @ResponseStatus(HttpStatus.ACCEPTED)
 public ApiResponse<LocalizationRequestView> save(@Parameter(hidden=true) @AuthenticationPrincipal Jwt jwt,
   @Parameter(description="ID House; chỉ OWNER",required=true,example="10") @PathVariable Long houseId,
   @Parameter(description="ID Robot thuộc House",required=true,example="3") @PathVariable Long robotId,
   @Valid @RequestBody MapNameRequest body){
  return ApiResponse.of(service.save(id(jwt),houseId,robotId,body));
 }

 @Operation(operationId="getRobotMappingPreview",summary="Tải ảnh xem trước map đang quét")
 @ApiResponses({
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="200",description="PNG grayscale chuyển từ PGM Gateway gửi; Cache-Control no-store; hàng 0 là y lớn nhất",content=@Content(mediaType="image/png",schema=@Schema(type="string",format="binary"))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="403",description="Không phải thành viên ACTIVE của House",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value=DENIED))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="404",description="ROBOT_NOT_FOUND hoặc MAPPING_PREVIEW_NOT_FOUND",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"MAPPING_PREVIEW_NOT_FOUND\",\"message\":\"Chưa có ảnh xem trước Mapping.\",\"fieldErrors\":{}}")))
 })
 @GetMapping(value="/mapping/preview",produces={MediaType.IMAGE_PNG_VALUE,MediaType.APPLICATION_JSON_VALUE})
 public ResponseEntity<byte[]> preview(@Parameter(hidden=true) @AuthenticationPrincipal Jwt jwt,
   @Parameter(description="ID House; thành viên ACTIVE",required=true,example="10") @PathVariable Long houseId,
   @Parameter(description="ID Robot thuộc House",required=true,example="3") @PathVariable Long robotId){
  return ResponseEntity.ok().cacheControl(CacheControl.noStore()).header("X-Content-Type-Options","nosniff").contentType(MediaType.IMAGE_PNG).body(service.preview(id(jwt),houseId,robotId));
 }

 @Operation(operationId="listRobotSavedMaps",summary="Danh sách bundle map đã lưu từ Robot")
 @ApiResponses({
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="200",description="Tối đa 3 bundle mỗi Robot, mới nhất trước; chỉ trong bộ nhớ, mất khi Backend khởi động lại",content=@Content(mediaType="application/json",schema=@Schema(implementation=SavedMapListResponse.class),examples=@ExampleObject(value="{\"data\":[{\"name\":\"home_20261110\",\"width\":384,\"height\":384,\"resolution\":0.05,\"originX\":-10.0,\"originY\":-10.0,\"receivedAt\":\"2026-11-10T12:05:00Z\"}]}"))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="403",description="Không phải thành viên ACTIVE của House",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value=DENIED)))
 })
 @GetMapping("/mapping/saved-maps")
 public ApiResponse<List<SavedMapView>> savedMaps(@Parameter(hidden=true) @AuthenticationPrincipal Jwt jwt,
   @Parameter(description="ID House; thành viên ACTIVE",required=true,example="10") @PathVariable Long houseId,
   @Parameter(description="ID Robot thuộc House",required=true,example="3") @PathVariable Long robotId){
  return ApiResponse.of(service.savedMaps(id(jwt),houseId,robotId));
 }

 @Operation(operationId="registerRobotSavedMap",summary="Đăng ký bundle đã lưu thành Map mới của House")
 @ApiResponses({
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="200",description="Map mới READY, robotMapKey = name, imageSha256 của PGM bundle, không có Zone/Endpoint; không xóa Map nào và không đổi Map đang dùng (kích hoạt riêng)",useReturnTypeSchema=true,content=@Content(mediaType="application/json",examples=@ExampleObject(value="{\"data\":{\"mapId\":102,\"houseId\":10,\"mapName\":\"home_20261110\",\"robotMapKey\":\"home_20261110\",\"frameId\":\"map\",\"status\":\"READY\",\"resolution\":0.05,\"originX\":-10.0,\"originY\":-10.0,\"originYaw\":0,\"width\":384,\"height\":384,\"imageUrl\":\"/api/maps/102/image\",\"imageSha256\":\"9f2c4e0a1b3d5f7092a4c6e8b0d2f4a6c8e0a2b4d6f8091a3c5e7f9b1d3f5a7c\"}}"))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="400",description="MAP_NAME_INVALID hoặc lỗi import (INVALID_MAP_FILE, INVALID_MAP_METADATA)",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value=NAME))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="403",description="Chỉ OWNER ACTIVE của House",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value=OWNER))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="404",description="ROBOT_NOT_FOUND hoặc SAVED_MAP_NOT_FOUND",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"SAVED_MAP_NOT_FOUND\",\"message\":\"Không có bundle đã lưu với tên này.\",\"fieldErrors\":{}}"))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="409",description="MAP_KEY_EXISTS (House đã có Map cùng robotMapKey)",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"MAP_KEY_EXISTS\",\"message\":\"House đã có Map với robotMapKey 'home_20261110'.\",\"fieldErrors\":{}}"))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="503",description="MAP_STORAGE_UNAVAILABLE",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"MAP_STORAGE_UNAVAILABLE\",\"message\":\"Không lưu được file bản đồ.\",\"fieldErrors\":{}}")))
 })
 @PostMapping("/mapping/saved-maps/{name}/register")
 public ApiResponse<MapView> register(@Parameter(hidden=true) @AuthenticationPrincipal Jwt jwt,
   @Parameter(description="ID House; chỉ OWNER",required=true,example="10") @PathVariable Long houseId,
   @Parameter(description="ID Robot thuộc House",required=true,example="3") @PathVariable Long robotId,
   @Parameter(description="Tên bundle đã lưu",required=true,example="home_20261110") @PathVariable String name){
  return ApiResponse.of(service.register(id(jwt),houseId,robotId,name));
 }

 @Operation(operationId="promoteRobotSavedMap",summary="Bí danh cũ của đăng ký bundle (không xóa Map)",deprecated=true)
 @ApiResponses({
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="200",description="Map mới READY, robotMapKey = name, imageSha256 của PGM bundle, không có Zone/Endpoint; không xóa Map nào và không đổi Map đang dùng (kích hoạt riêng)",useReturnTypeSchema=true,content=@Content(mediaType="application/json",examples=@ExampleObject(value="{\"data\":{\"mapId\":102,\"houseId\":10,\"mapName\":\"home_20261110\",\"robotMapKey\":\"home_20261110\",\"frameId\":\"map\",\"status\":\"READY\",\"resolution\":0.05,\"originX\":-10.0,\"originY\":-10.0,\"originYaw\":0,\"width\":384,\"height\":384,\"imageUrl\":\"/api/maps/102/image\",\"imageSha256\":\"9f2c4e0a1b3d5f7092a4c6e8b0d2f4a6c8e0a2b4d6f8091a3c5e7f9b1d3f5a7c\"}}"))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="400",description="MAP_NAME_INVALID hoặc lỗi import (INVALID_MAP_FILE, INVALID_MAP_METADATA)",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value=NAME))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="403",description="Chỉ OWNER ACTIVE của House",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value=OWNER))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="404",description="ROBOT_NOT_FOUND hoặc SAVED_MAP_NOT_FOUND",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"SAVED_MAP_NOT_FOUND\",\"message\":\"Không có bundle đã lưu với tên này.\",\"fieldErrors\":{}}"))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="409",description="MAP_KEY_EXISTS (House đã có Map cùng robotMapKey)",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"MAP_KEY_EXISTS\",\"message\":\"House đã có Map với robotMapKey 'home_20261110'.\",\"fieldErrors\":{}}"))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="503",description="MAP_STORAGE_UNAVAILABLE",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"MAP_STORAGE_UNAVAILABLE\",\"message\":\"Không lưu được file bản đồ.\",\"fieldErrors\":{}}")))
 })
 @PostMapping("/mapping/saved-maps/{name}/promote")
 public ApiResponse<MapView> promote(@Parameter(hidden=true) @AuthenticationPrincipal Jwt jwt,
   @Parameter(description="ID House; chỉ OWNER",required=true,example="10") @PathVariable Long houseId,
   @Parameter(description="ID Robot thuộc House",required=true,example="3") @PathVariable Long robotId,
   @Parameter(description="Tên bundle đã lưu",required=true,example="home_20261110") @PathVariable String name){
  return ApiResponse.of(service.register(id(jwt),houseId,robotId,name));
 }

 @Operation(operationId="applyRobotMap",summary="Kích hoạt Map của House theo tên (đường dẫn cũ)")
 @ApiResponses({
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="202",description="Ủy quyền cho POST /api/houses/{houseId}/maps/{mapId}/activate với Map có robotMapKey = name: OPERATION APPLY_MAP {name, imageSha256}; Map đang dùng đổi khi telemetry xác nhận. START bị cất đi nên phải đặt Initial Pose + xác nhận lại",content=@Content(mediaType="application/json",schema=@Schema(implementation=LocalizationRequestResponse.class),examples=@ExampleObject(value=APPLY_SENT))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="400",description="MAP_NAME_INVALID hoặc VALIDATION_FAILED",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value=NAME))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="403",description="Chỉ OWNER ACTIVE của House",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value=OWNER))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="409",description="MAP_NOT_FOUND (House chưa đăng ký map tên này), ROBOT_BUSY, TELEOP_ACTIVE, ROBOT_MODE_MAPPING, MAP_NOT_READY, MAP_HASH_UNKNOWN, MAP_ALREADY_ACTIVE, ACTIVATION_PENDING",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value=BUSY))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="503",description="ROBOT_OPERATION_UNAVAILABLE",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value=UNAVAILABLE)))
 })
 @PostMapping("/maps/apply") @ResponseStatus(HttpStatus.ACCEPTED)
 public ApiResponse<LocalizationRequestView> apply(@Parameter(hidden=true) @AuthenticationPrincipal Jwt jwt,
   @Parameter(description="ID House; chỉ OWNER",required=true,example="10") @PathVariable Long houseId,
   @Parameter(description="ID Robot thuộc House",required=true,example="3") @PathVariable Long robotId,
   @Valid @RequestBody MapNameRequest body){
  return ApiResponse.of(service.apply(id(jwt),houseId,robotId,body));
 }

 @Operation(operationId="rollbackRobotMap",summary="Quay lại Map trước đó của House (đường dẫn cũ)")
 @ApiResponses({
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="202",description="Ủy quyền cho POST /api/houses/{houseId}/maps/rollback: APPLY_MAP với previousActiveMapId của House (không gửi ROLLBACK_MAP)",content=@Content(mediaType="application/json",schema=@Schema(implementation=LocalizationRequestResponse.class),examples=@ExampleObject(value=ROLLBACK_SENT))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="403",description="Chỉ OWNER ACTIVE của House",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value=OWNER))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="409",description="NO_PREVIOUS_MAP (House không có Map trước đó), ROBOT_BUSY, TELEOP_ACTIVE, ROBOT_MODE_MAPPING, MAP_NOT_READY, MAP_HASH_UNKNOWN, ACTIVATION_PENDING",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value="{\"code\":\"NO_PREVIOUS_MAP\",\"message\":\"House không có Map trước đó để quay lại.\",\"fieldErrors\":{}}"))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="503",description="ROBOT_OPERATION_UNAVAILABLE",content=@Content(mediaType="application/json",schema=@Schema(implementation=ApiError.class),examples=@ExampleObject(value=UNAVAILABLE)))
 })
 @PostMapping("/maps/rollback") @ResponseStatus(HttpStatus.ACCEPTED)
 public ApiResponse<LocalizationRequestView> rollback(@Parameter(hidden=true) @AuthenticationPrincipal Jwt jwt,
   @Parameter(description="ID House; chỉ OWNER",required=true,example="10") @PathVariable Long houseId,
   @Parameter(description="ID Robot thuộc House",required=true,example="3") @PathVariable Long robotId){
  return ApiResponse.of(service.rollback(id(jwt),houseId,robotId));
 }
}
