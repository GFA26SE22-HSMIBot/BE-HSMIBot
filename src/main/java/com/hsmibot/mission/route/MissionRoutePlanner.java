package com.hsmibot.mission.route;

import com.hsmibot.mapping.dto.MappingDtos.Point;
import com.hsmibot.mapping.entity.Endpoint;
import com.hsmibot.mapping.entity.RobotMap;
import com.hsmibot.mapping.entity.Zone;
import com.hsmibot.mapping.repository.EndpointRepository;
import com.hsmibot.mapping.repository.ZoneRepository;
import com.hsmibot.mapping.service.MapGeometry;
import com.hsmibot.mission.execution.RobotStepHandler;
import com.hsmibot.mission.execution.StepHandlerRegistry;
import com.hsmibot.mission.route.RoutePlan.*;
import com.hsmibot.workflow.dto.WorkflowDtos.StepView;
import com.hsmibot.workflow.mqtt.MqttContract;
import lombok.RequiredArgsConstructor;
import org.locationtech.jts.algorithm.MinimumDiameter;
import org.locationtech.jts.geom.*;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;
import java.time.Clock;
import java.util.*;

/**
 * Builds the Mission Route Plan: Workflow steps in execution order, each navigation step expanded into its targets
 * (a PATROL_ZONE becomes its Zone's Endpoints in patrol order), plus every ACTIVE Zone rule of the Map. Pure reads:
 * nothing is persisted here, so a preview and a Mission start resolve identically.
 */
@Component @RequiredArgsConstructor
public class MissionRoutePlanner {
    public static final int SCHEMA_VERSION = 1;
    /** Robot full_protocol SPEED_ZONES_MAX / SPEED_ZONE_VERTICES_MAX. */
    public static final int SPEED_ZONES_MAX = 8, SPEED_ZONE_VERTICES_MAX = 8;
    public static final String FROZEN = "FROZEN_AT_MISSION_START", PREVIEW = "PREVIEW";
    public static final Set<String> DOCK_ENDPOINT_TYPES = Set.of("CHARGER", "PARK");
    public static final Set<String> NON_NAVIGABLE_ENDPOINT_TYPES = Set.of("EXIT", "SAFE");

    /** One enabled step in execution order; missionStepId is null for a Workflow preview. */
    public record PlanStep(Long missionStepId, StepView view) {}
    /** Robot position in the map frame when the Mission starts; null when no fresh pose is known. */
    public record StartPose(double x, double y) {}
    /** issues block a Mission start; plan.warnings never do. */
    public record Result(RoutePlan plan, List<Issue> issues) {
        public boolean valid() { return issues.isEmpty(); }
    }

    private final ZoneRepository zones;
    private final EndpointRepository endpoints;
    private final MapGeometry geometry;
    private final StepHandlerRegistry handlers;
    private final NavigationPolicySettings settings;
    private final com.hsmibot.house.service.HouseNavigationSpeedService houseSpeeds;
    private final JsonMapper json;
    private final Clock clock;
    private final GeometryFactory factory = new GeometryFactory();

    private record Rule(Policy policy, Zone zone, Polygon shape) {}
    /** Loaded once for one plan. Repository results are not cached across requests. */
    private record PlanningContext(Map<String, Endpoint> endpointsByKey, Map<String, Zone> zonesByKey,
                                   Map<Long, List<Endpoint>> endpointsByZoneId, List<Zone> zones) {
        List<Endpoint> patrolStops(Zone zone) { return endpointsByZoneId.getOrDefault(zone.getZoneId(), List.of()); }
    }

