package com.hsmibot.environment.service;

import com.hsmibot.alert.engine.AlertCategory;
import com.hsmibot.alert.engine.AlertEngineService;
import com.hsmibot.alert.engine.AlertObservation;
import com.hsmibot.alert.engine.AlertSourceType;
import com.hsmibot.alert.service.AlertDistributionService;
import com.hsmibot.environment.EnvironmentSettings;
import com.hsmibot.environment.entity.EnvironmentEpisode;
import com.hsmibot.environment.repository.EnvironmentEpisodeRepository;
import com.hsmibot.house.entity.SensorThreshold;
import com.hsmibot.house.repository.SensorThresholdRepository;
import com.hsmibot.robot.entity.Robot;
import com.hsmibot.robot.repository.RobotRepository;
import com.hsmibot.safety.SafetyRules;
import com.hsmibot.safety.service.SafetyEvaluationService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

/**
 * Continuous environment monitoring, independent of Mission and Workflow. It judges the latest
 * telemetry sample only: no sample is stored, nothing here dispatches a command or touches a
 * MissionStep. The state machine is NORMAL -> PENDING -> ACTIVE -> RECOVERED, one episode per
 * House + robot + metric + anomaly type, and its cooldown lives in the database so a restart
 * cannot turn into a notification storm.
 *
 * <p>A metric with no enabled {@code sensor_threshold} row of the right unit is never judged: raw
 * readings stay visible in the robot status, but no hazardous value is ever assumed here.
 */
@Service
public class EnvironmentMonitoringService {
    public static final String LIVE = "LIVE";
    public static final String STALE = "STALE";
    public static final String UNAVAILABLE = "UNAVAILABLE";
    public static final String SENSOR_OFFLINE = "ENVIRONMENT_SENSOR_OFFLINE";

    /** Metric -> the unit its threshold must declare, the hazard direction and the anomaly it raises. */
    private static final Map<String, Metric> METRICS = Map.ofEntries(
            Map.entry("SMOKE", new Metric("ADC_COUNT", "SMOKE_DETECTED", "Phát hiện khói", "ADC")),
            Map.entry("AIR_QUALITY", new Metric("ADC_COUNT", "AIR_QUALITY_POOR", "Chất lượng không khí xấu", "ADC")),
            // PPM metrics are separate from ADC: never reuse ADC_COUNT thresholds for ppm values.
            Map.entry("SMOKE_PPM", new Metric("PPM", "SMOKE_PPM_HIGH", "Khí MQ-2 (ppm ước tính) cao", "ppm")),
            Map.entry("AIR_QUALITY_PPM", new Metric("PPM", "AIR_QUALITY_PPM_HIGH", "Khí MQ-135 (ppm ước tính) cao", "ppm")),
            Map.entry("TEMPERATURE", new Metric("CELSIUS", "TEMPERATURE_HIGH", "Nhiệt độ cao", "°C")),
            Map.entry("HUMIDITY", new Metric("PERCENT", "HUMIDITY_HIGH", "Độ ẩm cao", "%")));

    private record Metric(String unit, String anomaly, String title, String display) {}

    /** One classified sensor value from the latest telemetry sample. */
    public record Reading(String metric, String status, BigDecimal value) {
        public boolean live() { return LIVE.equals(status); }
    }

    private static final Logger log = LoggerFactory.getLogger(EnvironmentMonitoringService.class);
    private final EnvironmentEpisodeRepository episodes;
    private final SensorThresholdRepository thresholds;
    private final RobotRepository robots;
    private final AlertDistributionService alerts;
    private final EnvironmentSettings settings;
    private final SafetyRules rules;
    /** ObjectProvider breaks AlertEngine → ZoneResolver → ActiveMaps → Telemetry → Env → AlertEngine. */
    private final ObjectProvider<AlertEngineService> alertEngine;

    public EnvironmentMonitoringService(EnvironmentEpisodeRepository episodes, SensorThresholdRepository thresholds,
            RobotRepository robots, AlertDistributionService alerts, EnvironmentSettings settings, SafetyRules rules,
            ObjectProvider<AlertEngineService> alertEngine) {
        this.episodes = episodes; this.thresholds = thresholds; this.robots = robots;
        this.alerts = alerts; this.settings = settings; this.rules = rules;
        this.alertEngine = alertEngine;
    }

