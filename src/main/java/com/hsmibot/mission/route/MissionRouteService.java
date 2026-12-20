package com.hsmibot.mission.route;

import com.hsmibot.house.service.HousePolicyService;
import com.hsmibot.mapping.repository.MapRepository;
import com.hsmibot.mapping.service.ActiveMaps;
import com.hsmibot.mission.entity.Mission;
import com.hsmibot.mission.entity.MissionStep;
import com.hsmibot.mission.execution.MissionExecutionService;
import com.hsmibot.mission.repository.MissionRepository;
import com.hsmibot.mission.repository.MissionStepRepository;
import com.hsmibot.mission.route.RoutePlan.Issue;
import com.hsmibot.mission.route.RoutePlan.Target;
import com.hsmibot.robot.repository.TelemetryRepository;
import com.hsmibot.robot.service.RobotTelemetryService;
import com.hsmibot.workflow.dto.WorkflowDtos.StepView;
import com.hsmibot.workflow.entity.DefinitionStatus;
import com.hsmibot.workflow.mqtt.MqttSettings;
import com.hsmibot.workflow.service.WorkflowService;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.RequiredArgsConstructor;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.GeometryFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;
import java.time.*;
import java.util.*;
import static com.hsmibot.house.service.HouseAccess.error;

/**
 * Read side of the Mission Route Plan: the frozen plan, per-target progress derived only from Robot evidence (step
 * results and live telemetry), and the live pose. Nothing here is guessed: a value without evidence stays null/PENDING.
 */
@Service @RequiredArgsConstructor @Transactional(readOnly = true)
public class MissionRouteService {
    /** A telemetry plan goal this close to a target identifies it as the one being driven to (Endpoint tolerance scale). */
    static final double GOAL_MATCH_METERS = 0.30;
    static final int TRAJECTORY_MAX_POINTS = 500;
    private final MissionRepository missions;
    private final MissionStepRepository steps;
    private final HousePolicyService policies;
    private final WorkflowService workflows;
    private final MapRepository maps;
    private final ActiveMaps activeMaps;
    private final MissionRoutePlanner planner;
    private final RobotTelemetryService telemetry;
    private final TelemetryRepository history;
    private final MqttSettings mqtt;
    private final NavigationPolicySettings settings;
    private final JsonMapper json;
    private final Clock clock;
    private final GeometryFactory factory = new GeometryFactory();

    @Schema(name = "MissionRouteView", description = "Kế hoạch lộ trình đã đóng băng khi Mission bắt đầu, tiến độ theo bằng chứng Robot và vị trí hiện tại.")
    public record RouteView(Long missionId, String missionStatus,
                            @Schema(nullable = true, description = "null: Mission không có Step điều hướng hoặc bắt đầu trước khi có route plan.") RoutePlan plan,
                            @Schema(nullable = true) Progress progress,
                            @Schema(nullable = true, description = "Chỉ khi Mission đang chạy và Robot online.") Live live,
                            Trajectory observedTrajectory) {}
    @Schema(name = "MissionRouteProgress")
    public record Progress(@Schema(nullable = true) Integer currentTargetSeq, List<StepProgress> steps,
                           List<TargetProgress> targets, MissionEndpointTracking.State endpointTracking) {}
    @Schema(name = "MissionRouteStepProgress")
    public record StepProgress(Long missionStepId, Long workflowStepId, String action, String status,
                               @Schema(nullable = true) LocalDateTime startedAt, @Schema(nullable = true) LocalDateTime completedAt,
                               Integer stepIndex, Long endpointId, Long endpointZoneId) {}
    @Schema(name = "MissionRouteTargetProgress")
    public record TargetProgress(int seq,
                                 @Schema(allowableValues = {"PENDING", "ACTIVE", "REACHED", "FAILED", "NOT_COMPLETED", "CANCELLED", "SKIPPED"}) String status,
                                 @Schema(allowableValues = {"STEP_RESULT", "STEP_STATUS", "TELEMETRY_PLAN_GOAL", "ORDER_INFERRED", "NONE"}) String source) {}
    @Schema(name = "MissionRouteLive")
    public record Live(RobotTelemetryService.Pose pose, @Schema(nullable = true) RobotTelemetryService.Plan navigationPlan, Instant lastSeenAt,
                       @Schema(description = "Luật Zone đang áp dụng tại vị trí robot (footprint + sai số định vị).") List<String> activePolicyIds,
                       @Schema(description = "Giới hạn tốc độ thẳng suy ra từ kế hoạch và vị trí; không phải vận tốc đo được.") double effectiveMaxLinearVelocity,
                       double effectiveMaxAngularVelocity,
                       @Schema(description = "Telemetry hiện không gửi vận tốc.", example = "false") boolean velocityReported,
                       @Schema(description = "Current room label on the live map.", nullable = true)
                       RobotTelemetryService.CurrentZone currentZone) {}
    @Schema(name = "MissionRouteTrajectory", description = "Vị trí robot đã lưu trong khung thời gian Mission (mẫu thưa theo app.robot.mqtt.telemetry-history-seconds).")
    public record Trajectory(int sampleIntervalSeconds, List<List<Double>> points) {}
    @Schema(name = "WorkflowRoutePreview")
    public record Preview(Long workflowId, boolean valid, @Schema(nullable = true) RoutePlan plan, List<Issue> issues) {}

