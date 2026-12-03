package com.hsmibot.mapping.dto;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.util.List;
import com.hsmibot.mapping.entity.EndpointType;
import com.hsmibot.mapping.entity.ZoneType;

public final class MappingDtos {
 private MappingDtos() {}
 @Schema(name="MapNameRequest")
 public record MapWrite(@Schema(description="Tên hiển thị Map",example="Lớp học") @NotBlank(message="Tên không được để trống.") @Size(max=255,message="Không vượt quá 255 phần tử/ký tự.") String mapName) {
   public MapWrite {mapName=mapName==null?null:mapName.strip();}
 }
 @Schema(name="MapPoint")
 public record Point(@Schema(description="Mét trong frame Map") @NotNull(message="Không được để trống.") @Digits(integer=20,fraction=18,message="Số vượt quá precision 20/18.") BigDecimal x,
   @Schema(description="Mét trong frame Map") @NotNull(message="Không được để trống.") @Digits(integer=20,fraction=18,message="Số vượt quá precision 20/18.") BigDecimal y) {}
 @Schema(name="MapView")
 public record MapView(@Schema(description="ID database") Long mapId,@Schema(description="ID nhà") Long houseId,
   @Schema(description="Tên hiển thị") String mapName,@Schema(description="map_id trong YAML robot") String robotMapKey,
   @Schema(description="Frame cố định map trong phiên bản đầu") String frameId,
   @Schema(description="READY hoặc INACTIVE",allowableValues={"READY","INACTIVE"}) String status,
   @Schema(description="Mét/pixel") BigDecimal resolution,@Schema(description="Gốc X mét") BigDecimal originX,
   @Schema(description="Gốc Y mét") BigDecimal originY,@Schema(description="Góc gốc radian") BigDecimal originYaw,
   @Schema(description="Chiều rộng pixel") Integer width,@Schema(description="Chiều cao pixel") Integer height,
   @Schema(description="Đường dẫn API cần Bearer, không phải URL public") String imageUrl,
   @Schema(description="SHA-256 (hex thường) của PGM đã lưu; Robot kiểm tra khi APPLY_MAP. null khi chưa đọc được file của Map cũ",example="9f2c4e0a1b3d5f7092a4c6e8b0d2f4a6c8e0a2b4d6f8091a3c5e7f9b1d3f5a7c",nullable=true) String imageSha256) {}
 @Schema(name="HouseMapView",description="Một Map của House kèm trạng thái đang dùng và số lượng dữ liệu cấu hình")
 public record HouseMapView(@Schema(example="101") Long mapId,@Schema(example="10") Long houseId,
   @Schema(example="Tầng 1") String mapName,@Schema(description="Tên map (YAML stem) trên Robot, duy nhất trong House",example="home_20261110") String robotMapKey,
   @Schema(example="map") String frameId,@Schema(allowableValues={"READY","INACTIVE"},example="READY") String status,
   @Schema(example="0.05") BigDecimal resolution,@Schema(example="-10.0") BigDecimal originX,@Schema(example="-10.0") BigDecimal originY,
   @Schema(example="0") BigDecimal originYaw,@Schema(example="384") Integer width,@Schema(example="384") Integer height,
   @Schema(example="/api/maps/101/image") String imageUrl,
   @Schema(description="SHA-256 PGM; null khi chưa biết",nullable=true) String imageSha256,
   @Schema(description="Là Map đang dùng (Active Map) của House",example="true") boolean active,
   @Schema(description="Là Map trước đó (đích rollback)",example="false") boolean previousActive,
   @Schema(example="3") long zoneCount,@Schema(example="5") long endpointCount,@Schema(example="1") long groupCount) {}
 @Schema(name="HouseMapListResponse",description="Envelope danh sách Map của House")
 public record HouseMapListResponse(List<HouseMapView> data) {}
 @Schema(name="HouseMapResponse",description="Envelope một Map của House")
 public record HouseMapResponse(HouseMapView data) {}
 @Schema(name="MapActivationPending",description="Yêu cầu kích hoạt gần nhất (chỉ trong bộ nhớ; mất khi Backend khởi động lại)")
 public record ActivationPending(@Schema(description="Map đích",example="102") Long mapId,
   @Schema(description="requestId OPERATION APPLY_MAP",example="3f0c2a8e-6b1d-4c1e-9a55-0d7f1d7f6a01") String requestId,
   @Schema(description="PENDING: chờ telemetry xác nhận; CONFIRMED: đã đổi Map đang dùng; FAILED: Robot từ chối/thất bại; EXPIRED: không xác nhận trong 300 giây",
     allowableValues={"PENDING","CONFIRMED","FAILED","EXPIRED"},example="PENDING") String status,
   @Schema(description="Mã từ OPERATION_ACK hoặc lastResult telemetry; null khi chưa có",example="MAP_APPLY_REQUESTED",nullable=true) String code,
   @Schema(description="UTC") java.time.Instant sentAt) {}
 @Schema(name="MapActivationView",description="Map đang dùng của House, yêu cầu kích hoạt gần nhất và map Robot đang báo")
 public record ActivationView(@Schema(example="101",nullable=true) Long activeMapId,@Schema(example="100",nullable=true) Long previousActiveMapId,
   @Schema(nullable=true) ActivationPending pending,
   @Schema(description="mode.activeMap của telemetry còn mới; null khi không có",example="home_20261110",nullable=true) String robotActiveMap,
   @Schema(description="mode.activeMapSha256 của telemetry còn mới; null khi không có",nullable=true) String robotActiveMapSha256,
   @Schema(description="true khi Robot báo đúng robotMapKey (và SHA-256 nếu cả hai đều biết) của Map đang dùng; false khi khác hoặc không có telemetry mode còn mới",example="true") boolean consistent) {}
 @Schema(name="MapActivationResponse",description="Envelope trạng thái kích hoạt Map")
 public record ActivationResponse(ActivationView data) {}
 public enum MapLifecycleStatus { READY, INACTIVE }
 @Schema(name="MapStatusRequest",description="Chuyển Map sang trạng thái INACTIVE; không tự xóa dữ liệu lịch sử")
 public record MapStatusWrite(
   @NotNull @Schema(description="Trạng thái đích; hiện hỗ trợ INACTIVE",example="INACTIVE",allowableValues={"INACTIVE"}) MapLifecycleStatus status,
   @Schema(description="Tự động vô hiệu hóa các Zone ACTIVE cùng Map",example="true",defaultValue="true") Boolean deactivateZones,
   @Schema(description="Xác nhận vô hiệu hóa Map đang dùng của House có Robot (nếu không: 409 MAP_ROBOT_ASSIGNED). Map đang dùng không bị đổi; Robot không điều hướng được (ROBOT_MAP_UNAVAILABLE) tới khi kích hoạt Map khác",example="false",defaultValue="false") Boolean detachInactiveRobots) {}
 @Schema(name="MapDependencyReference")
 public record DependencyReference(@Schema(example="ROBOT") String type,@Schema(example="21") Long id,@Schema(example="Patrol-01") String name,@Schema(example="ONLINE") String status) {}
 @Schema(name="MapDependencies")
 public record MapDependencies(@Schema(example="101") Long mapId,@Schema(description="Tổng số Zone, kể cả Zone INACTIVE",example="3") long zoneCount,
   @Schema(description="Zone ACTIVE có thể ảnh hưởng tới thao tác deactive",example="3") long activeZoneCount,
   @Schema(description="Tổng số Endpoint, kể cả dữ liệu không hoạt động",example="2") long endpointCount,
   @Schema(description="Endpoint ACTIVE",example="2") long activeEndpointCount,
   @Schema(description="Tổng số Group",example="1") long groupCount,
   @Schema(description="Group ACTIVE",example="1") long activeGroupCount,
   @Schema(description="Robot của House khi Map là Map đang dùng; 0 với Map khác",example="1") long robotCount,
   @Schema(description="Mission đang thực thi trên Map: Workflow gắn Map này, hoặc Robot của House khi Map đang dùng",example="0") long activeMissionCount,
   @Schema(description="MissionEvent/history còn tham chiếu gián tiếp tới Map; không được xóa vật lý",example="4") long historyReferenceCount,
   @Schema(description="Các dependency chính để UI hiển thị; quyết định cuối cùng vẫn kiểm tra lại trong transaction") List<DependencyReference> references,
   @Schema(description="Workflow (mọi version) gắn Map này; chặn xóa Map",example="2") long workflowCount) {}
 @Schema(name="ZoneCreateRequest")
 public record ZoneCreate(@Schema(description="Bỏ qua khi tạo qua API. Server cấp ZONE_0001, ZONE_0002, … trong Map và không tái sử dụng số đã xóa. Import YAML vẫn giữ key trong file.",example="ZONE_0001") @Size(max=255,message="Không vượt quá 255 phần tử/ký tự.") String zoneKey,
   @Schema(description="Tên hiển thị") @NotBlank(message="Không được để trống.") @Size(max=255,message="Không vượt quá 255 phần tử/ký tự.") String name,
   @Schema(description="Loại Zone: KEEP_OUT=cấm vào, SPEED=giới hạn tốc độ, FREE_SPEED=không giới hạn tốc độ",allowableValues={"KEEP_OUT","SPEED","FREE_SPEED"},example="KEEP_OUT") @NotNull(message="Loại Zone không được để trống.") ZoneType zoneType,
   @Schema(description="Phải bằng frame Map",example="map") @NotBlank(message="Không được để trống.") @Size(max=255,message="Không vượt quá 255 phần tử/ký tự.") String frameId,
   @Schema(description="Chỉ yêu cầu convex; không bật hành vi robot") @NotNull(message="Không được để trống.") Boolean wallFollowingEnabled,
   @Schema(description="Polygon đơn, không lỗ, 3–256 đỉnh; không chung diện tích với Zone khác") @NotNull(message="Không được để trống.") @Size(min=3,max=256,message="Polygon cần 3–256 đỉnh.") List<@Valid @NotNull(message="Không được để trống.") Point> polygon) {
   public ZoneCreate {zoneKey=trim(zoneKey);name=trim(name);frameId=trim(frameId);}
   public ZoneCreate(String zoneKey,String name,String frameId,Boolean wallFollowingEnabled,List<Point> polygon) {
     this(zoneKey,name,ZoneType.KEEP_OUT,frameId,wallFollowingEnabled,polygon);
   }
 }
 @Schema(name="ZoneUpdateRequest")
 public record ZoneWrite(@Schema(description="Tên hiển thị; key giữ nguyên") @NotBlank(message="Không được để trống.") @Size(max=255,message="Không vượt quá 255 phần tử/ký tự.") String name,
   @Schema(description="Loại Zone; null khi PUT cũ nghĩa là giữ nguyên",allowableValues={"KEEP_OUT","SPEED","FREE_SPEED"},example="SPEED") ZoneType zoneType,
   @Schema(description="Frame Map",example="map") @NotBlank(message="Không được để trống.") @Size(max=255,message="Không vượt quá 255 phần tử/ký tự.") String frameId,
   @Schema(description="Bắt buộc convex khi true") @NotNull(message="Không được để trống.") Boolean wallFollowingEnabled,
   @Schema(description="Polygon không chung diện tích") @NotNull(message="Không được để trống.") @Size(min=3,max=256,message="Polygon cần 3–256 đỉnh.") List<@Valid @NotNull(message="Không được để trống.") Point> polygon) {
   public ZoneWrite {name=trim(name);frameId=trim(frameId);}
   public ZoneWrite(String name,String frameId,Boolean wallFollowingEnabled,List<Point> polygon) {
     this(name,null,frameId,wallFollowingEnabled,polygon);
   }
 }
 @Schema(name="ZoneView")
 public record ZoneView(@Schema(description="ID database") Long zoneId,@Schema(description="Key robot") String zoneKey,
   @Schema(description="Tên hiển thị") String name,@Schema(description="Loại Zone") ZoneType zoneType,@Schema(description="Frame") String frameId,
   @Schema(description="Yêu cầu convex") boolean wallFollowingEnabled,@Schema(description="Các đỉnh") List<Point> polygon) {}
 @Schema(name="EndpointCreateRequest")
 public record EndpointCreate(@Schema(description="Bỏ qua khi tạo qua API. Server cấp EP_0001, EP_0002, … trong Map và không tái sử dụng số đã xóa. Import YAML vẫn giữ key trong file.",example="EP_0001") @Size(max=255,message="Không vượt quá 255 phần tử/ký tự.") String endpointKey,
   @Schema(description="Tên hiển thị") @NotBlank(message="Không được để trống.") @Size(max=255,message="Không vượt quá 255 phần tử/ký tự.") String name,
   @Schema(description="Loại Endpoint: WAYPOINT=điểm đường, CHARGER=điểm sạc, PARK=điểm đỗ/chờ, EXIT=lối thoát khẩn cấp",allowableValues={"WAYPOINT","CHARGER","PARK","EXIT"},example="WAYPOINT") @NotNull(message="Loại Endpoint không được để trống.") EndpointType endpointType,
   @Schema(description="Frame Map",example="map") @NotBlank(message="Không được để trống.") @Size(max=255,message="Không vượt quá 255 phần tử/ký tự.") String frameId,
   @Schema(description="Mét") @NotNull(message="Không được để trống.") @Digits(integer=20,fraction=18,message="Số vượt quá precision 20/18.") BigDecimal x,
   @Schema(description="Mét") @NotNull(message="Không được để trống.") @Digits(integer=20,fraction=18,message="Số vượt quá precision 20/18.") BigDecimal y,
   @Schema(description="Radian, không suy luận loại điểm từ key") @NotNull(message="Không được để trống.") @Digits(integer=20,fraction=18,message="Số vượt quá precision 20/18.") BigDecimal yaw) {
   public EndpointCreate {endpointKey=trim(endpointKey);name=trim(name);frameId=trim(frameId);}
   public EndpointCreate(String endpointKey,String name,String frameId,BigDecimal x,BigDecimal y,BigDecimal yaw) {
     this(endpointKey,name,EndpointType.WAYPOINT,frameId,x,y,yaw);
   }
 }
 @Schema(name="EndpointUpdateRequest")
 public record EndpointWrite(@Schema(description="Tên hiển thị; key không đổi") @NotBlank(message="Không được để trống.") @Size(max=255,message="Không vượt quá 255 phần tử/ký tự.") String name,
   @Schema(description="Loại Endpoint; null khi PUT cũ nghĩa là giữ nguyên",allowableValues={"WAYPOINT","CHARGER","PARK","EXIT"},example="CHARGER") EndpointType endpointType,
   @Schema(description="Frame Map",example="map") @NotBlank(message="Không được để trống.") @Size(max=255,message="Không vượt quá 255 phần tử/ký tự.") String frameId,
   @Schema(description="Mét") @NotNull(message="Không được để trống.") @Digits(integer=20,fraction=18,message="Số vượt quá precision 20/18.") BigDecimal x,
   @Schema(description="Mét") @NotNull(message="Không được để trống.") @Digits(integer=20,fraction=18,message="Số vượt quá precision 20/18.") BigDecimal y,
   @Schema(description="Radian") @NotNull(message="Không được để trống.") @Digits(integer=20,fraction=18,message="Số vượt quá precision 20/18.") BigDecimal yaw) {
   public EndpointWrite {name=trim(name);frameId=trim(frameId);}
   public EndpointWrite(String name,String frameId,BigDecimal x,BigDecimal y,BigDecimal yaw) {
     this(name,null,frameId,x,y,yaw);
   }
 }
 @Schema(name="EndpointView")
 public record EndpointView(@Schema(description="ID database") Long endpointId,@Schema(description="Key robot") String endpointKey,
   @Schema(description="Tên hiển thị") String name,@Schema(description="Loại Endpoint") EndpointType endpointType,@Schema(description="Frame") String frameId,
   @Schema(description="Mét") BigDecimal x,@Schema(description="Mét") BigDecimal y,@Schema(description="Radian") BigDecimal yaw,
   @Schema(description="Zone mà PATROL_ZONE tuần tra Endpoint này; null khi không thuộc Zone nào",example="12",nullable=true) Long zoneId,
   @Schema(description="Thứ tự tuần tra trong Zone, từ 1; null khi không thuộc Zone nào",example="1",nullable=true) Integer zoneSequenceNo,
   @Schema(description="true khi điểm nằm trong Zone KEEP_OUT ACTIVE — không dùng cho MOVE_TO_POINT/DOCK/PATROL",example="false") boolean navigationBlocked,
   @Schema(description="Lý do chặn điều hướng; null khi khả dụng",allowableValues={"INSIDE_KEEP_OUT"},nullable=true,example="INSIDE_KEEP_OUT") String navigationBlockReason) {}
 @Schema(name="ZoneEndpointsRequest")
 public record ZoneEndpoints(@Schema(description="ID Endpoint cùng Map theo thứ tự tuần tra (đầu → cuối); thay toàn bộ danh sách cũ, không trùng, rỗng = bỏ hết. Mỗi Endpoint thuộc tối đa một Zone; PATROL_ZONE nhận tối đa 16",example="[201,203,202]")
   @NotNull(message="Không được để trống.") @Size(max=16,message="Không vượt quá 16 phần tử/ký tự.")
   List<@NotNull(message="Không được để trống.") @Positive(message="ID phải là số dương.") Long> endpointIds) {}
 @Schema(name="EndpointGroupRequest")
 public record GroupWrite(@Schema(description="Tên nhóm") @NotBlank(message="Không được để trống.") @Size(max=255,message="Không vượt quá 255 phần tử/ký tự.") String name,
   @Schema(description="Mô tả tùy chọn; null xóa khi PUT") @Size(max=2000,message="Không vượt quá 2000 phần tử/ký tự.") String description) {
   public GroupWrite {name=trim(name);}
 }
 @Schema(name="GroupMembersRequest")
 public record GroupMembers(@Schema(description="ID Endpoint cùng Map theo thứ tự; không trùng, cho phép rỗng") @NotNull(message="Không được để trống.") @Size(max=1000,message="Không vượt quá 1000 phần tử/ký tự.")
   List<@NotNull(message="Không được để trống.") @Positive(message="ID phải là số dương.") Long> endpointIds) {}
 @Schema(name="EndpointGroupView")
 public record GroupView(@Schema(description="ID nhóm") Long groupId,@Schema(description="Tên") String name,
   @Schema(description="Mô tả") String description,@Schema(description="ID điểm theo thứ tự") List<Long> endpointIds) {}
 @Schema(name="MappingDeleteResult")
 public record Deleted(@Schema(description="ID đã xóa") Long id) {}