    private PlanningContext load(RobotMap map, List<PlanStep> steps) {
        var allZones = zones.findByMapMapIdOrderByZoneId(map.getMapId());
        var zonesByKey = new HashMap<String, Zone>();
        allZones.forEach(z -> zonesByKey.put(z.getZoneKey(), z));
        var endpointsByKey = new HashMap<String, Endpoint>();
        var endpointsByZoneId = new HashMap<Long, List<Endpoint>>();
        boolean needsEndpoints = steps.stream().anyMatch(s -> Set.of("MOVE_TO_POINT", "DOCK", "PATROL_ZONE").contains(s.view().action()));
        if (needsEndpoints) for (var e : endpoints.findByMapMapIdOrderByEndpointId(map.getMapId())) {
            endpointsByKey.put(e.getEndpointKey(), e);
            if (e.getZoneId() != null && "ACTIVE".equals(e.getStatus()))
                endpointsByZoneId.computeIfAbsent(e.getZoneId(), ignored -> new ArrayList<>()).add(e);
        }
        endpointsByZoneId.values().forEach(list -> list.sort(Comparator.comparing(Endpoint::getZoneSequenceNo)));
        return new PlanningContext(endpointsByKey, zonesByKey, endpointsByZoneId, allZones);
    }

    public Result plan(RobotMap map, Long missionId, Long workflowId, List<PlanStep> steps, StartPose start, String snapshotPolicy) {
        var issues = new ArrayList<Issue>();
        var warnings = new ArrayList<Issue>();
        var context = load(map, steps);
        var speeds = houseSpeeds.resolve(map.getHouse().getHouseId());
        var rules = rules(context.zones(), issues, speeds);
        var stepPlans = new ArrayList<StepPlan>();
        var targets = new ArrayList<Target>();
        var visited = new HashSet<Long>();
        boolean conditional = false;
        for (var step : steps) {
            var v = step.view();
            if ("CHECK_IF".equals(v.action())) conditional = true;
            var handler = handlers.find(v.stepType(), v.action()).orElse(null);
            if (!(handler instanceof RobotStepHandler robot)) continue;
            if (!robot.navigation()) continue;
            var resolved = resolve(map, context, v, issues);
            var seqs = new ArrayList<Integer>();
            for (int i = 0; i < resolved.size(); i++) {
                var r = resolved.get(i);
                int seq = targets.size() + 1;
                var applying = rules.stream().filter(rule -> distance(rule, r.x(), r.y()) <= settings.margin()).toList();
                // Waypoints, docks and patrol stops may sit anywhere but KEEP_OUT. EXIT is refused in resolve().
                for (var rule : applying) {
                    String type = rule.policy().ruleType();
                    boolean assigned = r.endpoint() != null && Objects.equals(r.endpoint().getZoneId(), rule.zone().getZoneId());
                    if ("KEEP_OUT".equals(type) && assigned)
                        issues.add(new Issue("KEEP_OUT_ZONE_HAS_ASSIGNED_ENDPOINT", "Endpoint '" + r.label() + "' được gán vào Zone cấm vào '" + rule.zone().getZoneKey() + "'; Robot không được đi vào Zone này. Đổi loại Zone (SPEED/FREE_SPEED) hoặc dời Endpoint ra ngoài.", v.stepId(), seq));
                    else if ("KEEP_OUT".equals(type))
                        issues.add(new Issue("TARGET_IN_KEEP_OUT", "Điểm '" + r.label() + "' nằm trong/sát Zone cấm vào '" + rule.zone().getZoneKey() + "'.", v.stepId(), seq));
                }
                if (r.endpoint() != null && !"PATROL_RETURN".equals(r.kind()) && !visited.add(r.endpoint().getEndpointId()))
                    warnings.add(new Issue("DUPLICATE_ENDPOINT_VISIT", "Endpoint '" + r.label() + "' được ghé nhiều lần trong Mission.", v.stepId(), seq));
                var e = r.endpoint();
                targets.add(new Target(seq, step.missionStepId(), v.stepId(), v.action(), r.kind(), i,
                    e == null ? null : e.getEndpointId(), e == null ? null : e.getEndpointKey(), e == null ? null : e.getEndpointName(),
                    e == null ? null : e.getEndpointType(), e == null ? null : e.getZoneId(), r.x(), r.y(), r.yaw(),
                    applying.stream().map(rule -> rule.policy().policyId()).toList(), conditional));
                seqs.add(seq);
            }
            var config = config(v);
            Zone zone = "PATROL_ZONE".equals(v.action()) && config.get("zoneKey") instanceof String key
                ? context.zonesByKey().get(key) : null;
            stepPlans.add(new StepPlan(step.missionStepId(), v.stepId(), v.name(), v.action(),
                zone == null ? null : zone.getZoneId(), zone == null ? null : zone.getZoneKey(),
                "PATROL_ZONE".equals(v.action()) ? returnToStart(config) : null, seqs, conditional));
        }
        var segments = new ArrayList<Segment>();
        for (int i = 1; i < targets.size(); i++) {
            var a = targets.get(i - 1);
            var b = targets.get(i);
            var line = factory.createLineString(new Coordinate[]{new Coordinate(a.x(), a.y()), new Coordinate(b.x(), b.y())});
            var crosses = new ArrayList<String>();
            for (var rule : rules) {
                if (line.distance(rule.shape()) > settings.margin()) continue;
                crosses.add(rule.policy().policyId());
                if ("KEEP_OUT".equals(rule.policy().ruleType()) && line.intersects(rule.shape()))
                    warnings.add(new Issue("SEGMENT_MAY_CROSS_KEEP_OUT", "Đường thẳng giữa hai điểm liên tiếp cắt Zone cấm vào '" + rule.zone().getZoneKey()
                        + "'; Nav2 lập đường đi thật trên costmap.", b.workflowStepId(), b.seq()));
            }
            segments.add(new Segment(a.seq(), b.seq(), crosses, "STRAIGHT_LINE"));
        }
        long speedZones = rules.stream().filter(r -> "ROBOT_SPEED_ZONE".equals(r.policy().enforcement())).count();
        if (!targets.isEmpty() && speedZones > SPEED_ZONES_MAX)
            issues.add(new Issue("SPEED_POLICY_TOO_COMPLEX", "Map có " + speedZones + " Zone giới hạn tốc độ; Robot nhận tối đa " + SPEED_ZONES_MAX + ".", null, null));
        var plan = new RoutePlan(SCHEMA_VERSION, UUID.randomUUID().toString(), 1, missionId, workflowId, map.getMapId(), map.getMapName(),
            clock.instant().toString(), snapshotPolicy,
            new Limits(speeds.normalMaxLinear(), speeds.normalMaxAngular()),
            new RoutePlan.Geometry(settings.getFootprintRadius(), settings.getLocalizationTolerance()),
            rules.stream().map(Rule::policy).toList(), stepPlans, targets, segments, warnings);
        return new Result(plan, issues);
    }

