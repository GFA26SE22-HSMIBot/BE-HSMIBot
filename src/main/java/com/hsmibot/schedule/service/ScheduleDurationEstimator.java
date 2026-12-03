package com.hsmibot.schedule.service;

import com.hsmibot.mission.repository.MissionRepository;
import com.hsmibot.schedule.dto.ScheduleDtos.DurationEstimate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Arrays;

@Component
class ScheduleDurationEstimator {
    private static final int MAX_SAMPLES = 30;
    private static final int MIN_SAMPLES = 10;

    private final MissionRepository missions;
    private final int fallbackSeconds;
    private final int bufferSeconds;

    ScheduleDurationEstimator(MissionRepository missions,
            @Value("${app.schedule.duration-fallback-seconds:600}") int fallbackSeconds,
            @Value("${app.schedule.duration-buffer-seconds:60}") int bufferSeconds) {
        if (fallbackSeconds < 1 || bufferSeconds < 1) {
            throw new IllegalArgumentException("Schedule fallback and buffer must be positive");
        }
        this.missions = missions;
        this.fallbackSeconds = fallbackSeconds;
        this.bufferSeconds = bufferSeconds;
    }

    DurationEstimate estimate(Long robotId, Long workflowId) {
        var samples = missions.recentTimings(robotId, workflowId, PageRequest.of(0, MAX_SAMPLES));
        double[] seconds = samples.stream().mapToDouble(sample -> {
            var duration = Duration.between(sample.getStartedAt(), sample.getCompletedAt());
            return duration.getSeconds() + duration.getNano() / 1_000_000_000.0;
        }).sorted().toArray();
        int count = seconds.length;
        Long p90 = count < MIN_SAMPLES ? null : (long) Math.ceil(seconds[(9 * count + 9) / 10 - 1]);
        Long average = count == 0 ? null : (long) Math.ceil(Arrays.stream(seconds).average().orElseThrow());
        long estimate = p90 == null ? fallbackSeconds : p90;
        return new DurationEstimate(count, average, p90, p90 == null ? "FALLBACK" : "HISTORY",
            bufferSeconds, estimate + bufferSeconds);
    }
}