    private AlertEngineService engine() {
        return alertEngine.getIfAvailable();
    }

    /**
     * Judges one classified sample. {@code now} is the Backend clock, so callers in tests can advance
     * debounce, recovery and cooldown windows without sleeping.
     */
    @Transactional
    public void evaluate(Long robotId, List<Reading> readings, Instant now) {
        if (robotId == null || readings == null || readings.isEmpty()) return;
        Robot robot = robots.findById(robotId).filter(r -> r.getHouse() != null).orElse(null);
        if (robot == null) return;
        Long houseId = robot.getHouse().getHouseId();
        for (Reading reading : readings) {
            Metric metric = METRICS.get(reading.metric());
            if (metric == null) continue;
            try {
                threshold(houseId, reading, metric, robot, now);
                offline(houseId, reading, robot, now);
            } catch (RuntimeException e) {
                log.warn("Environment evaluation skipped for {} ({})", reading.metric(), e.getClass().getSimpleName());
            }
        }
    }

    private void threshold(Long houseId, Reading reading, Metric metric, Robot robot, Instant now) {
        SensorThreshold stored = thresholds.findByHouseHouseIdAndMetric(houseId, reading.metric()).orElse(null);
        boolean configured = stored != null && Boolean.TRUE.equals(stored.getEnabled())
                && metric.unit().equals(stored.getUnit())
                && stored.getWarningValue() != null && stored.getCriticalValue() != null;
        // Unconfigured metrics are displayed, never judged, and never leave a stale episode behind.
        if (!configured) return;
        var episode = episodes.findByHouseHouseIdAndRobotRobotIdAndMetricAndAnomalyType(
                houseId, robot.getRobotId(), reading.metric(), metric.anomaly()).orElse(null);
        SafetyRules.Comparison direction = direction(reading.metric());
        boolean usable = reading.live() && reading.value() != null;
        Boolean breach = usable ? SafetyEvaluationService.hits(reading.value(), stored.getWarningValue(), direction) : null;
        Boolean cleared = usable ? !SafetyEvaluationService.hits(reading.value(),
                band(stored, direction), direction) : null;
        String state = episode == null ? EnvironmentEpisode.NORMAL : episode.getState();

        if (breach == null) {
            // STALE, UNAVAILABLE or invalid data neither raises nor confirms recovery.
            if (EnvironmentEpisode.PENDING.equals(state)) {
                // The debounce window only counts an unbroken run of real measurements, so losing
                // the chain sends the episode back to NORMAL instead of banking the elapsed time.
                episode.setState(EnvironmentEpisode.NORMAL);
                episode.setFirstBreachAt(null);
                save(episode, now);
            } else if (EnvironmentEpisode.ACTIVE.equals(state) && episode.getRecoverySince() != null) {
                // An ACTIVE episode only loses the recovery progress it accumulated from real
                // measurements; it stays ACTIVE, because silence is not evidence of safety.
                episode.setRecoverySince(null);
                save(episode, now);
            }
            return;
        }

        // Read the previous observation before this one overwrites it, then record that a real
        // measurement was seen now. Only valid observations advance this mark.
        var previousObservation = episode == null ? null : episode.getLastObservedAt();
        if (episode != null) episode.setLastObservedAt(stamp(now));

        if (EnvironmentEpisode.NORMAL.equals(state) || EnvironmentEpisode.RECOVERED.equals(state)) {
            if (!breach) { if (episode != null && episode.getFirstBreachAt() != null) { episode.setFirstBreachAt(null); save(episode, now); } return; }
            episode = episode == null ? created(robot, reading.metric(), metric.anomaly()) : episode;
            episode.setState(EnvironmentEpisode.PENDING);
            episode.setFirstBreachAt(stamp(now));
            episode.setLastObservedAt(stamp(now));
            episode.setRecoverySince(null); episode.setClosedAt(null); episode.setActivatedAt(null);
            episode.setLastValue(reading.value());
            episode.setSeverity(severity(reading.value(), stored, direction));
            save(episode, now);
            return;
        }
        if (EnvironmentEpisode.PENDING.equals(state)) {
            episode.setLastValue(reading.value());
            if (!breach) {
                episode.setState(EnvironmentEpisode.NORMAL); episode.setFirstBreachAt(null);
                save(episode, now);
                return;
            }
            episode.setSeverity(severity(reading.value(), stored, direction));
            // A gap between two valid observations breaks the chain just as a stale sample does.
            // This is what a Backend restart inside a PENDING window looks like: the row survives,
            // but nothing observed the sensor meanwhile, so the window restarts from this sample.
            if (gap(previousObservation, now)) {
                episode.setFirstBreachAt(stamp(now));
                save(episode, now);
                return;
            }
            if (instant(episode.getFirstBreachAt()).plus(settings.getDebounce()).isAfter(now)) { save(episode, now); return; }
            activate(episode, robot, reading, metric, stored, now);
            return;
        }
        if (EnvironmentEpisode.ACTIVE.equals(state)) {
            episode.setLastValue(reading.value());
            // Severity may rise or fall during an episode; it is deliberately not part of any
            // cooldown key, so a severity change cannot buy an extra notification.
            episode.setSeverity(severity(reading.value(), stored, direction));
            if (breach || !cleared) {
                episode.setRecoverySince(null);
                // Even while the episode notification cooldown is active, feed smoke/temperature into
                // the Alert Engine so an OPEN FIRE_SAFETY incident can escalate (TC52).
                AlertEngineService eng = engine();
                if (breach && eng != null && eng.enabled()
                        && ("SMOKE".equals(reading.metric()) || "SMOKE_PPM".equals(reading.metric())
                        || "TEMPERATURE".equals(reading.metric()))) {
                    feedActiveSensorEvidence(robot, reading, metric, stored, episode, now);
                }
                save(episode, now);
                return;
            }
            if (episode.getRecoverySince() == null) { episode.setRecoverySince(stamp(now)); save(episode, now); return; }
            if (instant(episode.getRecoverySince()).plus(settings.getRecovery()).isAfter(now)) { save(episode, now); return; }
            episode.setState(EnvironmentEpisode.RECOVERED);
            episode.setClosedAt(stamp(now));
            episode.setRecoverySince(null);
            episode.setFirstBreachAt(null);
            alerts.resolveEnvironmentAlert(episode.getAlertId(), stamp(now));
            save(episode, now);
        }
    }