 @Schema(name="SaveBlueprintRequest")
 public record SaveBlueprintRequest(
   @Schema(description="Nội dung JSON bản vẽ 2D chuẩn 1:1 theo map SLAM",requiredMode=Schema.RequiredMode.REQUIRED)
   @jakarta.validation.constraints.NotBlank(message="Nội dung bản vẽ không được để trống.")
   @jakarta.validation.constraints.Size(max=2000000,message="Nội dung bản vẽ vượt quá giới hạn 2 MB.")
   String blueprintJson,
   @Schema(description="Trạng thái lưu: APPLIED (áp dụng ngay) hoặc DRAFT (lưu nháp); mặc định APPLIED",allowableValues={"APPLIED","DRAFT"},example="APPLIED")
   String status,
   @Schema(description="Tiêu đề hoặc ghi chú phiên bản (tùy chọn, tối đa 120 ký tự)",example="Mặt bằng tầng 1 hoàn chỉnh")
   @jakarta.validation.constraints.Size(max=120,message="Tiêu đề phiên bản tối đa 120 ký tự.")
   String title
 ) {
  public SaveBlueprintRequest{status=trim(status);title=trim(title);}
 }

 @Schema(name="BlueprintView")
 public record BlueprintView(
   @Schema(description="ID bản đồ SLAM",example="102") Long mapId,
   @Schema(description="ID House sở hữu bản đồ",example="10") Long houseId,
   @Schema(description="JSON bản vẽ 2D đang áp dụng (null nếu chưa áp dụng)") String blueprintJson,
   @Schema(description="JSON bản vẽ 2D mới nhất trong trình chỉnh sửa (kể cả nháp)") String draftBlueprintJson,
   @Schema(description="Trạng thái bản mới nhất: APPLIED hoặc DRAFT",example="APPLIED") String draftStatus,
   @Schema(description="ID phiên bản đang áp dụng",example="15") Long appliedVersionId,
   @Schema(description="ID phiên bản mới nhất",example="16") Long latestVersionId,
   @Schema(description="Thời điểm cập nhật gần nhất (UTC)") java.time.Instant updatedAt
 ) {}

 @Schema(name="BlueprintVersionView")
 public record BlueprintVersionView(
   @Schema(description="ID phiên bản bản vẽ",example="16") Long versionId,
   @Schema(description="ID bản đồ SLAM",example="102") Long mapId,
   @Schema(description="Số thứ tự phiên bản tăng dần theo từng bản đồ",example="3") int versionNo,
   @Schema(description="Trạng thái phiên bản: APPLIED hoặc DRAFT",example="APPLIED") String status,
   @Schema(description="Tiêu đề hoặc ghi chú phiên bản") String title,
   @Schema(description="JSON bản vẽ 2D của phiên bản này") String blueprintJson,
   @Schema(description="ID tài khoản đã lưu") Long createdByAccountId,
   @Schema(description="Thời điểm lưu (UTC)") java.time.Instant createdAt,
   @Schema(description="Có đang là bản vẽ áp dụng hiện tại không") boolean currentApplied
 ) {}

 private static String trim(String s){return s==null?null:s.strip();}
}