    /** Robot input {@code speed_zones} for this plan; empty when enforcement is off or the Map has no SPEED Zone. */
    public static List<Map<String, Object>> speedZones(RoutePlan plan) {
        var out = new ArrayList<Map<String, Object>>();
        for (var p : plan.policies()) {
            if (!"ROBOT_SPEED_ZONE".equals(p.enforcement())) continue;
            var zone = new LinkedHashMap<String, Object>();
            zone.put("max_speed", p.maxLinearVelocity());
            zone.put("max_angular", p.maxAngularVelocity());
            zone.put("polygon", p.enforcedPolygon());
            out.add(zone);
        }
        return out;
    }

    private record Resolved(String kind, Endpoint endpoint, double x, double y, double yaw, String label) {}

    private List<Resolved> resolve(RobotMap map, PlanningContext context, StepView v, List<Issue> issues) {
        var c = config(v);
        var out = new ArrayList<Resolved>();
        switch (v.action()) {
            case "MOVE_TO_POINT" -> {
                if (c.get("target") instanceof Map<?, ?> t) {
                    if (!(t.get("mapId") instanceof Number id) || id.longValue() != map.getMapId()) {
                        issues.add(new Issue("MAP_MISMATCH", "Điểm đích không thuộc Map đang dùng.", v.stepId(), null));
                        return out;
                    }
                    double x = number(t.get("x")), y = number(t.get("y")), yaw = number(t.get("yaw"));
                    out.add(new Resolved("MAP_TARGET", null, x, y, normalize(yaw), String.format(Locale.ROOT, "(%.2f, %.2f)", x, y)));
                } else endpoint(context, c.get("endpointKey"), v, issues).ifPresent(e -> {
                    if (NON_NAVIGABLE_ENDPOINT_TYPES.contains(e.getEndpointType()))
                        issues.add(new Issue("EXIT_ENDPOINT_NOT_NAVIGABLE", "Endpoint '" + e.getEndpointKey() + "' loại " + e.getEndpointType() + " không dùng cho MOVE_TO_POINT.", v.stepId(), null));
                    else out.add(resolved("ENDPOINT", e));
                });
            }
            case "DOCK" -> endpoint(context, c.get("dockEndpointKey"), v, issues).ifPresent(e -> {
                if (!DOCK_ENDPOINT_TYPES.contains(e.getEndpointType()))
                    issues.add(new Issue("DOCK_ENDPOINT_TYPE_INVALID", "DOCK cần Endpoint loại CHARGER hoặc PARK; '" + e.getEndpointKey() + "' là " + e.getEndpointType() + ".", v.stepId(), null));
                else out.add(resolved("DOCK", e));
            });
            case "PATROL_ZONE" -> {
                if (!(c.get("zoneKey") instanceof String key) || key.isBlank()) {
                    issues.add(new Issue("WORKFLOW_ZONE_NOT_FOUND", "zoneKey là bắt buộc.", v.stepId(), null));
                    return out;
                }
                var zone = Optional.ofNullable(context.zonesByKey().get(key)).filter(z -> "ACTIVE".equals(z.getStatus()));
                if (zone.isEmpty()) {
                    issues.add(new Issue("WORKFLOW_ZONE_NOT_FOUND", "Zone '" + key + "' không ACTIVE trên Map đang dùng của House.", v.stepId(), null));
                    return out;
                }
                String zoneType = zone.get().getZoneType();
                if (!"SPEED".equals(zoneType) && !"FREE_SPEED".equals(zoneType)) {
                    issues.add(new Issue("PATROL_ZONE_TYPE_INVALID", "PATROL_ZONE chỉ dùng Zone SPEED hoặc FREE_SPEED; '" + key + "' là " + zoneType + ".", v.stepId(), null));
                    return out;
                }
                var stops = context.patrolStops(zone.get());
                if (stops.isEmpty()) issues.add(new Issue("PATROL_ZONE_NO_ENDPOINTS", "Zone '" + key + "' chưa được gán Endpoint ACTIVE nào.", v.stepId(), null));
                else if (stops.size() > MqttContract.PATROL_MAX_STOPS)
                    issues.add(new Issue("PATROL_ZONE_TOO_MANY_ENDPOINTS", "Zone '" + key + "' có hơn " + MqttContract.PATROL_MAX_STOPS + " Endpoint.", v.stepId(), null));
                else if (stops.stream().anyMatch(e -> !"map".equals(e.getFrameId())))
                    issues.add(new Issue("NAVIGATION_FRAME_UNSUPPORTED", "Endpoint phải thuộc frame map.", v.stepId(), null));
                else if (stops.stream().anyMatch(e -> NON_NAVIGABLE_ENDPOINT_TYPES.contains(e.getEndpointType())
                    || DOCK_ENDPOINT_TYPES.contains(e.getEndpointType())))
                    issues.add(new Issue("EXIT_ENDPOINT_NOT_NAVIGABLE", "Zone '" + key + "' chứa Endpoint không tuần tra được (EXIT/CHARGER/PARK).", v.stepId(), null));
                else {
                    stops.forEach(e -> out.add(resolved("PATROL_ENDPOINT", e)));
                    if (returnToStart(c) && stops.size() > 1) {
                        var first = stops.getFirst();
                        out.add(resolved("PATROL_RETURN", first));
                    }
                }
            }
            default -> { }
        }
        return out;
    }

