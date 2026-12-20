package com.hsmibot.alert.engine;

import com.hsmibot.mapping.entity.Zone;

import java.math.BigDecimal;
import java.time.Instant;

public record LocationResolution(
        Long mapId,
        String mapVersion,
        Zone zone,
        String zoneNameSnapshot,
        BigDecimal positionX,
        BigDecimal positionY,
        BigDecimal robotYaw,
        Instant poseTimestamp,
        /** RESOLVED | ESTIMATED | UNNAMED | TRANSITION | UNKNOWN */
        String locationStatus,
        String locationSource,
        String correlationKey,
        String mapHash
) {
    public LocationResolution(Long mapId, String mapVersion, Zone zone, String zoneNameSnapshot,
                              BigDecimal positionX, BigDecimal positionY, BigDecimal robotYaw, Instant poseTimestamp,
                              String locationStatus, String locationSource, String correlationKey) {
        this(mapId, mapVersion, zone, zoneNameSnapshot, positionX, positionY, robotYaw, poseTimestamp,
                locationStatus, locationSource, correlationKey, null);
    }
    public static LocationResolution unknown(String correlationFallback) {
        return new LocationResolution(null, null, null, null, null, null, null, null,
                "UNKNOWN", "NONE", correlationFallback);
    }
}
