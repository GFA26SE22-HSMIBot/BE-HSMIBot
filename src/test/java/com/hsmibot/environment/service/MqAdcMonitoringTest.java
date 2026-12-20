package com.hsmibot.environment.service;

import com.hsmibot.alert.engine.AlertEngineResult;
import com.hsmibot.alert.engine.AlertEngineService;
import com.hsmibot.alert.engine.AlertObservation;
import com.hsmibot.alert.service.AlertDistributionService;
import com.hsmibot.environment.EnvironmentSettings;
import com.hsmibot.house.entity.House;
import com.hsmibot.house.service.HouseAccess;
import com.hsmibot.house.service.HousePolicyService;
import com.hsmibot.robot.entity.Robot;
import com.hsmibot.robot.repository.RobotRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

import static com.hsmibot.environment.service.MqAdcMonitoring.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class MqAdcMonitoringTest {
    private static final Instant NOW = Instant.parse("2026-12-20T08:00:00Z");
    private final AlertEngineService engine = mock(AlertEngineService.class);
    private final AlertDistributionService distribution = mock(AlertDistributionService.class);
    private MqAdcMonitoring adc;
    private SingleConnectionDataSource data;

    @AfterEach
    void cleanup() { if (data != null) data.destroy(); }

    @BeforeEach
    @SuppressWarnings("unchecked")
    void fixture() {
        data = new SingleConnectionDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=PostgreSQL", true);
        var jdbc = new JdbcTemplate(data);
        jdbc.execute("CREATE TABLE house (house_id BIGINT PRIMARY KEY)");
        jdbc.execute("CREATE TABLE robot (robot_id BIGINT PRIMARY KEY)");
        jdbc.execute("CREATE TABLE alert (alert_id BIGINT PRIMARY KEY)");
        jdbc.execute("INSERT INTO house VALUES (10)");
        jdbc.execute("INSERT INTO robot VALUES (9)");
        jdbc.execute("INSERT INTO alert VALUES (41)");
        new ResourceDatabasePopulator(new ClassPathResource("db/migration/V91__mq_adc_monitoring.sql")).execute(data);
        var house = new House();
        house.setHouseId(10L);
        var robot = new Robot();
        robot.setRobotId(9L);
        robot.setHouse(house);
        var robots = mock(RobotRepository.class);
        when(robots.lock(9L)).thenReturn(Optional.of(robot));
        when(robots.findByRobotIdAndHouseHouseId(9L, 10L)).thenReturn(Optional.of(robot));
        var provider = mock(ObjectProvider.class);
        when(provider.getObject()).thenReturn(engine);
        adc = new MqAdcMonitoring(JdbcClient.create(data), jdbc, robots, mock(HouseAccess.class), mock(HousePolicyService.class),
                provider, distribution, new EnvironmentSettings(), Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void configuredChannelEscalatesOneAlertAndClearsOnlyAfterRecovery() {
        adc.configure(1L, 10L, Sensor.MQ2, new Policy(true, Direction.RISE, 400, 600, 350, 550));
        when(engine.accept(any())).thenReturn(new AlertEngineResult(41L, "WARNING", true, false, false, false, null, null));
        adc.accept(9L, NOW.minusSeconds(8), 401, 700);
        adc.accept(9L, NOW.minusSeconds(7), 390, 700);
        adc.accept(9L, NOW.minusSeconds(7), 1023, 700); // Duplicate envelope cannot escalate.
        assertThat(adc.readings(1L, 10L, 9L)).extracting(Reading::status).containsExactly("WARNING", "DISABLED");
        adc.accept(9L, NOW.minusSeconds(6), 600, 700);
        adc.accept(9L, NOW.minusSeconds(5), 575, 700);
        assertThat(adc.readings(1L, 10L, 9L).getFirst().status()).isEqualTo("CRITICAL");

        adc.accept(9L, NOW.minusSeconds(4), 550, 700);
        assertThat(adc.readings(1L, 10L, 9L).getFirst().status()).isEqualTo("WARNING");
        adc.accept(9L, NOW.minusSeconds(3), null, 700);
        assertThat(adc.readings(1L, 10L, 9L).getFirst().status()).isEqualTo("UNAVAILABLE");
        verifyNoInteractions(distribution);
        adc.accept(9L, NOW.minusSeconds(2), 350, 700);
        assertThat(adc.readings(1L, 10L, 9L).getFirst().status()).isEqualTo("NORMAL");
        verify(distribution).resolveEnvironmentAlert(eq(41L), any());
        var observation = ArgumentCaptor.forClass(AlertObservation.class);
        verify(engine).updateGasAlert(eq(41L), observation.capture());
        assertThat(observation.getValue().unit()).isEqualTo("ADC");
        verify(engine).accept(any());
        assertThat(adc.history(1L, 10L, 9L, Sensor.MQ2)).extracting(HistoryPoint::adc)
                .containsExactly(350, 550, 600, 401);
    }

    @Test
    void rawUnitsAreDirectionAwareAndOldPacketsDoNotCreateAlerts() {
        var policy = new Policy(true, Direction.FALL, 400, 200, 450, 250);
        assertThat(policy.valid()).isTrue();
        assertThat(policy.evaluate(Level.NORMAL, 400)).isEqualTo(Level.WARNING);
        assertThat(policy.evaluate(Level.WARNING, 200)).isEqualTo(Level.CRITICAL);
        assertThat(policy.evaluate(Level.CRITICAL, 249)).isEqualTo(Level.CRITICAL);
        assertThat(policy.evaluate(Level.CRITICAL, 250)).isEqualTo(Level.WARNING);
        assertThat(policy.evaluate(Level.WARNING, 449)).isEqualTo(Level.WARNING);
        assertThat(policy.evaluate(Level.WARNING, 450)).isEqualTo(Level.NORMAL);
        adc.configure(1L, 10L, Sensor.MQ135, policy);
        adc.accept(9L, NOW.minusSeconds(20), 10, 10);
        assertThat(adc.readings(1L, 10L, 9L)).extracting(Reading::status)
                .containsExactly("UNAVAILABLE", "UNAVAILABLE");
        verifyNoInteractions(engine, distribution);
    }
}
