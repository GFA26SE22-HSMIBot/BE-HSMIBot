package com.hsmibot.configsync.api;

import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

@Schema(description="Snapshot bất biến đóng băng khi OWNER bấm Sync Now; JSON raw, tối đa 2 MiB; không chứa PGM, credential hoặc START Pose.")
public record ConfigurationSnapshot(
    @Schema(description="Schema config sync độc lập MQTT Mission v2",example="1",requiredMode=Schema.RequiredMode.REQUIRED) int schemaVersion,
    @Schema(description="Yêu cầu thủ công",format="uuid",requiredMode=Schema.RequiredMode.REQUIRED) String requestId,
    @Schema(description="Robot database ID",example="9",requiredMode=Schema.RequiredMode.REQUIRED) Long robotId,
    @Schema(description="Version dữ liệu đóng băng",example="8",requiredMode=Schema.RequiredMode.REQUIRED) long configVersion,
    @Schema(description="Map database ID",example="3",requiredMode=Schema.RequiredMode.REQUIRED) Long mapId,
    @Schema(description="Tên hiển thị Map",example="Classroom demo",requiredMode=Schema.RequiredMode.REQUIRED) String mapName,
    @Schema(description="Thời điểm đóng băng UTC",format="date-time",requiredMode=Schema.RequiredMode.REQUIRED) Instant generatedAt,
    @Schema(description="Hash cấu hình không phụ thuộc lần bấm Sync Now",pattern="[a-f0-9]{64}",requiredMode=Schema.RequiredMode.REQUIRED) String configurationHash,
    @Schema(description="Cấu hình dùng bởi consumer World Model",requiredMode=Schema.RequiredMode.REQUIRED) Data configuration) {
    @Schema(description="Chỉ metadata và dữ liệu chỉnh sửa; không tự thay map Nav2") public record Data(
        @Schema(requiredMode=Schema.RequiredMode.REQUIRED) MapMetadata map,
        @Schema(requiredMode=Schema.RequiredMode.REQUIRED) List<Zone> zones,
        @Schema(requiredMode=Schema.RequiredMode.REQUIRED) List<Endpoint> endpoints) {}
    @Schema(description="Identity bằng SHA-256 file YAML/PGM import gốc, không suy ra từ tên hiển thị") public record MapMetadata(
        @Schema(example="3",requiredMode=Schema.RequiredMode.REQUIRED) Long mapId,
        @Schema(example="Classroom demo",requiredMode=Schema.RequiredMode.REQUIRED) String mapName,
        @Schema(description="Khóa semantic từ import",example="map_classroom_3_20261023",requiredMode=Schema.RequiredMode.REQUIRED) String mapKey,
        @Schema(example="READY",requiredMode=Schema.RequiredMode.REQUIRED) String status,
        @Schema(example="map",requiredMode=Schema.RequiredMode.REQUIRED) String frameId,
        @Schema(description="Mét/pixel",example="0.05",requiredMode=Schema.RequiredMode.REQUIRED) BigDecimal resolution,
        @Schema(description="Origin x/y mét, yaw radian",example="[-1.27,-1.32,0]",requiredMode=Schema.RequiredMode.REQUIRED) List<BigDecimal> origin,
        @Schema(description="Số cột raster",example="109",requiredMode=Schema.RequiredMode.REQUIRED) int width,
        @Schema(description="Số hàng raster",example="100",requiredMode=Schema.RequiredMode.REQUIRED) int height,
        @Schema(pattern="[a-f0-9]{64}",requiredMode=Schema.RequiredMode.REQUIRED) String yamlSha256,
        @Schema(pattern="[a-f0-9]{64}",requiredMode=Schema.RequiredMode.REQUIRED) String imageSha256) {}
    @Schema(description="Tọa độ mét, frame map") public record Point(@Schema(requiredMode=Schema.RequiredMode.REQUIRED) BigDecimal x,@Schema(requiredMode=Schema.RequiredMode.REQUIRED) BigDecimal y) {}
    @Schema(description="Polygon; không tự chứng nhận Nav2 đã áp dụng keep-out/speed masks") public record Zone(
        @Schema(requiredMode=Schema.RequiredMode.REQUIRED) Long id,@Schema(requiredMode=Schema.RequiredMode.REQUIRED) String key,
        @Schema(requiredMode=Schema.RequiredMode.REQUIRED) String name,@Schema(requiredMode=Schema.RequiredMode.REQUIRED) Long mapId,
        @Schema(allowableValues={"KEEP_OUT","SPEED","FREE_SPEED"},requiredMode=Schema.RequiredMode.REQUIRED) String type,
        @Schema(example="map",requiredMode=Schema.RequiredMode.REQUIRED) String frameId,
        @Schema(requiredMode=Schema.RequiredMode.REQUIRED) boolean enabled,@Schema(requiredMode=Schema.RequiredMode.REQUIRED) boolean wallFollowingEnabled,
        @Schema(requiredMode=Schema.RequiredMode.REQUIRED) List<Point> polygon) {}
    @Schema(description="Waypoint tuyệt đối; BE vẫn giải quyết endpointKey thành pose cho Mission") public record Endpoint(
        @Schema(requiredMode=Schema.RequiredMode.REQUIRED) Long id,@Schema(requiredMode=Schema.RequiredMode.REQUIRED) String key,
        @Schema(requiredMode=Schema.RequiredMode.REQUIRED) String name,@Schema(requiredMode=Schema.RequiredMode.REQUIRED) Long mapId,
        @Schema(allowableValues={"WAYPOINT","CHARGER","PARK","EXIT"},requiredMode=Schema.RequiredMode.REQUIRED) String type,
        @Schema(example="map",requiredMode=Schema.RequiredMode.REQUIRED) String frameId,
        @Schema(requiredMode=Schema.RequiredMode.REQUIRED) boolean enabled,
        @Schema(description="Mét",requiredMode=Schema.RequiredMode.REQUIRED) BigDecimal x,
        @Schema(description="Mét",requiredMode=Schema.RequiredMode.REQUIRED) BigDecimal y,
        @Schema(description="Radian",requiredMode=Schema.RequiredMode.REQUIRED) BigDecimal yaw) {}
}
