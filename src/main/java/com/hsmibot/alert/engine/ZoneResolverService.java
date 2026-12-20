package com.hsmibot.alert.engine;

import com.hsmibot.mapping.dto.MappingDtos.Point;
import com.hsmibot.mapping.entity.RobotMap;
import com.hsmibot.mapping.entity.Zone;
import com.hsmibot.mapping.repository.ZoneRepository;
import com.hsmibot.mapping.service.ActiveMaps;
import com.hsmibot.mapping.service.MapGeometry;
import com.hsmibot.mapping.service.MapLayoutChanged;
import com.hsmibot.mission.route.MissionEndpointTracking;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.GeometryFactory;
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.geom.Polygon;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.event.TransactionalEventListener;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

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
    private final CurrentZoneTracker tracker;
    private final JsonMapper json;
    private final GeometryFactory factory = new GeometryFactory();
    private final Map<Long, Tracking> tracking = new HashMap<>();
    private final Cache<Long, Optional<Layout>> layouts = Caffeine.newBuilder()
            .maximumSize(256).expireAfterWrite(Duration.ofSeconds(30)).build();

    private record Layout(RobotMap map, List<ZonePolygon> zones) {}
    private record ZonePolygon(Zone zone, Polygon polygon) {}
    private static final class Tracking {
        Layout layout;
        final ZoneTransition transition;
        PoseHistoryService.ZonePosition position;

        Tracking(AlertEngineSettings settings) {
            transition = new ZoneTransition(settings.getZoneBoundaryToleranceM(), settings.getZoneConfirmationTime());
        }
    }

    /** Only the telemetry worker calls this method. Map geometry is refreshed independently of alert traffic. */
    public PoseHistoryService.ZonePosition track(Long robotId, Long houseId,
            PoseHistoryService.PoseSample pose) {
        var state = tracking.computeIfAbsent(robotId, id -> new Tracking(settings));
        var layout = loadLayout(houseId);
        if (layout == null || !matchesReportedMap(layout.map(), pose)) {
            resetTracking(robotId);
            invalidateHistory(robotId, pose.at());
            return null;
        }
        if (state.layout != layout && (state.layout == null || !sameLayout(state.layout, layout))) {
            state.transition.reset();
            state.position = null;
        }
        state.layout = layout;
        if (state.position != null && !pose.at().isAfter(state.position.at())) return state.position;
        var point = factory.createPoint(new Coordinate(pose.x(), pose.y()));
        var containing = containingZone(layout.zones(), point);
        Long containingId = containing == null ? null : containing.getZoneId();
        var previousZone = layout.zones().stream()
                .filter(zone -> Objects.equals(zone.zone().getZoneId(), state.transition.current())).findFirst();
        double distance = previousZone.map(zone -> zone.polygon().distance(point)).orElse(Double.POSITIVE_INFINITY);
        Long zoneId = state.transition.accept(containingId, distance, pose.at());
        String name = layout.zones().stream().filter(zone -> Objects.equals(zone.zone().getZoneId(), zoneId))
                .findFirst().map(zone -> zone.zone().getZoneName()).orElse(null);
        state.position = new PoseHistoryService.ZonePosition(layout.map().getMapId(), zoneId, name, pose.at());
        if (pose.mapKey() != null && pose.mapHash() != null) {
            boolean atBoundary = containing == null && layout.zones().stream()
                    .anyMatch(zone -> zone.polygon().isWithinDistance(point, settings.getZoneBoundaryToleranceM()));
            String status = atBoundary || !Objects.equals(containingId, zoneId) ? "TRANSITION"
                    : containing == null ? "UNNAMED" : "RESOLVED";
            var zone = "RESOLVED".equals(status) ? containing : null;
            var key = correlationKey(houseId, robotId, zone);
            tracker.record(robotId, houseId, pose.at(), new LocationResolution(
                    layout.map().getMapId(), layout.map().getMapVersion(), zone,
                    zone == null ? null : zone.getZoneName(), null, null, null, pose.at(),
                    status, CurrentZoneTracker.SOURCE, key));
        } else {
            invalidateHistory(robotId, pose.at());
        }
        return state.position;
    }

    public void invalidateHistory(Long robotId, Instant at) {
        tracker.record(robotId, null, at, null);
    }

    public void resetTracking(Long robotId) {
        tracking.remove(robotId);
    }

    @TransactionalEventListener
    public void layoutChanged(MapLayoutChanged event) {
        layouts.invalidate(event.houseId());
        tracker.discardLayout(event.houseId());
    }

    void warm(Long houseId) {
        loadLayout(houseId);
    }

    boolean matchesCachedMap(Long houseId, Long mapId, String mapKey, String mapHash) {
        var cached = layouts.getIfPresent(houseId);
        return cached != null && cached.filter(layout -> Objects.equals(layout.map().getMapId(), mapId)
                && mapKey.equals(layout.map().getRobotMapKey()) && mapHash.equals(layout.map().getImageSha256())).isPresent();
    }

    LocationResolution resolveConfirmedEndpoint(Long houseId, Long robotId, MissionEndpointTracking.Capture endpoint,
                                                String mapKey, String mapHash) {
        var confirmation = endpoint.confirmation();
        if (confirmation.endpointId() == null || confirmation.endpointZoneId() == null) return null;
        var map = activeMaps.find(houseId).orElse(null);
        if (map == null || !"READY".equals(map.getStatus()) || !Objects.equals(endpoint.mapId(), map.getMapId())
                || (mapKey != null && !mapKey.equals(map.getRobotMapKey()))
                || (mapHash != null && !mapHash.equals(map.getImageSha256()))) return null;
        return zones.findByMapMapIdAndZoneId(map.getMapId(), confirmation.endpointZoneId())
                .filter(zone -> "ACTIVE".equals(zone.getStatus()))
                .map(zone -> new LocationResolution(map.getMapId(), map.getMapVersion(), zone,
                        confirmation.zoneName() == null ? zone.getZoneName() : confirmation.zoneName(),
                        null, null, null, confirmation.confirmedAt(), "ESTIMATED", "MISSION_ENDPOINT",
                        correlationKey(houseId, robotId, zone))).orElse(null);
    }

    private Layout loadLayout(Long houseId) {
        return layouts.get(houseId, id -> activeMaps.find(id)
                .filter(map -> "READY".equals(map.getStatus())
                        && (map.getFrameId() == null || "map".equals(map.getFrameId())))
                .map(map -> new Layout(map, polygons(map.getMapId())))).orElse(null);
    }

    private static boolean matchesReportedMap(RobotMap map, PoseHistoryService.PoseSample pose) {
        return (pose.mapId() == null || pose.mapId().equals(map.getMapId()))
                && (pose.mapKey() == null || pose.mapKey().equals(map.getRobotMapKey()))
                && (pose.mapHash() == null || pose.mapHash().equals(map.getImageSha256()));
    }

    private static boolean sameLayout(Layout first, Layout second) {
        if (!Objects.equals(first.map().getMapId(), second.map().getMapId())
                || !Objects.equals(first.map().getImageSha256(), second.map().getImageSha256())
                || first.zones().size() != second.zones().size()) return false;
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
                               AlertEngineSettings settings, JsonMapper json, CurrentZoneTracker tracker) {
        this.zones = zones;
        this.activeMaps = activeMaps;
        this.geometry = geometry;
        this.settings = settings;
        this.json = json;
        this.tracker = tracker;
    }

    public LocationResolution resolve(Long houseId, Long robotId, Instant observedAt,
                                      PoseHistoryService.PoseSample pose) {
        String fallbackKey = "fire:" + houseId + ":" + robotId + ":unknown";
        if (pose == null) {
            return LocationResolution.unknown(fallbackKey);
        }
        if (!pose.localizationReady() || !Double.isFinite(pose.x()) || !Double.isFinite(pose.y())
                || !Double.isFinite(pose.yaw()) || pose.at() == null || observedAt == null
                || pose.at().isAfter(observedAt)
                || pose.at().plus(settings.getMaxPoseInterpolationGap()).isBefore(observedAt)) {
            return LocationResolution.unknown(fallbackKey);
        }
        // A cold or refreshing cache must not hold up alert delivery.
        var cached = layouts.getIfPresent(houseId);
        if (cached == null) {
            return new LocationResolution(null, null, null, null, null, null, null, pose.at(),
                    "UNKNOWN", "POSE_ZONE_PENDING", fallbackKey);
        }
        var layout = cached.orElse(null);
        if (layout == null || pose.mapHash() == null || (pose.mapId() == null && pose.mapKey() == null)
                || !matchesReportedMap(layout.map(), pose)
                || !Objects.equals(pose.mapHash(), layout.map().getImageSha256())) {
            return new LocationResolution(null, null, null, null, null, null, null, null,
                    "UNKNOWN", "POSE_MAP_UNVERIFIED", fallbackKey);
        }

        return resolvePoint(layout, houseId, robotId, pose.x(), pose.y(), pose.yaw(), pose.at(), pose.source());
    }

    LocationResolution resolveOnMap(RobotMap map, Long houseId, Long robotId, double x, double y,
                                    double yaw, Instant at, String source) {
        var layout = matchingLayout(map, houseId);
        if (layout == null || !Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(yaw)) {
            return LocationResolution.unknown(null);
        }
        return resolvePoint(layout, houseId, robotId, x, y, yaw, at, source);
    }

    private Layout matchingLayout(RobotMap map, Long houseId) {
        var layout = loadLayout(houseId);
        return layout != null && Objects.equals(layout.map().getMapId(), map.getMapId())
                && Objects.equals(layout.map().getImageSha256(), map.getImageSha256()) ? layout : null;
    }

    private LocationResolution resolvePoint(Layout layout, Long houseId, Long robotId, double x, double y,
                                            double yaw, Instant at, String source) {
        var point = factory.createPoint(new Coordinate(x, y));
        var hit = containingZone(layout.zones(), point);
        var map = layout.map();
        Long mapId = map.getMapId();
        String mapVersion = map.getMapVersion();
        if (hit == null) {
            double tolerance = Math.clamp(settings.getZoneBoundaryToleranceM(), 0, 0.05);
            var near = layout.zones().stream()
                    .filter(zone -> zone.polygon().isWithinDistance(point, tolerance)).limit(2).toList();
            if (near.size() > 1) {
                return new LocationResolution(mapId, mapVersion, null, null, bd(x), bd(y), bd(yaw), at,
                        "TRANSITION", source == null ? "POSE_ZONE" : source, correlationKey(houseId, robotId, null));
            }
            if (!near.isEmpty()) hit = near.getFirst().zone();
        }
        if (hit != null) {
            String key = correlationKey(houseId, robotId, hit);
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

    static String correlationKey(Long houseId, Long robotId, Zone zone) {
        return "fire:" + houseId + ":" + robotId + (zone == null ? ":unknown" : ":zone:" + zone.getZoneId());
    }

    private List<ZonePolygon> polygons(Long mapId) {
        return zones.findByMapMapIdOrderByZoneId(mapId).stream()
                .filter(zone -> zone.getStatus() == null || "ACTIVE".equalsIgnoreCase(zone.getStatus()))
                .filter(zone -> zone.getFrameId() == null || "map".equals(zone.getFrameId()))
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

    private Zone containingZone(List<ZonePolygon> candidates, Geometry point) {
        return candidates.stream()
                .filter(zone -> zone.polygon().getArea() > 0 && zone.polygon().covers(point))
                .min(Comparator.comparingDouble((ZonePolygon zone) -> zone.polygon().getArea())
                        .thenComparingLong(zone -> zone.zone().getZoneId()))
                .map(ZonePolygon::zone).orElse(null);
    }

    private static BigDecimal bd(double v) {
        return BigDecimal.valueOf(v);
    }
}