    private void activate(EnvironmentEpisode episode, Robot robot, Reading reading, Metric metric,
                          SensorThreshold stored, Instant now) {
        episode.setState(EnvironmentEpisode.ACTIVE);
        episode.setActivatedAt(stamp(now));
        episode.setRecoverySince(null);
        episode.setEpisodeSeq(episode.getEpisodeSeq() == null ? 1 : episode.getEpisodeSeq() + 1);
        boolean cooled = episode.getLastNotifiedAt() != null
                && instant(episode.getLastNotifiedAt()).plus(settings.getCooldown()).isAfter(now);
        if (!cooled) {
            String message = metric.title() + ": " + reading.value() + " " + metric.display()
                    + " vượt ngưỡng " + stored.getWarningValue() + " " + metric.display()
                    + " liên tục quá " + settings.getDebounce().toSeconds() + " giây.";
            Long alertId = dispatchSensorAlert(robot, reading, metric, stored, episode, message, now);
            episode.setAlertId(alertId);
            // Never burn the cooldown when no Alert row was created (AlertEngine skip/stale/null).
            if (alertId != null) episode.setLastNotifiedAt(stamp(now));
        }
        save(episode, now);
    }

    private Long dispatchSensorAlert(Robot robot, Reading reading, Metric metric, SensorThreshold stored,
                                     EnvironmentEpisode episode, String message, Instant now) {
        AlertEngineService eng = engine();
        if (eng != null && eng.enabled()) {
            Long alertId = feedEngine(eng, robot, reading, metric, stored, episode, message, dedupeKey(episode));
            if (alertId != null) return alertId;
            log.warn("AlertEngine produced no alert for {}/{}; falling back to direct distribution",
                    reading.metric(), metric.anomaly());
        }
        var dispatch = alerts.distributeEnvironmentAlert(robot, metric.anomaly(), episode.getSeverity(),
                metric.title(), message, dedupeKey(episode), cooldownKey(episode),
                stamp(now), stamp(now.plus(settings.getCooldown())));
        return dispatch.alertId();
    }

