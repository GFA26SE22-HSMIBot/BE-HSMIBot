package com.hsmibot.environment.service;

import com.hsmibot.alert.engine.AlertCategory;
import com.hsmibot.alert.engine.AlertEngineService;
import com.hsmibot.alert.engine.AlertObservation;
import com.hsmibot.alert.engine.AlertSourceType;
import com.hsmibot.alert.engine.FireSeverityMatrix;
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
import java.util.function.Function;
import java.util.stream.Collectors;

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
    public static final String SATURATED = "SATURATED";
    public static final String SENSOR_OFFLINE = "ENVIRONMENT_SENSOR_OFFLINE";
    private static final String SENSOR_SATURATED = "ENVIRONMENT_SENSOR_SATURATED";
    private static final String LPG_PPM = "LPG_PPM";
    private static final String AIR_QUALITY_PPM = "AIR_QUALITY_PPM";

    /** Metric -> the unit its threshold must declare, the hazard direction and the anomaly it raises. */
    private static final Map<String, Metric> METRICS = Map.ofEntries(
            Map.entry("SMOKE", new Metric("ADC_COUNT", "SMOKE_DETECTED", "Phát hiện khói", "ADC")),
            Map.entry("AIR_QUALITY", new Metric("ADC_COUNT", "AIR_QUALITY_POOR", "Chất lượng không khí xấu", "ADC")),
            // PPM metrics are separate from ADC: never reuse ADC_COUNT thresholds for ppm values.
            Map.entry(LPG_PPM, new Metric("PPM", "GAS", "Nồng độ LPG ước tính cao", "ppm")),
            Map.entry(AIR_QUALITY_PPM, new Metric("PPM", "AIR_QUALITY", "Chỉ số CO₂ tương đương cao", "ppm")),
            Map.entry("TEMPERATURE", new Metric("CELSIUS", "TEMPERATURE_HIGH", "Nhiệt độ cao", "°C")),
            Map.entry("HUMIDITY", new Metric("PERCENT", "HUMIDITY_HIGH", "Độ ẩm cao", "%")));

    private record Metric(String unit, String anomaly, String title, String display) {}

    /** One classified sensor value from the latest telemetry sample. */
    public record Reading(String metric, String status, BigDecimal value, Instant sampledAt) {
        public Reading(String metric, String status, BigDecimal value) { this(metric, status, value, null); }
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
        var configured = thresholds.findByHouseHouseIdOrderByMetric(houseId).stream()
                .filter(EnvironmentMonitoringService::enabledThreshold)
                .collect(Collectors.toMap(SensorThreshold::getMetric, Function.identity()));
        boolean lpgEnabled = configured.containsKey(LPG_PPM);
        boolean airPpmEnabled = configured.containsKey(AIR_QUALITY_PPM);
        for (Reading reading : readings) {
            Metric metric = METRICS.get(reading.metric());
            if (metric == null) continue;
            try {
                String key = reading.metric();
                switch (key) {
                    case LPG_PPM, AIR_QUALITY_PPM -> threshold(houseId, reading, metric, robot, now, configured.get(key));
                    default -> {
                        boolean ppmSelected = ("SMOKE".equals(key) && lpgEnabled)
                                || ("AIR_QUALITY".equals(key) && airPpmEnabled);
                        threshold(houseId, reading, metric, robot, now, ppmSelected ? null
                                : configured.get(key));
                        if ("SMOKE".equals(key) || "AIR_QUALITY".equals(key)) saturation(houseId, reading, robot, now);
                        if (!SATURATED.equals(reading.status())) offline(houseId, reading, robot, now);
                    }
                }
            } catch (RuntimeException e) {
                log.warn("Environment evaluation skipped for {} ({})", reading.metric(), e.getClass().getSimpleName());
            }
        }
    }

    private static boolean enabledThreshold(SensorThreshold threshold) {
        var metric = METRICS.get(threshold.getMetric());
        return metric != null && Boolean.TRUE.equals(threshold.getEnabled()) && metric.unit().equals(threshold.getUnit())
                && threshold.getWarningValue() != null && threshold.getCriticalValue() != null
                && threshold.getWarningValue().compareTo(threshold.getCriticalValue()) < 0;
    }

    private void threshold(Long houseId, Reading reading, Metric metric, Robot robot, Instant now, SensorThreshold stored) {
        if (stored == null) return;
        boolean ppm = "PPM".equals(metric.unit());
        boolean usable = reading.live() && reading.value() != null;
        if (ppm && usable && reading.sampledAt() == null) return; // A sweep cannot confirm a measurement.
        var episode = episodes.findByHouseHouseIdAndRobotRobotIdAndMetricAndAnomalyType(
                houseId, robot.getRobotId(), reading.metric(), metric.anomaly()).orElse(null);
        SafetyRules.Comparison direction = direction(reading.metric());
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
        Instant observed = ppm ? reading.sampledAt() : now;
        // MQTT sentAt and ageMs are quantized to milliseconds. Allow for their rounding jitter
        // when two envelopes contain the same ROS sample (the Arduino emits every 500 ms).
        if (ppm && previousObservation != null && !observed.isAfter(instant(previousObservation).plusMillis(5))) return;
        if (episode != null) episode.setLastObservedAt(stamp(observed));
        boolean immediate = LPG_PPM.equals(reading.metric())
                && SafetyEvaluationService.hits(reading.value(), stored.getCriticalValue(), direction);

        if (EnvironmentEpisode.NORMAL.equals(state) || EnvironmentEpisode.RECOVERED.equals(state)) {
            if (!breach) { if (episode != null && episode.getFirstBreachAt() != null) { episode.setFirstBreachAt(null); save(episode, now); } return; }
            episode = episode == null ? created(robot, reading.metric(), metric.anomaly()) : episode;
            episode.setState(EnvironmentEpisode.PENDING);
            episode.setFirstBreachAt(stamp(observed));
            episode.setLastObservedAt(stamp(observed));
            episode.setRecoverySince(null); episode.setClosedAt(null); episode.setActivatedAt(null);
            episode.setLastValue(reading.value());
            episode.setSeverity(severity(reading, stored, direction));
            if (immediate) activate(episode, robot, reading, metric, stored, now);
            else save(episode, now);
            return;
        }
        if (EnvironmentEpisode.PENDING.equals(state)) {
            episode.setLastValue(reading.value());
            if (!breach) {
                episode.setState(EnvironmentEpisode.NORMAL); episode.setFirstBreachAt(null);
                save(episode, now);
                return;
            }
            episode.setSeverity(severity(reading, stored, direction));
            if (immediate) {
                activate(episode, robot, reading, metric, stored, now);
                return;
            }
            // A gap between two valid observations breaks the chain just as a stale sample does.
            // This is what a Backend restart inside a PENDING window looks like: the row survives,
            // but nothing observed the sensor meanwhile, so the window restarts from this sample.
            if (gap(previousObservation, observed)) {
                episode.setFirstBreachAt(stamp(observed));
                save(episode, now);
                return;
            }
            if (instant(episode.getFirstBreachAt()).plus(settings.getDebounce()).isAfter(observed)) { save(episode, now); return; }
            activate(episode, robot, reading, metric, stored, now);
            return;
        }
        if (EnvironmentEpisode.ACTIVE.equals(state)) {
            episode.setLastValue(reading.value());
            // Severity may rise or fall during an episode; it is deliberately not part of any
            // cooldown key, so a severity change cannot buy an extra notification.
            String severity = severity(reading, stored, direction);
            if (!ppm || FireSeverityMatrix.isEscalation(episode.getSeverity(), severity)) {
                episode.setSeverity(severity);
            }
            if (breach || !cleared) {
                episode.setRecoverySince(null);
                // Even while the episode notification cooldown is active, feed smoke/temperature into
                // the Alert Engine so an OPEN FIRE_SAFETY incident can escalate (TC52).
                AlertEngineService eng = engine();
                if (breach && ppm && eng != null && episode.getAlertId() != null) {
                    eng.updateGasAlert(episode.getAlertId(), observation(robot, reading, metric, stored, episode,
                            ppmMessage(reading, metric, stored, severity), dedupeKey(episode) + ":" + observed, observed, severity));
                } else if (breach && eng != null && eng.enabled()
                        && ("SMOKE".equals(reading.metric()) || "TEMPERATURE".equals(reading.metric()))) {
                    feedActiveSensorEvidence(robot, reading, metric, stored, episode, now);
                }
                save(episode, now);
                return;
            }
            if (episode.getRecoverySince() == null || (ppm && gap(previousObservation, observed))) {
                episode.setRecoverySince(stamp(observed)); save(episode, now); return;
            }
            if (instant(episode.getRecoverySince()).plus(settings.getRecovery()).isAfter(observed)) { save(episode, now); return; }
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
        if ("PPM".equals(metric.unit())) episode.setAlertId(null);
        if (!cooled) {
            String message = "PPM".equals(metric.unit()) ? ppmMessage(reading, metric, stored, episode.getSeverity())
                    : metric.title() + ": " + reading.value() + " " + metric.display()
                    + " vượt ngưỡng " + stored.getWarningValue() + " " + metric.display()
                    + " liên tục quá " + settings.getDebounce().toSeconds() + " giây.";
            Long alertId = dispatchSensorAlert(robot, reading, metric, stored, episode, message, now);
            episode.setAlertId(alertId);
            // Never burn the cooldown when no Alert row was created (AlertEngine skip/stale/null).
            if (alertId != null) episode.setLastNotifiedAt(stamp(now));
        }
        save(episode, now);
    }

    private static String ppmMessage(Reading reading, Metric metric, SensorThreshold stored, String severity) {
        return metric.title() + ": " + reading.value() + " ppm, ngưỡng " + breachedThreshold(stored, severity) + " ppm.";
    }

    private static BigDecimal breachedThreshold(SensorThreshold threshold, String severity) {
        return "WARNING".equals(severity) ? threshold.getWarningValue() : threshold.getCriticalValue();
    }

    private Long dispatchSensorAlert(Robot robot, Reading reading, Metric metric, SensorThreshold stored,
                                     EnvironmentEpisode episode, String message, Instant now) {
        AlertEngineService eng = engine();
        if (eng != null && (eng.enabled() || "PPM".equals(metric.unit()))) {
            Long alertId = feedEngine(eng, robot, reading, metric, stored, episode, message, dedupeKey(episode));
            if (alertId != null) return alertId;
            log.warn("AlertEngine produced no alert for {}/{}; falling back to direct distribution",
                    reading.metric(), metric.anomaly());
        }
        var dispatch = alerts.distributeEnvironmentAlert(robot, metric.anomaly(), episode.getSeverity(),
                metric.title(), message, dedupeKey(episode), cooldownKey(episode),
                stamp(now), stamp(now.plus(settings.getCooldown())), List.of(),
                reading.sampledAt() == null ? now : reading.sampledAt());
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
        Instant observedAt = reading.sampledAt() != null || "PPM".equals(metric.unit())
                ? reading.sampledAt() : Instant.now();
        return eng.accept(observation(robot, reading, metric, stored, episode, message, observationKey,
                observedAt, episode.getSeverity())).alertId();
    }

    private AlertObservation observation(Robot robot, Reading reading, Metric metric, SensorThreshold stored,
                            EnvironmentEpisode episode, String message, String observationKey, Instant observedAt,
                            String severity) {
        AlertSourceType source = switch (reading.metric()) {
            case "SMOKE" -> AlertSourceType.SMOKE_SENSOR;
            case LPG_PPM -> AlertSourceType.MQ2_LPG_SENSOR;
            case AIR_QUALITY_PPM -> AlertSourceType.MQ135_CO2_EQ_SENSOR;
            case "TEMPERATURE" -> AlertSourceType.TEMPERATURE_SENSOR;
            case "HUMIDITY" -> AlertSourceType.HUMIDITY_SENSOR;
            default -> AlertSourceType.ENVIRONMENT_SENSOR;
        };
        AlertCategory category = (source == AlertSourceType.SMOKE_SENSOR || source == AlertSourceType.TEMPERATURE_SENSOR)
                ? AlertCategory.FIRE_SAFETY : AlertCategory.ENVIRONMENTAL;
        return new AlertObservation(
                category, source, robot.getRobotId(), robot.getHouse().getHouseId(),
                observationKey, observedAt, metric.anomaly(), metric.title(), message,
                null, reading.value(), metric.unit(), "PPM".equals(metric.unit())
                        ? breachedThreshold(stored, severity) : stored.getWarningValue(),
                List.of(), "PPM".equals(metric.unit()) ? null : cooldownKey(episode), observedAt.plus(settings.getCooldown()),
                severity);
    }

    private void saturation(Long houseId, Reading reading, Robot robot, Instant now) {
        if (reading.sampledAt() == null || (!reading.live() && !SATURATED.equals(reading.status()))) return;
        var episode = episodes.findByHouseHouseIdAndRobotRobotIdAndMetricAndAnomalyType(
                houseId, robot.getRobotId(), reading.metric(), SENSOR_SATURATED).orElse(null);
        if (reading.live()) {
            if (episode != null && EnvironmentEpisode.ACTIVE.equals(episode.getState())) {
                episode.setState(EnvironmentEpisode.RECOVERED);
                episode.setClosedAt(stamp(now));
                alerts.resolveEnvironmentAlert(episode.getAlertId(), stamp(now));
                save(episode, now);
            }
            return;
        }
        if (episode != null && EnvironmentEpisode.ACTIVE.equals(episode.getState())) return;
        if (episode == null) episode = created(robot, reading.metric(), SENSOR_SATURATED);
        episode.setState(EnvironmentEpisode.ACTIVE);
        episode.setActivatedAt(stamp(now));
        episode.setClosedAt(null);
        episode.setLastValue(reading.value());
        episode.setSeverity("WARNING");
        episode.setEpisodeSeq(episode.getEpisodeSeq() == null ? 1 : episode.getEpisodeSeq() + 1);
        episode.setAlertId(null);
        if (episode.getLastNotifiedAt() == null || !instant(episode.getLastNotifiedAt()).plus(settings.getCooldown()).isAfter(now)) {
            String sensor = "SMOKE".equals(reading.metric()) ? "MQ-2" : "MQ-135";
            var dispatch = alerts.distributeEnvironmentAlert(robot, SENSOR_SATURATED, "WARNING",
                    "Tín hiệu " + sensor + " bão hòa",
                    sensor + " đang ở biên ADC (" + reading.value() + "). Chưa có số đo ppm hợp lệ.",
                    dedupeKey(episode), null, stamp(now), stamp(now.plus(settings.getCooldown())), List.of(),
                    reading.sampledAt());
            episode.setAlertId(dispatch.alertId());
            if (dispatch.alertId() != null) episode.setLastNotifiedAt(stamp(now));
        }
        save(episode, now);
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

    private String severity(Reading reading, SensorThreshold stored, SafetyRules.Comparison direction) {
        boolean severe = SafetyEvaluationService.hits(reading.value(), stored.getCriticalValue(), direction);
        return switch (reading.metric()) {
            case LPG_PPM -> severe ? "CRITICAL" : "WARNING";
            case AIR_QUALITY_PPM -> severe ? "HIGH" : "WARNING";
            default -> severe ? "CRITICAL" : "HIGH";
        };
    }

    private SafetyRules.Comparison direction(String metric) {
        return switch (metric) {
            case "TEMPERATURE" -> rules.temperature();
            case LPG_PPM, AIR_QUALITY_PPM -> SafetyRules.Comparison.GTE;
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
