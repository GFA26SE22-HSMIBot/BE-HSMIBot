package com.hsmibot.alert.engine;

import com.hsmibot.mission.entity.Mission;
import com.hsmibot.mission.repository.MissionRepository;
import com.hsmibot.mission.entity.MissionStep;
import com.hsmibot.mission.repository.MissionStepRepository;
import com.hsmibot.robot.service.RobotTelemetryService;
import com.hsmibot.mission.route.RoutePlan;
import com.hsmibot.mission.route.RoutePlans;
import com.hsmibot.workflow.mqtt.MqttSettings;
import com.hsmibot.workflow.mqtt.MqttContract;
import tools.jackson.databind.json.JsonMapper;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class AlertLocationResolverTest {
    private final Instant at = Instant.parse("2026-12-17T08:17:28Z");
    private final MissionRepository missions = mock(MissionRepository.class);
    private final PoseHistoryService poses = mock(PoseHistoryService.class);
    private final ZoneResolverService zones = mock(ZoneResolverService.class);
    private final MissionStepRepository steps = mock(MissionStepRepository.class);
    private final RobotTelemetryService telemetry = mock(RobotTelemetryService.class);
    private final MqttSettings mqtt = new MqttSettings();
    private final AlertLocationResolver resolver = new AlertLocationResolver(mqtt, missions, poses, zones, steps, telemetry, JsonMapper.builder().build(),
            new MqttContract(JsonMapper.builder().build()),
            new AlertEngineSettings(true, null, null, null, null, 2.0, 256, null), Clock.fixed(at, ZoneOffset.UTC));

    AlertLocationResolverTest() {
        mqtt.setEnabled(true);
        mqtt.setRobotDatabaseId(9L);
    }

    @Test
    void idleCaptureWaitsForFallbackWhenCapturePoseIsMissing() {
        when(missions.atCapture(eq(9L), any(), anyList(), any())).thenReturn(List.of());
        var location = resolver.atCapture(10L, 9L, at);
        assertThat(location.locationSource()).isEqualTo(AlertLocationResolver.IDLE_SCAN_PENDING);
        verify(poses).nearest(9L, at);
        verifyNoInteractions(zones, telemetry);
    }

    @Test
    void missionUsesRecentRouteBeforeStepDestination() {
        var mission = missionWithRoute();
        var mode = mode();
        var points = List.of(new RobotTelemetryService.PlanPoint(1, 1), new RobotTelemetryService.PlanPoint(2, 1));
        when(telemetry.liveStatus(9L)).thenReturn(status(mode, new RobotTelemetryService.Plan("map", 500, points)));
        var estimate = estimate();
        when(zones.estimateFromRoute(10L, 9L, 17L, mode, points, at.minusMillis(500))).thenReturn(estimate);

        assertThat(resolver.atCapture(10L, 9L, at)).isSameAs(estimate);
        verifyNoInteractions(steps);
        assertThat(estimate.positionX()).isNull();
    }

    @Test
    void stepDestinationIsUsedWhenRouteIsTooOldButARecentStepCompleted() {
        missionWithRoute();
        var mode = mode();
        var points = List.of(new RobotTelemetryService.PlanPoint(1, 1), new RobotTelemetryService.PlanPoint(2, 1));
        when(telemetry.liveStatus(9L)).thenReturn(status(mode, new RobotTelemetryService.Plan("map", 3001, points)));
        var step = new MissionStep();
        step.setAction("MOVE_TO_POINT");
        step.setMissionStepId(30L);
        step.setStatus("COMPLETED");
        step.setStartedAt(LocalDateTime.ofInstant(at.minusSeconds(4), ZoneOffset.UTC));
        step.setCompletedAt(LocalDateTime.ofInstant(at.minusSeconds(1), ZoneOffset.UTC));
        when(steps.ordered(24L)).thenReturn(List.of(step));
        var estimate = estimate();
        when(zones.estimateFromDestination(10L, 9L, 17L, mode, 1, 2, at.minusSeconds(1))).thenReturn(estimate);

        assertThat(resolver.atCapture(10L, 9L, at)).isSameAs(estimate);
        step.setAction("PATROL_ZONE");
        assertThat(resolver.atCapture(10L, 9L, at).locationStatus()).isEqualTo("UNKNOWN");
        step.setAction("FOLLOW_WALL");
        assertThat(resolver.atCapture(10L, 9L, at).locationStatus()).isEqualTo("UNKNOWN");
    }

    @Test
    void missionPreparationLeavesTheAlertPendingForItsOwnLocalizationResult() {
        missionWithRoute();
        when(telemetry.localizingMission(9L, 24L)).thenReturn(true);
        var alert = new com.hsmibot.alert.entity.Alert();
        resolver.initialize(alert, 9L, at, resolver.atCapture(10L, 9L, at));
        assertThat(alert.getLocationStatus()).isEqualTo("PENDING");
        assertThat(alert.getLocationSource()).isEqualTo(AlertLocationResolver.MISSION_ZONE_PENDING);
        verifyNoInteractions(steps);
    }

    @Test
    void missionCapturePrefersTheVerifiedCapturePointBeforeTrackedZone() {
        var mission = new Mission();
        mission.setMissionId(24L);
        var start = at.minusSeconds(5);
        mission.setStartedAt(LocalDateTime.ofInstant(start, ZoneOffset.UTC));
        when(missions.atCapture(eq(9L), any(), anyList(), any())).thenReturn(List.of(mission));
        var pose = new PoseHistoryService.PoseSample(at.minusMillis(500), 17L, "home",
                1, 2, 0, true, "a".repeat(64));
        var expected = new LocationResolution(17L, "1", null, "Kitchen", null, null, null,
                pose.at(), "RESOLVED", "POSE_ZONE", null);
        when(poses.nearest(9L, at, start)).thenReturn(Optional.of(pose));
        when(zones.resolve(10L, 9L, at, pose)).thenReturn(expected);

        assertThat(resolver.atCapture(10L, 9L, at)).isSameAs(expected);
        verifyNoInteractions(telemetry);

        mission.setContextJson("{\"missionMap\":{\"key\":\"other\",\"sha256\":\"" + "b".repeat(64) + "\"}}");
        assertThat(resolver.atCapture(10L, 9L, at).locationStatus()).isEqualTo("UNKNOWN");
        verify(zones, times(1)).resolve(10L, 9L, at, pose);
    }

    @Test
    void missionZoneStaysUnknownWhenThereIsNoVerifiedHistory() {
        var mission = new Mission();
        mission.setStartedAt(LocalDateTime.ofInstant(at.minusSeconds(5), ZoneOffset.UTC));
        when(missions.atCapture(eq(9L), any(), anyList(), any())).thenReturn(List.of(mission));

        var location = resolver.atCapture(10L, 9L, at);
        assertThat(location.locationStatus()).isEqualTo("UNKNOWN");
        assertThat(location.locationSource()).isEqualTo("NONE");
        assertThat(location.positionX()).isNull();
    }

    @Test
    void incompatibleLegacyRouteLeavesAnAlertWithoutAnEstimate() {
        var mission = missionWithRoute();
        mission.setRoutePlan(java.util.Map.of("missionId", 24L, "mapId", 17L,
                "targets", List.of(java.util.Map.of("missionStepId", 30L))));

        assertThat(resolver.atCapture(10L, 9L, at).locationStatus()).isEqualTo("UNKNOWN");
        verifyNoInteractions(zones);
    }

    private Mission missionWithRoute() {
        var mission = new Mission();
        mission.setMissionId(24L);
        mission.setStartedAt(LocalDateTime.ofInstant(at.minusSeconds(5), ZoneOffset.UTC));
        var target = new RoutePlan.Target(1, 30L, 1L, "MOVE_TO_POINT", "MAP_TARGET", 0,
                null, null, null, null, null, 1, 2, 0, List.of(), false);
        mission.setRoutePlan(RoutePlans.store(JsonMapper.builder().build(), new RoutePlan(
                1, "plan", 1, 24L, 1L, 17L, "home", at.toString(), "FROZEN_AT_MISSION_START",
                null, null, List.of(), List.of(), List.of(target), List.of(), List.of())));
        when(missions.atCapture(eq(9L), any(), anyList(), any())).thenReturn(List.of(mission));
        return mission;
    }

    private RobotTelemetryService.Mode mode() {
        return new RobotTelemetryService.Mode("NAVIGATION", "ACTIVE", "home", "a".repeat(64),
                null, List.of(), null, null, null, 0, true);
    }

    private RobotTelemetryService.Status status(RobotTelemetryService.Mode mode, RobotTelemetryService.Plan plan) {
        return new RobotTelemetryService.Status(9L, true, "MQTT", at, at, null, null, null, null,
                new RobotTelemetryService.Navigation(false, false, true), plan, null, null, mode, null, null, null);
    }

    private LocationResolution estimate() {
        return new LocationResolution(17L, "1", null, "Kitchen", null, null, null, at.minusMillis(500),
                "ESTIMATED", "MISSION_ESTIMATE", null, "a".repeat(64));
    }
}