    private Optional<Endpoint> endpoint(PlanningContext context, Object key, StepView v, List<Issue> issues) {
        if (!(key instanceof String k) || k.isBlank()) {
            issues.add(new Issue("WORKFLOW_ENDPOINT_NOT_FOUND", "Endpoint là bắt buộc.", v.stepId(), null));
            return Optional.empty();
        }
        var e = Optional.ofNullable(context.endpointsByKey().get(k)).filter(x -> "ACTIVE".equals(x.getStatus()));
        if (e.isEmpty()) issues.add(new Issue("WORKFLOW_ENDPOINT_NOT_FOUND", "Endpoint '" + k + "' không ACTIVE trên Map đang dùng của House.", v.stepId(), null));
        else if (!"map".equals(e.get().getFrameId())) {
            issues.add(new Issue("NAVIGATION_FRAME_UNSUPPORTED", "Endpoint phải thuộc frame map.", v.stepId(), null));
            return Optional.empty();
        }
        return e;
    }

    private static Resolved resolved(String kind, Endpoint e) {
        return new Resolved(kind, e, e.getPositionX().doubleValue(), e.getPositionY().doubleValue(),
            normalize(e.getOrientation().doubleValue()), e.getEndpointName() == null ? e.getEndpointKey() : e.getEndpointName());
    }