    public RouteView view(Long accountId, Long missionId) {
        var m = missions.findWithHouse(missionId).orElseThrow(() -> error(404, "MISSION_NOT_FOUND", "Không tìm thấy Mission."));
        policies.require(accountId, m.getRobot().getHouse().getHouseId(), HousePolicyService.Permission.HISTORY);
        var plan = RoutePlans.of(json, m).orElse(null);
        var ordered = steps.ordered(missionId);
        boolean executing = MissionExecutionService.EXECUTING.contains(m.getStatus());
        var status = executing ? telemetry.liveStatus(m.getRobot().getRobotId()) : null;
        Live live = status == null || status.pose() == null ? null : live(plan, status);
        return new RouteView(missionId, m.getStatus(), plan, plan == null ? null : progress(plan, ordered, status, executing), live, trajectory(m));
    }

    public Preview preview(Long accountId, Long houseId, Long workflowId) {
        var w = workflows.get(accountId, houseId, workflowId);
        var map = w.mapId() != null ? maps.findById(w.mapId()).orElse(null) : activeMaps.find(houseId).orElse(null);
        if (map == null || !"READY".equals(map.getStatus()))
            return new Preview(workflowId, false, null, List.of(new Issue("WORKFLOW_MAP_NOT_FOUND", "Workflow cần Map READY (Map gắn với Workflow hoặc Map đang dùng của House).", null, null)));
        var ordered = new ArrayList<MissionRoutePlanner.PlanStep>();
        w.tasks().stream().filter(t -> t.status() == DefinitionStatus.ENABLED).sorted(Comparator.comparing(t -> t.sequenceNo()))
            .forEach(t -> t.steps().stream().filter(s -> s.status() == DefinitionStatus.ENABLED).sorted(Comparator.comparing(StepView::sequenceNo))
                .forEach(s -> ordered.add(new MissionRoutePlanner.PlanStep(null, s))));
        var result = planner.plan(map, null, workflowId, ordered, null, MissionRoutePlanner.PREVIEW);
        return new Preview(workflowId, result.valid(), result.plan(), result.issues());
    }

    private Progress progress(RoutePlan plan, List<MissionStep> ordered, RobotTelemetryService.Status status, boolean executing) {
        var byId = new HashMap<Long, MissionStep>();
        var indexes = new HashMap<Long, Integer>();
        MissionStep currentStep = null;
        for (int i = 0; i < ordered.size(); i++) {
            var step = ordered.get(i);
            byId.put(step.getMissionStepId(), step);
            indexes.put(step.getMissionStepId(), i + 1);
            if (executing && currentStep == null && !Set.of("COMPLETED", "FAILED", "CANCELLED", "SKIPPED").contains(step.getStatus())) {
                currentStep = step;
            }
        }
        var targetsByStep = MissionEndpointTracking.targetsByStep(plan);
        var stepProgress = new ArrayList<StepProgress>();
        var targets = new ArrayList<TargetProgress>();
        Integer current = null;
        for (var sp : plan.steps()) {
            var s = sp.missionStepId() == null ? null : byId.get(sp.missionStepId());
            String st = s == null ? "PENDING" : s.getStatus();
            var own = plan.targets().stream().filter(t -> sp.targetSeqs().contains(t.seq())).toList();
            var endpoint = own.size() == 1 ? own.getFirst() : null;
            stepProgress.add(new StepProgress(sp.missionStepId(), sp.workflowStepId(), sp.action(), st,
                s == null ? null : s.getStartedAt(), s == null ? null : s.getCompletedAt(), indexes.get(sp.missionStepId()),
                endpoint == null ? null : endpoint.endpointId(), endpoint == null ? null : endpoint.zoneId()));
            switch (st) {
                case "COMPLETED" -> own.forEach(t -> targets.add(new TargetProgress(t.seq(), "REACHED", "STEP_RESULT")));
                case "SKIPPED" -> own.forEach(t -> targets.add(new TargetProgress(t.seq(), "SKIPPED", "STEP_STATUS")));
                case "CANCELLED" -> own.forEach(t -> targets.add(new TargetProgress(t.seq(), "CANCELLED", "STEP_STATUS")));
                // A failed multi-target step reports no per-target evidence: which Endpoint it stopped at is unknown.
                case "FAILED" -> own.forEach(t -> targets.add(new TargetProgress(t.seq(), own.size() == 1 ? "FAILED" : "NOT_COMPLETED", "STEP_STATUS")));
                // The whole batch is DISPATCHED at once; only the first unfinished step is the one the Robot is executing.
                case "DISPATCHED", "RUNNING", "RECONCILING" -> {
                    if (current != null || own.isEmpty()) {
                        own.forEach(t -> targets.add(new TargetProgress(t.seq(), "PENDING", "NONE")));
                        continue;
                    }
                    int active = activeIndex(own, status);
                    for (int i = 0; i < own.size(); i++) {
                        var t = own.get(i);
                        if (active < 0) targets.add(new TargetProgress(t.seq(), own.size() == 1 ? "ACTIVE" : "PENDING", own.size() == 1 ? "STEP_STATUS" : "NONE"));
                        else if (i < active) targets.add(new TargetProgress(t.seq(), "REACHED", "ORDER_INFERRED"));
                        else if (i == active) targets.add(new TargetProgress(t.seq(), "ACTIVE", "TELEMETRY_PLAN_GOAL"));
                        else targets.add(new TargetProgress(t.seq(), "PENDING", "NONE"));
                    }
                    current = own.get(Math.max(active, 0)).seq();
                }
                default -> own.forEach(t -> targets.add(new TargetProgress(t.seq(), "PENDING", "NONE")));
            }
        }
        targets.sort(Comparator.comparingInt(TargetProgress::seq));
        Long currentStepId = currentStep == null ? null : currentStep.getMissionStepId();
        var tracking = MissionEndpointTracking.state(plan, ordered, indexes.get(currentStepId),
                currentEndpoint(targetsByStep.getOrDefault(currentStepId, List.of()), status));
        return new Progress(current, stepProgress, targets, tracking);
    }

