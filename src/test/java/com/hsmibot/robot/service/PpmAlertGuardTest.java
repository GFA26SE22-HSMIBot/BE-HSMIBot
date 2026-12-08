package com.hsmibot.robot.service;

import com.hsmibot.environment.service.EnvironmentMonitoringService;
import com.hsmibot.robot.service.RobotTelemetryService.Environment;
import com.hsmibot.robot.service.RobotTelemetryService.GasEstimate;
import com.hsmibot.robot.service.RobotTelemetryService.Reading;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

class PpmAlertGuardTest {

    @Test
    void onlyRawMqSignalsDriveAlertsEvenWithLegacyReadyPpm() {
        var snapshot = new Environment(Instant.EPOCH, 200,
                new Reading("LIVE", BigDecimal.valueOf(199), "ADC_COUNT", "SMOKE", 200L),
                new Reading("LIVE", BigDecimal.valueOf(178), "ADC_COUNT", "AIR_QUALITY", 200L),
                new Reading("LIVE", BigDecimal.valueOf(26), "CELSIUS", "TEMPERATURE", 200L),
                new Reading("LIVE", BigDecimal.valueOf(61), "PERCENT", "HUMIDITY", 200L),
                new GasEstimate("SMOKE", "READY", BigDecimal.valueOf(420), null, null, null),
                new GasEstimate("CO2_EQ", "CALIBRATED", BigDecimal.valueOf(2500), null, null, "READY"));

        assertThat(RobotTelemetryService.environmentReadings(snapshot))
                .extracting(EnvironmentMonitoringService.Reading::metric, EnvironmentMonitoringService.Reading::value)
                .containsExactly(tuple("SMOKE", BigDecimal.valueOf(199)), tuple("AIR_QUALITY", BigDecimal.valueOf(178)),
                        tuple("TEMPERATURE", BigDecimal.valueOf(26)), tuple("HUMIDITY", BigDecimal.valueOf(61)));
    }
}
