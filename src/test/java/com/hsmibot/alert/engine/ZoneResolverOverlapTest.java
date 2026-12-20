package com.hsmibot.alert.engine;

import com.hsmibot.mapping.entity.RobotMap;
import com.hsmibot.mapping.entity.Zone;
import com.hsmibot.mapping.repository.ZoneRepository;
import com.hsmibot.mapping.service.ActiveMaps;
import com.hsmibot.mapping.service.MapGeometry;
import com.hsmibot.mapping.service.MapLayoutChanged;
import com.hsmibot.mission.repository.MissionRepository;
import com.hsmibot.robot.service.RobotTelemetryService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.mock;

@ExtendWith(MockitoExtension.class)
class ZoneResolverOverlapTest {
    @Mock ZoneRepository zones;
    @Mock ActiveMaps activeMaps;

    @Test
    void smallestAreaWinsOnOverlap() {
        AlertEngineSettings settings = new AlertEngineSettings(
                true, Duration.ofSeconds(120), Duration.ofSeconds(30), Duration.ofSeconds(30),
                Duration.ofSeconds(5), 2.0, 64, Duration.ofMinutes(5));
        ZoneResolverService resolver = new ZoneResolverService(
                zones, activeMaps, new MapGeometry(), settings, JsonMapper.builder().build(),
                new CurrentZoneTracker(settings, mock(MissionRepository.class)));

        RobotMap map = new RobotMap();
        map.setMapId(15L);
        map.setMapVersion("v1");
        map.setStatus("READY");
        map.setRobotMapKey("home");
        map.setImageSha256("a".repeat(64));
        when(activeMaps.find(10L)).thenReturn(Optional.of(map));

        Zone large = zone(1L, "Phòng khách",
                "[{\"x\":0,\"y\":0},{\"x\":10,\"y\":0},{\"x\":10,\"y\":10},{\"x\":0,\"y\":10}]");
        Zone small = zone(2L, "Nhà bếp",
                "[{\"x\":2,\"y\":2},{\"x\":4,\"y\":2},{\"x\":4,\"y\":4},{\"x\":2,\"y\":4}]");
        when(zones.findByMapMapIdOrderByZoneId(15L)).thenReturn(List.of(large, small));

        var pose = new PoseHistoryService.PoseSample(Instant.now(), 15L, "home", 3.0, 3.0, 0, true, map.getImageSha256());
        resolver.warm(10L);
        LocationResolution hit = resolver.resolve(10L, 1L, Instant.now(), pose);
        assertThat(hit.locationStatus()).isEqualTo("RESOLVED");
        assertThat(hit.zoneNameSnapshot()).isEqualTo("Nhà bếp");
        assertThat(hit.zone().getZoneId()).isEqualTo(2L);
    }