    /** Every ACTIVE Zone of the Map as a rule; a legacy null type is KEEP_OUT, like the mapping API. FREE_SPEED is display-only. */
    private List<Rule> rules(List<Zone> zones, List<Issue> issues, com.hsmibot.house.service.HouseNavigationSpeedService.Speeds speeds) {
        var out = new ArrayList<Rule>();
        for (var z : zones) {
            if (!"ACTIVE".equals(z.getStatus())) continue;
            Polygon shape;
            try { shape = geometry.polygon(Arrays.asList(json.readValue(z.getBoundaryData(), Point[].class))); }
            catch (RuntimeException bad) {
                issues.add(new Issue("ZONE_POLYGON_INVALID", "Polygon của Zone '" + z.getZoneKey() + "' cần được kiểm tra lại.", null, null));
                continue;
            }
            String type = z.getZoneType() == null ? "KEEP_OUT" : z.getZoneType();
            String policyId = "zone-" + z.getZoneId();
            var polygon = vertices(shape.getExteriorRing().getCoordinates(), false);
            Policy policy = switch (type) {
                case "SPEED" -> {
                    double limit = speeds.restrictedMaxLinear();
                    if (z.getSpeedLimit() != null && z.getSpeedLimit().signum() > 0) limit = Math.min(limit, z.getSpeedLimit().doubleValue());
                    yield new Policy(policyId, z.getZoneId(), z.getZoneKey(), z.getZoneName(), "SPEED_LIMIT", limit,
                        speeds.restrictedMaxAngular(), polygon, enforced(shape),
                        settings.isEnforceSpeedZones() ? "ROBOT_SPEED_ZONE" : "DISABLED");
                }
                case "FREE_SPEED" -> new Policy(policyId, z.getZoneId(), z.getZoneKey(), z.getZoneName(), "FREE_SPEED", null, null, polygon, null, "DISABLED");
                default -> new Policy(policyId, z.getZoneId(), z.getZoneKey(), z.getZoneName(), "KEEP_OUT", null, null, polygon, null, "PLAN_VALIDATION");
            };
            out.add(new Rule(policy, z, shape));
        }
        return out;
    }

    /** Convex hull, or its minimum-area rectangle beyond 8 vertices: always covers the Zone, so it can only slow down more. */
    List<List<Double>> enforced(Polygon shape) {
        var hull = shape.convexHull();
        var coords = hull.getCoordinates();
        if (coords.length - 1 > SPEED_ZONE_VERTICES_MAX) coords = new MinimumDiameter(hull).getMinimumRectangle().getCoordinates();
        return vertices(coords, true);
    }

    private static List<List<Double>> vertices(Coordinate[] ring, boolean round) {
        var out = new ArrayList<List<Double>>();
        for (int i = 0; i < ring.length - 1; i++) {
            double x = ring[i].x, y = ring[i].y;
            out.add(round ? List.of(Math.round(x * 1000) / 1000.0, Math.round(y * 1000) / 1000.0) : List.of(x, y));
        }
        return out;
    }

    private double distance(Rule rule, double x, double y) {
        return rule.shape().distance(factory.createPoint(new Coordinate(x, y)));
    }

    public static boolean returnToStart(Map<String, Object> config) {
        return Boolean.TRUE.equals(config.get("returnToStart"));
    }

    private static Map<String, Object> config(StepView v) {
        return v.staticConfig() == null ? Map.of() : v.staticConfig();
    }

    private static double number(Object o) {
        return o instanceof Number n ? n.doubleValue() : Double.NaN;
    }

    private static double normalize(double yaw) {
        return Math.atan2(Math.sin(yaw), Math.cos(yaw));
    }
}