    /** Throttled evidence feed for ACTIVE episodes — unique observation keys, no notification spam. */
    private void feedActiveSensorEvidence(Robot robot, Reading reading, Metric metric, SensorThreshold stored,
                                          EnvironmentEpisode episode, Instant now) {
        String obsKey = dedupeKey(episode) + ":t:" + (now.getEpochSecond() / 10);
        String message = metric.title() + ": " + reading.value() + " " + metric.display()
                + " vẫn vượt ngưỡng " + stored.getWarningValue() + " " + metric.display() + ".";
        Long alertId = feedEngine(robot, reading, metric, stored, episode, message, obsKey);
        if (alertId != null) episode.setAlertId(alertId);
    }

    private Long feedEngine(Robot robot, Reading reading, Metric metric, SensorThreshold stored,
                            EnvironmentEpisode episode, String message, String observationKey) {
        AlertEngineService eng = engine();
        if (eng == null || !eng.enabled()) return null;
        return feedEngine(eng, robot, reading, metric, stored, episode, message, observationKey);
    }

    /**
     * Alert Engine freshness ({@code sensor-max-age}) is wall-clock. Episode debounce/recovery keep
     * using the injectable {@code now} from {@link #evaluate}; mixing that frozen instant into
     * {@link AlertObservation#observedAt()} makes every FIRE_SAFETY sensor sample look stale and
     * returns a null alertId while the episode still goes ACTIVE.
     */
    private Long feedEngine(AlertEngineService eng, Robot robot, Reading reading, Metric metric, SensorThreshold stored,
                            EnvironmentEpisode episode, String message, String observationKey) {
        AlertSourceType source = switch (reading.metric()) {
            case "SMOKE", "SMOKE_PPM" -> AlertSourceType.SMOKE_SENSOR;
            case "TEMPERATURE" -> AlertSourceType.TEMPERATURE_SENSOR;
            case "HUMIDITY" -> AlertSourceType.HUMIDITY_SENSOR;
            default -> AlertSourceType.ENVIRONMENT_SENSOR;
        };
        AlertCategory category = (source == AlertSourceType.SMOKE_SENSOR || source == AlertSourceType.TEMPERATURE_SENSOR)
                ? AlertCategory.FIRE_SAFETY : AlertCategory.ENVIRONMENTAL;
        Instant observedAt = Instant.now();
        var result = eng.accept(new AlertObservation(
                category, source, robot.getRobotId(), robot.getHouse().getHouseId(),
                observationKey, observedAt, metric.anomaly(), metric.title(), message,
                null, reading.value(), metric.unit(), stored.getWarningValue(),
                List.of(), cooldownKey(episode), observedAt.plus(settings.getCooldown()),
                episode.getSeverity()));
        return result.alertId();
    }

    /**
     * Optional and off by default. A sensor that stops reporting is its own alert type with its own,
     * much longer cooldown, so it can never share or exhaust the hazardous-reading rate limit.
     */
    private void offline(Long houseId, Reading reading, Robot robot, Instant now) {
        if (!settings.isSensorOfflineEnabled()) return;
        var episode = episodes.findByHouseHouseIdAndRobotRobotIdAndMetricAndAnomalyType(
                houseId, robot.getRobotId(), reading.metric(), SENSOR_OFFLINE).orElse(null);
        if (reading.live()) {
            if (episode != null && !EnvironmentEpisode.NORMAL.equals(episode.getState())) {
                episode.setState(EnvironmentEpisode.NORMAL);
                episode.setFirstBreachAt(null); episode.setClosedAt(stamp(now));
                alerts.resolveEnvironmentAlert(episode.getAlertId(), stamp(now));
                save(episode, now);
            }
            return;
        }
        episode = episode == null ? created(robot, reading.metric(), SENSOR_OFFLINE) : episode;
        if (EnvironmentEpisode.ACTIVE.equals(episode.getState())) return;
        if (episode.getFirstBreachAt() == null) {
            episode.setState(EnvironmentEpisode.PENDING);
            episode.setFirstBreachAt(stamp(now));
            save(episode, now);
            return;
        }
        if (instant(episode.getFirstBreachAt()).plus(settings.getSensorOfflineAfter()).isAfter(now)) return;
        episode.setState(EnvironmentEpisode.ACTIVE);
        episode.setActivatedAt(stamp(now));
        episode.setSeverity("MEDIUM");
        episode.setEpisodeSeq(episode.getEpisodeSeq() == null ? 1 : episode.getEpisodeSeq() + 1);
        boolean cooled = episode.getLastNotifiedAt() != null
                && instant(episode.getLastNotifiedAt()).plus(settings.getSensorOfflineCooldown()).isAfter(now);
        if (!cooled) {
            var dispatch = alerts.distributeEnvironmentAlert(robot, SENSOR_OFFLINE, "MEDIUM",
                    "Cảm biến môi trường mất tín hiệu",
                    "Cảm biến " + reading.metric() + " đang ở trạng thái " + reading.status()
                            + " quá " + settings.getSensorOfflineAfter().toSeconds() + " giây.",
                    dedupeKey(episode), cooldownKey(episode), stamp(now), stamp(now.plus(settings.getSensorOfflineCooldown())));
            episode.setAlertId(dispatch.alertId());
            episode.setLastNotifiedAt(stamp(now));
        }
        save(episode, now);
    }

