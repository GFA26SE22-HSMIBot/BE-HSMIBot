package com.hsmibot.mission.route;

import org.junit.jupiter.api.Test;
import org.locationtech.jts.geom.*;
import java.util.List;
import static org.assertj.core.api.Assertions.assertThat;

/** The polygon the Robot receives for a SPEED Zone: at most 8 vertices and never smaller than the Zone. */
class MissionRoutePlannerTest {
    final MissionRoutePlanner planner = new MissionRoutePlanner(null, null, null, null, null, new NavigationPolicySettings(), null, null);
    final GeometryFactory factory = new GeometryFactory();

    Polygon polygon(double[][] points) {
        var coords = new Coordinate[points.length + 1];
        for (int i = 0; i < points.length; i++) coords[i] = new Coordinate(points[i][0], points[i][1]);
        coords[points.length] = coords[0];
        return factory.createPolygon(coords);
    }

    Polygon fromWire(List<List<Double>> vertices) {
        var points = new double[vertices.size()][];
        for (int i = 0; i < points.length; i++) points[i] = new double[]{vertices.get(i).get(0), vertices.get(i).get(1)};
        return polygon(points);
    }

    @Test void aSmallConvexZoneIsSentAsIs() {
        var square = polygon(new double[][]{{0, 0}, {2, 0}, {2, 1}, {0, 1}});
        var wire = planner.enforced(square);
        assertThat(wire).hasSize(4);
        assertThat(fromWire(wire).covers(square)).isTrue();
    }

    @Test void aConcaveZoneIsCoveredByItsHull() {
        var l = polygon(new double[][]{{0, 0}, {3, 0}, {3, 1}, {1, 1}, {1, 3}, {0, 3}});
        var wire = planner.enforced(l);
        assertThat(wire.size()).isLessThanOrEqualTo(MissionRoutePlanner.SPEED_ZONE_VERTICES_MAX);
        assertThat(fromWire(wire).buffer(1e-3).covers(l)).as("rounded to mm, never smaller").isTrue();
    }

    @Test void aZoneWithManyVerticesBecomesItsMinimumRectangle() {
        var points = new double[24][];
        for (int i = 0; i < 24; i++) points[i] = new double[]{5 + 2 * Math.cos(2 * Math.PI * i / 24), 5 + 1.5 * Math.sin(2 * Math.PI * i / 24)};
        var ellipse = polygon(points);
        var wire = planner.enforced(ellipse);
        assertThat(wire).hasSize(4);
        assertThat(fromWire(wire).buffer(1e-3).covers(ellipse)).isTrue();
    }

    @Test void speedZonesCarryTheLowestLimitAndOnlyRobotEnforcedRules() {
        var slow = new RoutePlan.Policy("zone-1", 1L, "Z1", "Z1", "SPEED_LIMIT", 0.10, 0.65, List.of(), List.of(List.of(0.0, 0.0), List.of(1.0, 0.0), List.of(1.0, 1.0)), "ROBOT_SPEED_ZONE");
        var off = new RoutePlan.Policy("zone-2", 2L, "Z2", "Z2", "SPEED_LIMIT", 0.15, 0.65, List.of(), List.of(List.of(2.0, 0.0), List.of(3.0, 0.0), List.of(3.0, 1.0)), "DISABLED");
        var noStop = new RoutePlan.Policy("zone-3", 3L, "Z3", "Z3", "NO_STOP", null, null, List.of(), null, "PLAN_VALIDATION");
        var plan = new RoutePlan(1, "id", 1, 1L, 1L, 1L, "m", "t", MissionRoutePlanner.FROZEN, new RoutePlan.Limits(0.2, 0.7),
            new RoutePlan.Geometry(0.2, 0.1), List.of(slow, off, noStop), List.of(), List.of(), List.of(), List.of());
        var zones = MissionRoutePlanner.speedZones(plan);
        assertThat(zones).hasSize(1);
        assertThat(zones.getFirst()).containsEntry("max_speed", 0.10).containsEntry("max_angular", 0.65);
    }
}
