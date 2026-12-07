package com.hsmibot.mission.route;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

/**
 * Mission Route Plan schema 1: the ordered navigation targets the Backend resolved from the Workflow Plan, with the
 * Zone rules that apply to them. It is a plan, never evidence of where the Robot went (that is telemetry).
 */
@Schema(name = "MissionRoutePlan")
public record RoutePlan(
        @Schema(example = "1") int schemaVersion,
        @Schema(description = "UUID của bản kế hoạch; đổi khi kế hoạch được tạo lại.") String planId,
        @Schema(description = "Phiên bản kế hoạch của Mission; 1 khi bắt đầu.", example = "1") int planVersion,
        @Schema(nullable = true, description = "null với bản xem trước Workflow.") Long missionId,
        @Schema(nullable = true) Long workflowId,
        Long mapId,
        String mapName,
        String createdAt,
        @Schema(description = "FROZEN_AT_MISSION_START hoặc PREVIEW.", allowableValues = {"FROZEN_AT_MISSION_START", "PREVIEW"}) String snapshotPolicy,
        Limits navigationDefaults,
        Geometry geometry,
        List<Policy> policies,
        List<StepPlan> steps,
        List<Target> targets,
        List<Segment> segments,
        List<Issue> warnings) {

    @Schema(name = "RoutePlanLimits")
    public record Limits(@Schema(example = "0.2") double maxLinearVelocity, @Schema(example = "0.5") double maxAngularVelocity) {}

    @Schema(name = "RoutePlanGeometry")
    public record Geometry(@Schema(description = "Bán kính footprint robot (m).", example = "0.2") double footprintRadius,
                           @Schema(description = "Sai số định vị cho phép (m).", example = "0.1") double localizationTolerance) {}

    /** One Zone rule. polygon is the stored Zone; enforcedPolygon is what the Robot receives (convex, at most 8 vertices). */
    @Schema(name = "RoutePlanPolicy")
    public record Policy(String policyId, Long zoneId, String zoneKey, String zoneName,
                         @Schema(allowableValues = {"SPEED_LIMIT", "FREE_SPEED", "KEEP_OUT"}) String ruleType,
                         @Schema(nullable = true) Double maxLinearVelocity, @Schema(nullable = true) Double maxAngularVelocity,
                         List<List<Double>> polygon, @Schema(nullable = true) List<List<Double>> enforcedPolygon,
                         @Schema(description = "Cách Robot thực thi luật này.", allowableValues = {"ROBOT_SPEED_ZONE", "PLAN_VALIDATION", "DISABLED"}) String enforcement) {}

    @Schema(name = "RoutePlanStep")
    public record StepPlan(@Schema(nullable = true) Long missionStepId, Long workflowStepId, String name, String action,
                           @Schema(nullable = true) Long zoneId, @Schema(nullable = true) String zoneKey,
                           @Schema(nullable = true) Boolean returnToStart, List<Integer> targetSeqs,
                           @Schema(description = "Sau một CHECK_IF: có thể bị bỏ qua khi chạy.") boolean conditional) {}

    @Schema(name = "RoutePlanTarget")
    public record Target(int seq, @Schema(nullable = true) Long missionStepId, Long workflowStepId, String action,
                         @Schema(allowableValues = {"ENDPOINT", "MAP_TARGET", "PATROL_ENDPOINT", "PATROL_RETURN", "DOCK"}) String kind,
                         int indexInStep, @Schema(nullable = true) Long endpointId, @Schema(nullable = true) String endpointKey,
                         @Schema(nullable = true) String endpointName, @Schema(nullable = true) String endpointType,
                         @Schema(nullable = true) Long zoneId, double x, double y, double yaw, List<String> policyIds,
                         boolean conditional) {}

    /** Straight line between two consecutive targets: an approximation only, Nav2 plans the real path. */
    @Schema(name = "RoutePlanSegment")
    public record Segment(@Schema(nullable = true, description = "null: từ vị trí robot khi bắt đầu.") Integer fromSeq, int toSeq,
                          List<String> crossesPolicyIds, @Schema(example = "STRAIGHT_LINE") String approximation) {}

    @Schema(name = "RoutePlanIssue")
    public record Issue(String code, String message, @Schema(nullable = true) Long workflowStepId,
                        @Schema(nullable = true) Integer targetSeq) {}
}