    @Test
    void delayedCaptureUsesCachedPolygonsBeforeTelemetryAssignsAZone() {
        var settings = new AlertEngineSettings(true, null, null, null, null, 2.0, 256, null);
        var resolver = new ZoneResolverService(zones, activeMaps, new MapGeometry(), settings, JsonMapper.builder().build(),
                new CurrentZoneTracker(settings, mock(MissionRepository.class)));
        var history = new PoseHistoryService(settings);
        var map = new RobotMap();
        map.setMapId(17L);
        map.setRobotMapKey("home");
        map.setImageSha256("a".repeat(64));
        map.setStatus("READY");
        var kitchen = zone(29L, "Kitchen",
                "[{\"x\":0,\"y\":0},{\"x\":2,\"y\":0},{\"x\":2,\"y\":2},{\"x\":0,\"y\":2}]");
        var livingRoom = zone(30L, "Living room",
                "[{\"x\":2,\"y\":0},{\"x\":4,\"y\":0},{\"x\":4,\"y\":2},{\"x\":2,\"y\":2}]");
        when(activeMaps.find(10L)).thenReturn(Optional.of(map));
        when(zones.findByMapMapIdOrderByZoneId(17L)).thenReturn(List.of(kitchen, livingRoom));

        Instant capture = Instant.now().minusSeconds(16);
        var before = new PoseHistoryService.PoseSample(capture.minusMillis(700), null, "home", 1, 1, 0, true, map.getImageSha256());
        var after = new PoseHistoryService.PoseSample(capture.plusSeconds(10), null, "home", 3, 1, 0, true, map.getImageSha256());
        history.record(1L, before);
        history.record(1L, after);
        assertThat(resolver.resolve(10L, 1L, capture, before).locationSource()).isEqualTo("POSE_ZONE_PENDING");
        verifyNoInteractions(zones, activeMaps);
        resolver.warm(10L);

        assertThat(resolver.resolve(10L, 1L, capture, history.nearest(1L, capture).orElseThrow())
                .zoneNameSnapshot()).isEqualTo("Kitchen");
        assertThat(resolver.resolve(10L, 1L, after.at(), after).zoneNameSnapshot()).isEqualTo("Living room");
        var mode = new RobotTelemetryService.Mode(
                "NAVIGATION", "ACTIVE", "home", map.getImageSha256(), null, List.of(), null, null, null, 0, true);
        var start = new RobotTelemetryService.PlanPoint(1, 1);
        var inKitchen = new RobotTelemetryService.PlanPoint(1.5, 1);
        var inLivingRoom = new RobotTelemetryService.PlanPoint(3, 1);
        var route = resolver.estimateFromRoute(10L, 1L, 17L, mode, List.of(start, inKitchen), capture);
        assertThat(route.zoneNameSnapshot()).isEqualTo("Kitchen");
        assertThat(route.locationSource()).isEqualTo("MISSION_ESTIMATE");
        assertThat(route.positionX()).isNull();
        assertThat(resolver.estimateFromRoute(10L, 1L, 17L, mode, List.of(start, inLivingRoom), capture)).isNull();
        assertThat(resolver.estimateFromDestination(10L, 1L, 17L, mode, 3, 1, capture)
                .zoneNameSnapshot()).isEqualTo("Living room");
        var outside = new PoseHistoryService.PoseSample(capture, null, "home", 5, 1, 0, true, map.getImageSha256());
        assertThat(resolver.resolve(10L, 1L, capture, outside).locationSource()).isEqualTo("POSE_OUTSIDE_ZONE");
        var justOutside = new PoseHistoryService.PoseSample(capture, null, "home", -0.024, 1, 0, true, map.getImageSha256());
        assertThat(resolver.resolve(10L, 1L, capture, justOutside).locationStatus()).isEqualTo("UNNAMED");
        var wrongHash = new PoseHistoryService.PoseSample(capture, null, "home", 1, 1, 0, true, "b".repeat(64));
        assertThat(resolver.resolve(10L, 1L, capture, wrongHash).zone()).isNull();
        var missingHash = new PoseHistoryService.PoseSample(capture, null, "home", 1, 1, 0, true);
        assertThat(resolver.resolve(10L, 1L, capture, missingHash).zone()).isNull();
        verify(zones).findByMapMapIdOrderByZoneId(17L);
        verify(activeMaps).find(10L);

        when(zones.findByMapMapIdOrderByZoneId(17L)).thenReturn(List.of(livingRoom));
        resolver.layoutChanged(new MapLayoutChanged(10L));
        resolver.warm(10L);
        assertThat(resolver.resolve(10L, 1L, capture, before).zone()).isNull();
        verify(zones, times(2)).findByMapMapIdOrderByZoneId(17L);
    }

    private static Zone zone(Long id, String name, String boundary) {
        Zone z = new Zone();
        z.setZoneId(id);
        z.setZoneName(name);
        z.setZoneKey("z" + id);
        z.setStatus("ACTIVE");
        z.setBoundaryData(boundary);
        z.setFrameId("map");
        return z;
    }
}