    private static Long currentEndpoint(List<Target> targets, RobotTelemetryService.Status status) {
        int index = activeIndex(targets, status);
        if (index < 0) return null;
        var target = targets.get(index);
        if (targets.size() > 1) {
            var goal = status.plan().points().getLast();
            if (targets.stream().filter(candidate -> Math.hypot(candidate.x() - goal.x(),
                    candidate.y() - goal.y()) <= GOAL_MATCH_METERS).count() != 1) return null;
        }
        return target.endpointId();
    }

    /** Index of the target the live Nav2 plan ends at (single-target steps: 0), or -1 without telemetry evidence. */
    private static int activeIndex(List<Target> own, RobotTelemetryService.Status status) {
        if (own.size() == 1) return 0;
        var plan = status == null ? null : status.plan();
        if (plan == null || plan.points().isEmpty()) return -1;
        var goal = plan.points().getLast();
        for (int i = 0; i < own.size(); i++)
            if (Math.hypot(own.get(i).x() - goal.x(), own.get(i).y() - goal.y()) <= GOAL_MATCH_METERS) return i;
        return -1;
    }

    private Live live(RoutePlan plan, RobotTelemetryService.Status status) {
        var pose = status.pose();
        double linear = plan != null && plan.navigationDefaults() != null
                ? plan.navigationDefaults().maxLinearVelocity() : settings.getNormalMaxLinear();
        double angular = plan != null && plan.navigationDefaults() != null
                ? plan.navigationDefaults().maxAngularVelocity() : settings.getNormalMaxAngular();
        var active = new ArrayList<String>();
        if (plan != null) {
            var point = factory.createPoint(new Coordinate(pose.x(), pose.y()));
            for (var p : plan.policies()) {
                if (polygon(p.polygon()).distance(point) > settings.margin()) continue;
                active.add(p.policyId());
                if (p.maxLinearVelocity() != null) linear = Math.min(linear, p.maxLinearVelocity());
                if (p.maxAngularVelocity() != null) angular = Math.min(angular, p.maxAngularVelocity());
            }
        }
        var zone = status.currentZone();
        if (zone != null && plan != null && !zone.mapId().equals(plan.mapId())) zone = null;
        return new Live(pose, status.plan(), status.lastSeenAt(), active, linear, angular, false, zone);
    }

    private org.locationtech.jts.geom.Polygon polygon(List<List<Double>> vertices) {
        var coords = new Coordinate[vertices.size() + 1];
        for (int i = 0; i < vertices.size(); i++) coords[i] = new Coordinate(vertices.get(i).get(0), vertices.get(i).get(1));
        coords[vertices.size()] = coords[0];
        return factory.createPolygon(coords);
    }

    private Trajectory trajectory(Mission m) {
        if (m.getStartedAt() == null) return new Trajectory(mqtt.getTelemetryHistorySeconds(), List.of());
        var end = m.getCompletedAt() != null ? m.getCompletedAt() : LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
        var points = history.findByRobotRobotIdAndRecordedAtBetweenOrderByRecordedAtAsc(m.getRobot().getRobotId(), m.getStartedAt(), end,
                PageRequest.of(0, TRAJECTORY_MAX_POINTS)).stream()
            .filter(t -> t.getPositionX() != null && t.getPositionY() != null)
            .map(t -> List.of(t.getPositionX().doubleValue(), t.getPositionY().doubleValue())).toList();
        return new Trajectory(mqtt.getTelemetryHistorySeconds(), points);
    }
}
