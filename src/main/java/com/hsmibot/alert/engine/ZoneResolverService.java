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
import java.time.Duration;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.geom.Polygon;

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
    private final Map<Long, Tracking> tracking = new HashMap<>();
    private static final Duration LAYOUT_REFRESH = Duration.ofSeconds(3);

    private record Layout(Long houseId, Long mapId, String mapKey, String mapHash,
                          Instant checkedAt, List<ZonePolygon> zones) {}
    private record ZonePolygon(Zone zone, Polygon polygon) {}
    private static final class Tracking {
        Layout layout;
        final ZoneTransition transition = new ZoneTransition();
        PoseHistoryService.ZonePosition position;
    }

    /** Only the telemetry worker calls this method. Map geometry is refreshed independently of alert traffic. */
    public PoseHistoryService.ZonePosition track(Long robotId, Long houseId,
            PoseHistoryService.PoseSample pose, Instant now) {
        var state = tracking.computeIfAbsent(robotId, id -> new Tracking());
        Layout previous = state.layout;
        if (previous == null || !previous.houseId().equals(houseId)
                || !matches(previous, pose) || !now.isBefore(previous.checkedAt().plus(LAYOUT_REFRESH))) {
            var map = activeMaps.find(houseId).filter(m -> "READY".equals(m.getStatus())).orElse(null);
            Layout next = map == null ? null : new Layout(houseId, map.getMapId(), map.getRobotMapKey(),
                    map.getImageSha256(), now, polygons(map.getMapId()));
            if (previous == null || next == null || !sameLayout(previous, next)) {
                state.transition.reset();
                state.position = null;
            }
            state.layout = next;
        }
        var layout = state.layout;
        if (layout == null || !matches(layout, pose)) {
            resetTracking(robotId);
            return null;
        }
        if (state.position != null && !pose.at().isAfter(state.position.at())) return state.position;
        var point = factory.createPoint(new Coordinate(pose.x(), pose.y()));
        var containing = containingZone(layout.zones(), point);
        var previousZone = layout.zones().stream()
                .filter(zone -> Objects.equals(zone.zone().getZoneId(), state.transition.current())).findFirst();
        double distance = previousZone.map(zone -> zone.polygon().distance(point)).orElse(Double.POSITIVE_INFINITY);
        Long zoneId = state.transition.accept(containing == null ? null : containing.getZoneId(), distance, pose.at());
        String name = layout.zones().stream().filter(zone -> Objects.equals(zone.zone().getZoneId(), zoneId))
                .findFirst().map(zone -> zone.zone().getZoneName()).orElse(null);
        state.position = new PoseHistoryService.ZonePosition(layout.mapId(), zoneId, name, pose.at());
        return state.position;
    }

    public void resetTracking(Long robotId) {
        tracking.remove(robotId);
    }

    private static boolean matches(Layout layout, PoseHistoryService.PoseSample pose) {
        return (pose.mapKey() == null || pose.mapKey().equals(layout.mapKey()))
                && (pose.mapHash() == null || pose.mapHash().equals(layout.mapHash()));
    }

    private static boolean sameLayout(Layout first, Layout second) {
        if (!first.houseId().equals(second.houseId()) || !first.mapId().equals(second.mapId())
                || !Objects.equals(first.mapHash(), second.mapHash()) || first.zones().size() != second.zones().size()) return false;
        for (int i = 0; i < first.zones().size(); i++) {
            var before = first.zones().get(i).zone();
            var after = second.zones().get(i).zone();
            if (!Objects.equals(before.getZoneId(), after.getZoneId())
                    || !Objects.equals(before.getZoneName(), after.getZoneName())
                    || !Objects.equals(before.getBoundaryData(), after.getBoundaryData())) return false;
        }
        return true;
    }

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
                || (pose.mapKey() != null && !pose.mapKey().equals(map.getRobotMapKey()))
                || (pose.mapHash() != null && !pose.mapHash().equals(map.getImageSha256()))) {
            return LocationResolution.unknown(fallbackKey);
        }
        var tracked = pose.zone();
        if (tracked != null && tracked.mapId().equals(map.getMapId())) {
            var hit = tracked.zoneId() == null ? null : zones.findById(tracked.zoneId())
                    .filter(zone -> zone.getMap().getMapId().equals(map.getMapId())).orElse(null);
            return resolution(map, houseId, robotId, pose.x(), pose.y(), pose.yaw(), pose.at(), null, hit,
                    hit == null ? "UNKNOWN" : "RESOLVED");
        }
        if (pose.mapId() == null) {
            return new LocationResolution(map.getMapId(), map.getMapVersion(), null, null,
                    bd(pose.x()), bd(pose.y()), bd(pose.yaw()), pose.at(), "UNKNOWN", "POSE_ZONE_PENDING", fallbackKey);
        }
        return resolveOnMap(map, houseId, robotId, pose.x(), pose.y(), pose.yaw(), pose.at(), null);
    }

    LocationResolution resolveOnMap(RobotMap map, Long houseId, Long robotId, double x, double y, double yaw, Instant at,
                                    String source) {
        var hit = containingZone(polygons(map.getMapId()), factory.createPoint(new Coordinate(x, y)));
        return resolution(map, houseId, robotId, x, y, yaw, at, source, hit, "UNNAMED");
    }

    private LocationResolution resolution(RobotMap map, Long houseId, Long robotId, double x, double y,
                                          double yaw, Instant at, String source, Zone hit, String outsideStatus) {
        Long mapId = map.getMapId();
        String mapVersion = map.getMapVersion();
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
                outsideStatus, source == null ? "POSE_OUTSIDE_ZONE" : source, key);
    }

    Zone routeZone(Long mapId, List<com.hsmibot.robot.service.RobotTelemetryService.PlanPoint> points) {
        if (points.size() < 2) return null;
        return containingZone(polygons(mapId), factory.createLineString(points.stream()
                .map(p -> new Coordinate(p.x(), p.y())).toArray(Coordinate[]::new)));
    }

    private List<ZonePolygon> polygons(Long mapId) {
        return zones.findByMapMapIdOrderByZoneId(mapId).stream()
                .filter(zone -> zone.getStatus() == null || "ACTIVE".equalsIgnoreCase(zone.getStatus()))
                .map(this::polygon).filter(Objects::nonNull).toList();
    }

    private ZonePolygon polygon(Zone zone) {
        try {
            List<Point> points = Arrays.asList(json.readValue(zone.getBoundaryData(), Point[].class));
            return new ZonePolygon(zone, geometry.polygon(points));
        } catch (Exception e) {
            log.debug("Zone {} polygon skipped: {}", zone.getZoneId(), e.toString());
            return null;
        }
    }

    private Zone containingZone(List<ZonePolygon> candidates, Geometry path) {
        return candidates.stream()
                .filter(zone -> zone.polygon().getArea() > 0 && zone.polygon().covers(path))
                .min(Comparator.comparingDouble((ZonePolygon zone) -> zone.polygon().getArea())
                        .thenComparingLong(zone -> zone.zone().getZoneId()))
                .map(ZonePolygon::zone).orElse(null);
    }

    private static BigDecimal bd(double v) {
        return BigDecimal.valueOf(v);
    }
}
