package com.hsmibot.environment;

import com.hsmibot.account.entity.Account;
import com.hsmibot.account.entity.AccountStatus;
import com.hsmibot.account.repository.AccountRepository;
import com.hsmibot.alert.repository.AlertRepository;
import com.hsmibot.environment.entity.EnvironmentEpisode;
import com.hsmibot.environment.repository.EnvironmentEpisodeRepository;
import com.hsmibot.environment.service.EnvironmentMonitoringService;
import com.hsmibot.environment.service.EnvironmentMonitoringService.Reading;
import com.hsmibot.house.entity.House;
import com.hsmibot.house.entity.HouseMember;
import com.hsmibot.house.entity.MemberRole;
import com.hsmibot.house.entity.MemberStatus;
import com.hsmibot.house.entity.SensorThreshold;
import com.hsmibot.house.repository.HouseMemberRepository;
import com.hsmibot.house.repository.HouseRepository;
import com.hsmibot.house.repository.SensorThresholdRepository;
import com.hsmibot.robot.entity.Robot;
import com.hsmibot.robot.repository.RobotRepository;
import com.hsmibot.workflow.mqtt.MqttWire;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Production enables Alert Engine; the shared env suite turns it off. These cases keep the engine
 * on and prove FIRE_SAFETY / ENVIRONMENTAL sensor activations still create Alert rows even when
 * episode debounce advances on a frozen injectable clock (the historical stale-observation bug).
 */
@SpringBootTest(properties = {
        "app.robot.mqtt.enabled=false",
        "app.schedule.enabled=false",
        "app.auth.allow-account-header=false",
        "app.alert.engine.enabled=true"
})
@ActiveProfiles("test")
class EnvAlertEngineLiveClockTest {
    @Autowired AccountRepository accounts;
    @Autowired HouseRepository houses;
    @Autowired HouseMemberRepository members;
    @Autowired RobotRepository robots;
    @Autowired SensorThresholdRepository thresholds;
    @Autowired EnvironmentEpisodeRepository episodes;
    @Autowired AlertRepository alerts;
    @Autowired EnvironmentMonitoringService monitoring;
    @Autowired EnvironmentSettings settings;
    @Autowired PlatformTransactionManager manager;
    @MockitoBean MqttWire wire;
    @MockitoBean com.hsmibot.media.service.MediaUploadRecovery uploadRecovery;

    Long house;
    Long robot;
    final Instant t0 = Instant.parse("2026-11-08T03:00:00Z");

    @BeforeEach
    void fixture() {
        new TransactionTemplate(manager).executeWithoutResult(tx -> {
            var a = new Account();
            a.setEmail(UUID.randomUUID() + "@example.com");
            a.setFullName("Owner");
            a.setStatus(AccountStatus.ACTIVE);
            a.setEmailVerifiedAt(Instant.now());
            accounts.saveAndFlush(a);
            var h = new House();
            h.setOwnerAccount(a);
            h.setHouseName("H");
            h.setStatus("ACTIVE");
            house = houses.saveAndFlush(h).getHouseId();
            var m = new HouseMember();
            m.setHouse(h);
            m.setAccount(a);
            m.setRole(MemberRole.OWNER);
            m.setStatus(MemberStatus.ACTIVE);
            m.setDisplayName("O");
            members.save(m);
            var r = new Robot();
            r.setHouse(h);
            r.setStatus("OFFLINE");
            r.setSerialNumber(UUID.randomUUID().toString());
            robot = robots.saveAndFlush(r).getRobotId();
            saveThreshold(h, "TEMPERATURE", "CELSIUS", "DHT22", "30", "60");
            saveThreshold(h, "AIR_QUALITY_PPM", "PPM", "MQ135", "1000", "2000");
        });
        settings.setDebounce(Duration.ofSeconds(5));
        settings.setRecovery(Duration.ofSeconds(10));
        settings.setCooldown(Duration.ofSeconds(600));
        settings.setDefaultHysteresis(BigDecimal.ZERO);
    }

    private void saveThreshold(House h, String metric, String unit, String sensor, String warn, String crit) {
        var t = new SensorThreshold();
        t.setHouse(h);
        t.setMetric(metric);
        t.setUnit(unit);
        t.setSensorType(sensor);
        t.setWarningValue(new BigDecimal(warn));
        t.setCriticalValue(new BigDecimal(crit));
        t.setEnabled(true);
        thresholds.saveAndFlush(t);
    }

    @Test
    void temperatureActivationWithFrozenDebounceClockStillCreatesFireAlert() {
        monitoring.evaluate(robot, List.of(new Reading("TEMPERATURE", "LIVE", new BigDecimal("40"))), t0);
        monitoring.evaluate(robot, List.of(new Reading("TEMPERATURE", "LIVE", new BigDecimal("40"))), t0.plusSeconds(5));
        var ep = episodes.findByHouseHouseIdAndRobotRobotIdAndMetricAndAnomalyType(
                house, robot, "TEMPERATURE", "TEMPERATURE_HIGH").orElseThrow();
        assertThat(ep.getState()).isEqualTo(EnvironmentEpisode.ACTIVE);
        assertThat(ep.getAlertId()).isNotNull();
        assertThat(ep.getLastNotifiedAt()).isNotNull();
        assertThat(alerts.findById(ep.getAlertId())).isPresent().get()
                .extracting(a -> a.getAlertType(), a -> a.getCategory())
                .containsExactly("TEMPERATURE_HIGH", "FIRE_SAFETY");
    }

    @Test
    void airQualityPpmActivationCreatesEnvironmentalAlert() {
        monitoring.evaluate(robot, List.of(new Reading("AIR_QUALITY_PPM", "LIVE", new BigDecimal("2000"), t0)), t0);
        var next = t0.plusSeconds(5);
        monitoring.evaluate(robot, List.of(new Reading("AIR_QUALITY_PPM", "LIVE", new BigDecimal("2000"), next)), next);
        var ep = episodes.findByHouseHouseIdAndRobotRobotIdAndMetricAndAnomalyType(
                house, robot, "AIR_QUALITY_PPM", "AIR_QUALITY_WARNING").orElseThrow();
        assertThat(ep.getState()).isEqualTo(EnvironmentEpisode.ACTIVE);
        assertThat(ep.getAlertId()).isNotNull();
        assertThat(alerts.findById(ep.getAlertId())).isPresent().get()
                .extracting(a -> a.getAlertType(), a -> a.getCategory(), a -> a.getSeverity())
                .containsExactly("AIR_QUALITY_WARNING", "ENVIRONMENTAL", "WARNING");
    }
}
