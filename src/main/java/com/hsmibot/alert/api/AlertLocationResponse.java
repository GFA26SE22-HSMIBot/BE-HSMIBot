package com.hsmibot.alert.api;

import com.hsmibot.alert.entity.Alert;
import com.hsmibot.alert.entity.AlertLocationSnapshot;
import com.hsmibot.house.entity.House;
import com.hsmibot.mapping.entity.RobotMap;
import com.hsmibot.mapping.entity.Zone;
import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "Khu vực của cảnh báo để frontend định vị đúng nhà và bản đồ.")
public record AlertLocationResponse(
        @Schema(description = "ID nhà", example = "101") Long houseId,
        @Schema(description = "Tên nhà", example = "Nhà chính") String houseName,
        @Schema(description = "ID bản đồ", example = "201") Long mapId,
        @Schema(description = "Tên bản đồ", example = "Tầng 1") String mapName,
        @Schema(description = "Phiên bản bản đồ", example = "v1") String mapVersion,
        @Schema(description = "Độ phân giải bản đồ", example = "0.05") java.math.BigDecimal resolution,
        @Schema(description = "Gốc X của bản đồ", example = "0") java.math.BigDecimal originX,
        @Schema(description = "Gốc Y của bản đồ", example = "0") java.math.BigDecimal originY,
        @Schema(description = "Góc quay gốc bản đồ", example = "0") java.math.BigDecimal originYaw,
        @Schema(description = "Khung tọa độ ROS của bản đồ", example = "map") String frameId,
        @Schema(description = "ID vùng trên bản đồ", example = "301") Long zoneId,
        @Schema(description = "Khóa ổn định của vùng", example = "kitchen") String zoneKey,
        @Schema(description = "Tên vùng", example = "Bếp") String zoneName,
        @Schema(description = "Hình học vùng theo định dạng map hiện hành") String boundaryData) {

    public static AlertLocationResponse from(Alert alert) {
        Zone zone = alert.getZone();
        if (zone == null && alert.getLocationStatus() == null && alert.getMissionEvent() != null) {
            zone = alert.getMissionEvent().getDetectedZone();
        }
        if (zone != null) {
            RobotMap map = zone.getMap();
            House house = map == null ? null : map.getHouse();
            String zoneName = alert.getZoneNameSnapshot() != null ? alert.getZoneNameSnapshot() : zone.getZoneName();
            return new AlertLocationResponse(
                    house == null ? null : house.getHouseId(), house == null ? null : house.getHouseName(),
                    map == null ? null : map.getMapId(), map == null ? null : map.getMapName(),
                    map == null ? null : map.getMapVersion(), map == null ? null : map.getResolution(),
                    map == null ? null : map.getOriginX(), map == null ? null : map.getOriginY(),
                    map == null ? null : map.getOriginYaw(), zone.getFrameId() != null ? zone.getFrameId() : map == null ? null : map.getFrameId(),
                    zone.getZoneId(), zone.getZoneKey(), zoneName, zone.getBoundaryData());
        }
        // Engine snapshot without live Zone FK (zone renamed/deleted or outside polygon).
        if (alert.getZoneNameSnapshot() != null || alert.getMapId() != null || alert.getLocationStatus() != null) {
            House house = alert.getHouse();
            return new AlertLocationResponse(
                    house == null ? null : house.getHouseId(), house == null ? null : house.getHouseName(),
                    alert.getMapId(), null, alert.getMapVersion(), null, null, null, null, "map",
                    null, null, alert.getZoneNameSnapshot(), null);
        }
        return null;
    }

    public static AlertLocationResponse from(AlertLocationSnapshot snapshot) {
        return snapshot == null ? null : snapshot.response();
    }
}
