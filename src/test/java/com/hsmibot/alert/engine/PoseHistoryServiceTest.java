package com.hsmibot.alert.engine;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

class PoseHistoryServiceTest {
    @Test
    void nearestUsesCaptureTimeNotLatest() {
        AlertEngineSettings settings = new AlertEngineSettings(
                true, Duration.ofSeconds(120), Duration.ofSeconds(30), Duration.ofSeconds(5),
                Duration.ofSeconds(2), 2.0, 64, Duration.ofMinutes(5));
        PoseHistoryService history = new PoseHistoryService(settings);
        Instant t0 = Instant.now().minusSeconds(4);
        Instant t1 = Instant.now().minusSeconds(2);
        history.record(1L, new PoseHistoryService.PoseSample(t0, 15L, "home", 2.4, 3.7, 1.2, true));
        history.record(1L, new PoseHistoryService.PoseSample(t1, 15L, "home", 5.0, 1.0, 0.0, true));

        var pose = history.nearest(1L, t1.minusMillis(200));
        assertThat(pose).isPresent();
        assertThat(pose.get().x()).isEqualTo(2.4);
        assertThat(pose.get().y()).isEqualTo(3.7);
        assertThat(history.nearest(1L, t0.minusMillis(100))).isEmpty();
    }

    @Test
    void olderPoseInLaterPacketDoesNotEraseLatestPose() {
        var settings = new AlertEngineSettings(true, null, null, Duration.ofSeconds(5),
                Duration.ofSeconds(2), 2.0, 64, null);
        var history = new PoseHistoryService(settings);
        Instant at = Instant.now().minusSeconds(1);
        var current = new PoseHistoryService.PoseSample(at, 15L, "home", 2, 3, 1, true);
        history.record(1L, current);
        history.record(1L, new PoseHistoryService.PoseSample(at.minusMillis(500), 15L, "home", 1, 1, 0, true));

        assertThat(history.nearest(1L, at)).contains(current);
    }

    @Test
    void refusesOldPoseEvenIfRobotMayStillBeStationary() {
        AlertEngineSettings settings = new AlertEngineSettings(
                true, Duration.ofSeconds(120), Duration.ofSeconds(30), Duration.ofSeconds(5),
                Duration.ofMillis(500), 2.0, 64, Duration.ofMinutes(5));
        PoseHistoryService history = new PoseHistoryService(settings);
        Instant now = Instant.now();
        history.record(1L, new PoseHistoryService.PoseSample(now.minusSeconds(3), 15L, "home", 1, 1, 0, true));

        assertThat(history.nearest(1L, now)).isEmpty();
        assertThat(history.nearest(1L, now.plusSeconds(3))).isEmpty();
    }

    @Test
    void rejectsPoseOutsideInterpolationGap() {
        AlertEngineSettings settings = new AlertEngineSettings(
                true, Duration.ofSeconds(120), Duration.ofSeconds(30), Duration.ofSeconds(1),
                Duration.ofMillis(500), 2.0, 64, Duration.ofMinutes(5));
        PoseHistoryService history = new PoseHistoryService(settings);
        Instant t0 = Instant.now().minusSeconds(1);
        history.record(1L, new PoseHistoryService.PoseSample(t0, 15L, "home", 1, 1, 0, true));
        assertThat(history.nearest(1L, t0.plusSeconds(3))).isEmpty();
    }

    @Test
    void localizationLossDoesNotEraseOlderCapturesOrLeakPoseIntoTheGap() {
        var history = new PoseHistoryService(new AlertEngineSettings(true, null, null, null, null, 2, 256, null));
        Instant at = Instant.now().minusSeconds(16);
        var ready = new PoseHistoryService.PoseSample(at, 15L, "home", 1, 1, 0, true);
        history.record(1L, ready);
        history.invalidate(1L, at.plusSeconds(1));
        history.record(1L, new PoseHistoryService.PoseSample(at.plusSeconds(3), 15L, "home", 3, 1, 0, true));

        assertThat(history.nearest(1L, at.plusMillis(700))).contains(ready);
        assertThat(history.nearest(1L, at.plusMillis(1500))).isEmpty();
        assertThat(history.nearest(1L, at.plusSeconds(3))).isPresent();
    }

    @Test
    void aFreshPoseFromBeforeTheMissionIsNotUsedForItsCapture() {
        var history = new PoseHistoryService(new AlertEngineSettings(true, null, null, null, null, 2, 256, null));
        Instant start = Instant.now().minusSeconds(2);
        var before = new PoseHistoryService.PoseSample(start.minusMillis(400), 15L, "home", 1, 1, 0, true);
        var during = new PoseHistoryService.PoseSample(start.plusMillis(500), 15L, "home", 2, 1, 0, true);
        history.record(1L, before);
        history.record(1L, during);

        assertThat(history.nearest(1L, start.plusMillis(100), start)).isEmpty();
        assertThat(history.nearest(1L, start.plusMillis(600), start)).contains(during);
    }
}
