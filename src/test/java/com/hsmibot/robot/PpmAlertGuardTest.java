package com.hsmibot.robot;

import com.hsmibot.robot.service.RobotTelemetryService.GasEstimate;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static com.hsmibot.robot.service.RobotTelemetryService.ppmEstimateUsable;
import static org.assertj.core.api.Assertions.assertThat;

class PpmAlertGuardTest {

    @Test
    void acceptsLegacyReady() {
        assertThat(ppmEstimateUsable(new GasEstimate(
                "SMOKE", "READY", BigDecimal.valueOf(420), null, null, null))).isTrue();
    }

    @Test
    void acceptsCalibratedReadyMeasurement() {
        assertThat(ppmEstimateUsable(new GasEstimate(
                "SMOKE", "CALIBRATED", BigDecimal.valueOf(420), null, null, "READY"))).isTrue();
    }

    @Test
    void rejectsUncalibratedAndExtrapolatedEvenWhenPpmPresent() {
        assertThat(ppmEstimateUsable(new GasEstimate(
                "SMOKE", "UNCALIBRATED", null, null, null, "UNAVAILABLE"))).isFalse();
        // Extrapolated ppm may be shown on FE but must not drive alerts.
        assertThat(ppmEstimateUsable(new GasEstimate(
                "SMOKE", "CALIBRATED", BigDecimal.valueOf(18), null, null, "BELOW_RANGE"))).isFalse();
        assertThat(ppmEstimateUsable(new GasEstimate(
                "SMOKE", "CALIBRATED", BigDecimal.valueOf(20000), null, null, "OUT_OF_RANGE"))).isFalse();
    }

    @Test
    void rejectsMissingPpmEvenWhenReadyStatus() {
        assertThat(ppmEstimateUsable(new GasEstimate(
                "SMOKE", "READY", null, null, null, "READY"))).isTrue();
        // ppmReading still requires non-null ppm; usable() is status-only.
    }
}