    /** Current episode state for a House robot; display only, never an execution authority. */
    @Transactional(readOnly = true)
    public List<EnvironmentEpisode> episodes(Long houseId, Long robotId) {
        return episodes.findByHouseHouseIdAndRobotRobotIdOrderByMetric(houseId, robotId);
    }

    private EnvironmentEpisode created(Robot robot, String metric, String anomaly) {
        var episode = new EnvironmentEpisode();
        episode.setHouse(robot.getHouse()); episode.setRobot(robot);
        episode.setMetric(metric); episode.setAnomalyType(anomaly);
        episode.setState(EnvironmentEpisode.NORMAL); episode.setEpisodeSeq(0L);
        return episode;
    }

    private void save(EnvironmentEpisode episode, Instant now) {
        episode.setUpdatedAt(stamp(now));
        episodes.save(episode);
    }

    /** Stable per episode occurrence: one Alert row per activation, never one per sample. */
    private static String dedupeKey(EnvironmentEpisode e) {
        return "environment:" + e.getHouse().getHouseId() + ":" + e.getRobot().getRobotId() + ":"
                + e.getMetric() + ":" + e.getAnomalyType() + ":" + e.getEpisodeSeq();
    }
    /** House + robot + sensor + anomaly only: severity is excluded on purpose. */
    private static String cooldownKey(EnvironmentEpisode e) {
        return "environment|" + e.getHouse().getHouseId() + "|" + e.getRobot().getRobotId() + "|"
                + e.getMetric() + "|" + e.getAnomalyType();
    }

    private BigDecimal band(SensorThreshold stored, SafetyRules.Comparison direction) {
        BigDecimal hysteresis = stored.getHysteresisValue() == null ? settings.getDefaultHysteresis() : stored.getHysteresisValue();
        if (hysteresis == null || hysteresis.signum() <= 0) return stored.getWarningValue();
        return direction == SafetyRules.Comparison.LTE
                ? stored.getWarningValue().add(hysteresis)
                : stored.getWarningValue().subtract(hysteresis);
    }

    private String severity(BigDecimal value, SensorThreshold stored, SafetyRules.Comparison direction) {
        return SafetyEvaluationService.hits(value, stored.getCriticalValue(), direction) ? "CRITICAL" : "HIGH";
    }

    private SafetyRules.Comparison direction(String metric) {
        return switch (metric) {
            case "TEMPERATURE" -> rules.temperature();
            // MQ-2 and MQ-135 both forward a raw ADC count whose hazard direction is the smoke one.
            default -> rules.smoke();
        };
    }

    /** Settings use Duration; the episode row keeps UTC LocalDateTime like every other audit column. */
    /**
     * Two valid observations further apart than the stale window cannot be one continuous chain:
     * a sample that old would not be LIVE in the first place. A first-ever observation is no gap.
     */
    private boolean gap(LocalDateTime previous, Instant now) {
        return previous != null && instant(previous).plusSeconds(settings.getStaleSeconds()).isBefore(now);
    }
    private static LocalDateTime stamp(Instant now) { return LocalDateTime.ofInstant(now, ZoneOffset.UTC); }
    private static Instant instant(LocalDateTime value) { return value.toInstant(ZoneOffset.UTC); }
}
