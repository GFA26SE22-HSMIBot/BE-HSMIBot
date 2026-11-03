package com.hsmibot.safety;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * Direction only. Numeric warning and critical values stay in {@code sensor_threshold}
 * and are never defaulted here. {@code GTE} means a higher reading is the hazard
 * (MQ-2 {@code analogRead} forwarded as-is, DHT22 degrees). {@code LTE} is the
 * opposite direction if a later circuit inverts the signal.
 */
@Component
@ConfigurationProperties("app.safety")
public class SafetyRules {
    public enum Comparison { GTE, LTE }

    private String smokeComparison = "GTE";
    private String temperatureComparison = "GTE";

    public String getSmokeComparison() { return smokeComparison; }
    public void setSmokeComparison(String smokeComparison) { this.smokeComparison = smokeComparison; }
    public String getTemperatureComparison() { return temperatureComparison; }
    public void setTemperatureComparison(String temperatureComparison) { this.temperatureComparison = temperatureComparison; }

    public Comparison smoke() { return parse(smokeComparison); }
    public Comparison temperature() { return parse(temperatureComparison); }

    public static Comparison parse(String value) {
        return "LTE".equalsIgnoreCase(value) ? Comparison.LTE : Comparison.GTE;
    }
}
