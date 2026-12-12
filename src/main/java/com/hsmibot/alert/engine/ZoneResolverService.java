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
        if (map == null || (pose.mapId() != null && !pose.mapId().equals(map.getMapId()))
                || (pose.mapKey() != null && !pose.mapKey().equals(map.getRobotMapKey()))) {
            return LocationResolution.unknown(fallbackKey);
        }
        return resolveOnMap(map, houseId, robotId, pose.x(), pose.y(), pose.yaw(), pose.at(), null);
    }

    LocationResolution resolveOnMap(RobotMap map, Long houseId, Long robotId, double x, double y, double yaw, Instant at,
                                    String source) {
        Long mapId = map.getMapId();
        String mapVersion = map.getMapVersion();

        Zone hit = findZone(mapId, x, y);
        if (hit != null) {
            String key = "fire:" + houseId + ":" + robotId + ":zone:" + hit.getZoneId();
            return new LocationResolution(mapId, mapVersion, hit, hit.getZoneName(),
                    bd(x), bd(y), bd(yaw), at,
                    "RESOLVED", source == null ? "POSE_ZONE" : source, key);
        }

        // Outside all zones: keep coordinates; correlate by spatial bucket.
        double bucket = Math.max(0.5, settings.getCorrelationDistanceM());
        long bx = Math.round(x / bucket);
        long by = Math.round(y / bucket);
        String key = "fire:" + houseId + ":" + robotId + ":pose:" + mapId + ":" + bx + ":" + by;
        return new LocationResolution(mapId, mapVersion, null, null,
                bd(x), bd(y), bd(yaw), at,
                "UNNAMED", source == null ? "POSE_OUTSIDE_ZONE" : source, key);
    }

    private Zone findZone(Long mapId, double x, double y) {
        return containingZone(mapId, factory.createPoint(new Coordinate(x, y)));
    }

    Zone routeZone(Long mapId, List<com.hsmibot.robot.service.RobotTelemetryService.PlanPoint> points) {
        if (points.size() < 2) return null;
        return containingZone(mapId, factory.createLineString(points.stream()
                .map(p -> new Coordinate(p.x(), p.y())).toArray(Coordinate[]::new)));
    }

    private Zone containingZone(Long mapId, org.locationtech.jts.geom.Geometry path) {
        List<Zone> candidates = zones.findByMapMapIdOrderByZoneId(mapId).stream()
                .filter(z -> z.getStatus() == null || "ACTIVE".equalsIgnoreCase(z.getStatus()))
                .toList();
        return candidates.stream()
                .map(z -> new ZoneArea(z, areaContaining(z, path)))
                .filter(z -> z.area() > 0)
                .min(Comparator.comparingDouble(ZoneArea::area).thenComparingLong(z -> z.zone().getZoneId()))
                .map(ZoneArea::zone)
                .orElse(null);
    }

    private double areaContaining(Zone zone, org.locationtech.jts.geom.Geometry path) {
        try {
            List<Point> points = Arrays.asList(json.readValue(zone.getBoundaryData(), Point[].class));
            var polygon = geometry.polygon(points);
            if (polygon.covers(path)) return polygon.getArea();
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
