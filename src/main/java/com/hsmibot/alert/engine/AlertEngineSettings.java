package com.hsmibot.alert.engine;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Duration;

@Component
public class AlertEngineSettings {
    private final boolean enabled;
    private final Duration correlationWindow;
    private final Duration sensorMaxAge;
    private final Duration poseMaxAge;
    private final Duration maxPoseInterpolationGap;
    private final double correlationDistanceM;
    private final int poseHistoryCapacity;
    private final Duration poseHistoryRetention;
    @Value("${app.alert.engine.zone-history-retention:PT120S}")
    private Duration zoneHistoryRetention = Duration.ofSeconds(120);
    @Value("${app.alert.engine.zone-boundary-tolerance-m:0.05}")
    private double zoneBoundaryToleranceM = 0.05;
    @Value("${app.alert.engine.zone-confirmation-time:PT0.5S}")
    private Duration zoneConfirmationTime = Duration.ofMillis(500);

    public AlertEngineSettings(
            @Value("${app.alert.engine.enabled:true}") boolean enabled,
            @Value("${app.alert.engine.correlation-window:PT120S}") Duration correlationWindow,
            @Value("${app.alert.engine.sensor-max-age:PT30S}") Duration sensorMaxAge,
            @Value("${app.alert.engine.pose-max-age:PT5S}") Duration poseMaxAge,
            @Value("${app.alert.engine.max-pose-interpolation-gap:PT2S}") Duration maxPoseInterpolationGap,
            @Value("${app.alert.engine.correlation-distance-m:2.0}") double correlationDistanceM,
            @Value("${app.alert.engine.pose-history-capacity:256}") int poseHistoryCapacity,
            @Value("${app.alert.engine.pose-history-retention:PT60S}") Duration poseHistoryRetention) {
        this.enabled = enabled;
        this.correlationWindow = correlationWindow == null ? Duration.ofSeconds(120) : correlationWindow;
        this.sensorMaxAge = sensorMaxAge == null ? Duration.ofSeconds(30) : sensorMaxAge;
        this.poseMaxAge = poseMaxAge == null ? Duration.ofSeconds(5) : poseMaxAge;
        this.maxPoseInterpolationGap = maxPoseInterpolationGap == null ? Duration.ofSeconds(2) : maxPoseInterpolationGap;
        this.correlationDistanceM = correlationDistanceM <= 0 ? 2.0 : correlationDistanceM;
        this.poseHistoryCapacity = poseHistoryCapacity <= 0 ? 256 : poseHistoryCapacity;
        this.poseHistoryRetention = poseHistoryRetention == null ? Duration.ofSeconds(60) : poseHistoryRetention;
    }

    public boolean isEnabled() { return enabled; }
    public Duration getCorrelationWindow() { return correlationWindow; }
    public Duration getSensorMaxAge() { return sensorMaxAge; }
    public Duration getPoseMaxAge() { return poseMaxAge; }
    public Duration getMaxPoseInterpolationGap() { return maxPoseInterpolationGap; }
    public double getCorrelationDistanceM() { return correlationDistanceM; }
    public int getPoseHistoryCapacity() { return poseHistoryCapacity; }
    public Duration getPoseHistoryRetention() { return poseHistoryRetention; }
    public Duration getZoneHistoryRetention() { return zoneHistoryRetention; }
    public double getZoneBoundaryToleranceM() { return zoneBoundaryToleranceM; }
    public Duration getZoneConfirmationTime() { return zoneConfirmationTime; }
}
