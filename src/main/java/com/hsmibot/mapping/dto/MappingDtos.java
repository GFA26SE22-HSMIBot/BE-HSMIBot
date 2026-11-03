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
   @Schema(description="Đường dẫn API cần Bearer, không phải URL public") String imageUrl) {}
 public enum MapLifecycleStatus { READY, INACTIVE }
 @Schema(name="MapStatusRequest",description="Chuyển Map sang trạng thái INACTIVE; không tự xóa dữ liệu lịch sử")
 public record MapStatusWrite(
   @NotNull @Schema(description="Trạng thái đích; hiện hỗ trợ INACTIVE",example="INACTIVE",allowableValues={"INACTIVE"}) MapLifecycleStatus status,
   @Schema(description="Tự động vô hiệu hóa các Zone ACTIVE cùng Map",example="true",defaultValue="true") Boolean deactivateZones,
   @Schema(description="Bỏ gán Map khỏi Robot không có Mission hoạt động",example="false",defaultValue="false") Boolean detachInactiveRobots) {}
 @Schema(name="MapDependencyReference")
 public record DependencyReference(@Schema(example="ROBOT") String type,@Schema(example="21") Long id,@Schema(example="Patrol-01") String name,@Schema(example="ONLINE") String status) {}
 @Schema(name="MapDependencies")
 public record MapDependencies(@Schema(example="101") Long mapId,@Schema(description="Tổng số Zone, kể cả Zone INACTIVE",example="3") long zoneCount,
   @Schema(description="Zone ACTIVE có thể ảnh hưởng tới thao tác deactive",example="3") long activeZoneCount,
   @Schema(description="Tổng số Endpoint, kể cả dữ liệu không hoạt động",example="2") long endpointCount,
   @Schema(description="Endpoint ACTIVE",example="2") long activeEndpointCount,
   @Schema(description="Tổng số Group",example="1") long groupCount,
   @Schema(description="Group ACTIVE",example="1") long activeGroupCount,
   @Schema(description="Robot đang tham chiếu current_map_id",example="1") long robotCount,
   @Schema(description="Mission ở trạng thái đang thực thi hoặc chưa kết thúc an toàn",example="0") long activeMissionCount,
   @Schema(description="MissionEvent/history còn tham chiếu gián tiếp tới Map; không được xóa vật lý",example="4") long historyReferenceCount,
   @Schema(description="Các dependency chính để UI hiển thị; quyết định cuối cùng vẫn kiểm tra lại trong transaction") List<DependencyReference> references) {}
 @Schema(name="ZoneCreateRequest")
 public record ZoneCreate(@Schema(description="Bỏ qua khi tạo qua API. Server cấp ZONE_0001, ZONE_0002, … trong Map và không tái sử dụng số đã xóa. Import YAML vẫn giữ key trong file.",example="ZONE_0001") @Size(max=255,message="Không vượt quá 255 phần tử/ký tự.") String zoneKey,
   @Schema(description="Tên hiển thị") @NotBlank(message="Không được để trống.") @Size(max=255,message="Không vượt quá 255 phần tử/ký tự.") String name,
   @Schema(description="Loại Zone: KEEP_OUT=cấm vào, SPEED=giới hạn tốc độ, NO_STOP=cấm dừng",allowableValues={"KEEP_OUT","SPEED","NO_STOP"},example="KEEP_OUT") @NotNull(message="Loại Zone không được để trống.") ZoneType zoneType,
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
   @Schema(description="Loại Zone; null khi PUT cũ nghĩa là giữ nguyên",allowableValues={"KEEP_OUT","SPEED","NO_STOP"},example="SPEED") ZoneType zoneType,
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
   @Schema(description="Loại Endpoint: WAYPOINT=điểm đường, CHARGER=điểm sạc, PARK=điểm đỗ/chờ",allowableValues={"WAYPOINT","CHARGER","PARK"},example="WAYPOINT") @NotNull(message="Loại Endpoint không được để trống.") EndpointType endpointType,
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
   @Schema(description="Loại Endpoint; null khi PUT cũ nghĩa là giữ nguyên",allowableValues={"WAYPOINT","CHARGER","PARK"},example="CHARGER") EndpointType endpointType,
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
   @Schema(description="Thứ tự tuần tra trong Zone, từ 1; null khi không thuộc Zone nào",example="1",nullable=true) Integer zoneSequenceNo) {}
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
 private static String trim(String s){return s==null?null:s.strip();}
}
