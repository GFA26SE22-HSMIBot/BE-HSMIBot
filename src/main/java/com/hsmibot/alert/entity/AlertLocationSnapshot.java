package com.hsmibot.alert.entity;

import com.hsmibot.alert.api.AlertLocationResponse;
import com.hsmibot.mapping.entity.RobotMap;
import com.hsmibot.mapping.entity.Zone;
import com.hsmibot.house.entity.House;
import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;

@Embeddable
@Getter
@Setter
@NoArgsConstructor
public class AlertLocationSnapshot {
    @Column(name = "snapshot_house_id") private Long houseId;
    @Column(name = "snapshot_house_name") private String houseName;
    @Column(name = "snapshot_map_id") private Long mapId;
    @Column(name = "snapshot_map_name") private String mapName;
    @Column(name = "snapshot_map_version") private String mapVersion;
    @Column(name = "snapshot_map_resolution", precision = 38, scale = 18) private BigDecimal resolution;
    @Column(name = "snapshot_map_origin_x", precision = 38, scale = 18) private BigDecimal originX;
    @Column(name = "snapshot_map_origin_y", precision = 38, scale = 18) private BigDecimal originY;
    @Column(name = "snapshot_map_origin_yaw", precision = 38, scale = 18) private BigDecimal originYaw;
    @Column(name = "snapshot_frame_id") private String frameId;
    @Column(name = "snapshot_zone_id") private Long zoneId;
    @Column(name = "snapshot_zone_key") private String zoneKey;
    @Column(name = "snapshot_zone_name") private String zoneName;
    @Column(name = "snapshot_zone_boundary", columnDefinition = "text") private String boundaryData;

    public static AlertLocationSnapshot from(Alert alert) {
        Zone zone = alert.getZone();
        if (zone == null && alert.getLocationStatus() == null && alert.getMissionEvent() != null) {
            zone = alert.getMissionEvent().getDetectedZone();
        }
        if (zone == null) return null;
        RobotMap map = zone.getMap();
        House house = map == null ? null : map.getHouse();
        AlertLocationSnapshot s = new AlertLocationSnapshot();
        s.houseId = house == null ? null : house.getHouseId();
        s.houseName = house == null ? null : house.getHouseName();
        s.mapId = map == null ? null : map.getMapId();
        s.mapName = map == null ? null : map.getMapName();
        s.mapVersion = map == null ? null : map.getMapVersion();
        s.resolution = map == null ? null : map.getResolution();
        s.originX = map == null ? null : map.getOriginX();
        s.originY = map == null ? null : map.getOriginY();
        s.originYaw = map == null ? null : map.getOriginYaw();
        s.frameId = zone.getFrameId() != null ? zone.getFrameId() : map == null ? null : map.getFrameId();
        s.zoneId = zone.getZoneId();
        s.zoneKey = zone.getZoneKey();
        s.zoneName = alert.getZoneNameSnapshot() == null ? zone.getZoneName() : alert.getZoneNameSnapshot();
        s.boundaryData = zone.getBoundaryData();
        return s;
    }

    public AlertLocationResponse response() {
        return new AlertLocationResponse(houseId, houseName, mapId, mapName, mapVersion,
                resolution, originX, originY, originYaw, frameId, zoneId, zoneKey, zoneName, boundaryData);
    }
}
