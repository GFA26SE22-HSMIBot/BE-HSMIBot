package com.hsmibot.environment;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.Duration;

/**
 * Continuous environment monitoring policy. Hazardous numeric thresholds are never defaulted here:
 * they stay in {@code sensor_threshold} per House, exactly as {@link com.hsmibot.safety.SafetyRules}
 * already requires. These values only control timing and the per-episode notification rate.
 */
@Component
@ConfigurationProperties("app.environment")
@Getter @Setter
public class EnvironmentSettings {
    /** A sample older than this (Backend receive time plus the Robot-reported sample age) is STALE, never NORMAL. */
    private int staleSeconds = 10;
    /** A breach must persist this long before an episode becomes ACTIVE. */
    private Duration debounce = Duration.ofSeconds(5);
    /** An ACTIVE episode must read inside the hysteresis band this long before it is RECOVERED. */
    private Duration recovery = Duration.ofSeconds(10);
    /** Minimum gap between two environment notifications for one House + robot + sensor + anomaly. */
    private Duration cooldown = Duration.ofSeconds(600);
    /** Optional, off by default: a separate alert type for a sensor that stops reporting. */
    private boolean sensorOfflineEnabled = false;
    private Duration sensorOfflineAfter = Duration.ofSeconds(60);
    private Duration sensorOfflineCooldown = Duration.ofHours(1);
    /** Fallback hysteresis when a House row leaves {@code sensor_threshold.hysteresis_value} null. */
    private BigDecimal defaultHysteresis = BigDecimal.ZERO;

    public void validate() {
        if (staleSeconds < 1 || staleSeconds > 600
                || debounce.isNegative() || recovery.isNegative() || cooldown.isNegative()
                || sensorOfflineAfter.isNegative() || sensorOfflineCooldown.isNegative()
                || defaultHysteresis == null || defaultHysteresis.signum() < 0) {
            throw new IllegalStateException("Environment monitoring bounds invalid");
        }
    }
}
