package com.hsmibot.alert.engine;

import com.hsmibot.mapping.dto.MappingDtos.Point;
import com.hsmibot.mapping.entity.RobotMap;
import com.hsmibot.mapping.entity.Zone;
import com.hsmibot.mapping.repository.ZoneRepository;
import com.hsmibot.mapping.service.ActiveMaps;
import com.hsmibot.mapping.service.MapGeometry;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.GeometryFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

/**
 * Resolves "Khu vực robot ghi nhận" using existing Zone polygons on the Active Map.
 * Overlap rule: smallest area wins (deterministic, testable). Boundary counts as inside (covers).
 */
@Service
public class ZoneResolverService {
    private static final Logger log = LoggerFactory.getLogger(ZoneResolverService.class);
    private final ZoneRepository zones;
    private final ActiveMaps activeMaps;
    private final MapGeometry geometry;
    private final AlertEngineSettings settings;
    private final JsonMapper json;
    private final GeometryFactory factory = new GeometryFactory();

    public ZoneResolverService(ZoneRepository zones, ActiveMaps activeMaps, MapGeometry geometry,
                               AlertEngineSettings settings, JsonMapper json) {
        this.zones = zones;
        this.activeMaps = activeMaps;
        this.geometry = geometry;
        this.settings = settings;
        this.json = json;
    }

    public LocationResolution resolve(Long houseId, Long robotId, Instant observedAt,
                                      PoseHistoryService.PoseSample pose) {
        String fallbackKey = "fire:" + houseId + ":" + robotId + ":unknown";
        if (pose == null) {
            return LocationResolution.unknown(fallbackKey);
        }
        if (!pose.localizationReady()) {
            return new LocationResolution(pose.mapId(), null, null, null,
                    bd(pose.x()), bd(pose.y()), bd(pose.yaw()), pose.at(),
                    "UNKNOWN", "POSE_INVALID", fallbackKey);
        }
        long ageMs = Math.abs(Instant.now().toEpochMilli() - pose.at().toEpochMilli());
        if (ageMs > settings.getPoseMaxAge().toMillis()
                && Math.abs(observedAt.toEpochMilli() - pose.at().toEpochMilli()) > settings.getPoseMaxAge().toMillis()) {
            return new LocationResolution(pose.mapId(), null, null, null,
                    bd(pose.x()), bd(pose.y()), bd(pose.yaw()), pose.at(),
                    "UNKNOWN", "POSE_STALE", fallbackKey);
        }

        RobotMap map = activeMaps.find(houseId).orElse(null);
        Long mapId = map != null ? map.getMapId() : pose.mapId();
        String mapVersion = map != null ? map.getMapVersion() : null;
        if (mapId == null) {
            return new LocationResolution(null, null, null, null,
                    bd(pose.x()), bd(pose.y()), bd(pose.yaw()), pose.at(),
                    "UNKNOWN", "MAP_UNKNOWN", fallbackKey);
        }

        Zone hit = findZone(mapId, pose.x(), pose.y());
        if (hit != null) {
            String key = "fire:" + houseId + ":" + robotId + ":zone:" + hit.getZoneId();
            return new LocationResolution(mapId, mapVersion, hit, hit.getZoneName(),
                    bd(pose.x()), bd(pose.y()), bd(pose.yaw()), pose.at(),
                    "RESOLVED", "POSE_ZONE", key);
        }

        // Outside all zones: keep coordinates; correlate by spatial bucket.
        double bucket = Math.max(0.5, settings.getCorrelationDistanceM());
        long bx = Math.round(pose.x() / bucket);
        long by = Math.round(pose.y() / bucket);
        String key = "fire:" + houseId + ":" + robotId + ":pose:" + mapId + ":" + bx + ":" + by;
        return new LocationResolution(mapId, mapVersion, null, null,
                bd(pose.x()), bd(pose.y()), bd(pose.yaw()), pose.at(),
                "UNNAMED", "POSE_OUTSIDE_ZONE", key);
    }

    private Zone findZone(Long mapId, double x, double y) {
        List<Zone> candidates = zones.findByMapMapIdOrderByZoneId(mapId).stream()
                .filter(z -> z.getStatus() == null || "ACTIVE".equalsIgnoreCase(z.getStatus()))
                .toList();
        org.locationtech.jts.geom.Point point = factory.createPoint(new Coordinate(x, y));
        return candidates.stream()
                .map(z -> new ZoneArea(z, areaContaining(z, point)))
                .filter(z -> z.area() > 0)
                .min(Comparator.comparingDouble(ZoneArea::area).thenComparingLong(z -> z.zone().getZoneId()))
                .map(ZoneArea::zone)
                .orElse(null);
    }

    private double areaContaining(Zone zone, org.locationtech.jts.geom.Point point) {
        try {
            List<Point> points = Arrays.asList(json.readValue(zone.getBoundaryData(), Point[].class));
            var polygon = geometry.polygon(points);
            if (polygon.covers(point)) return polygon.getArea();
        } catch (Exception e) {
            log.debug("Zone {} polygon skipped: {}", zone.getZoneId(), e.toString());
        }
        return -1;
    }

    private record ZoneArea(Zone zone, double area) {}

    private static BigDecimal bd(double v) {
        return BigDecimal.valueOf(v);
    }
}
