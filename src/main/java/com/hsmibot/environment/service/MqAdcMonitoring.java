package com.hsmibot.environment.service;

import com.hsmibot.alert.engine.AlertCategory;
import com.hsmibot.alert.engine.AlertEngineService;
import com.hsmibot.alert.engine.AlertObservation;
import com.hsmibot.alert.engine.AlertSourceType;
import com.hsmibot.alert.service.AlertDistributionService;
import com.hsmibot.environment.EnvironmentSettings;
import com.hsmibot.house.service.HouseAccess;
import com.hsmibot.house.service.HousePolicyService;
import com.hsmibot.robot.repository.RobotRepository;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;

import static com.hsmibot.house.service.HouseAccess.error;

@Service
public class MqAdcMonitoring {
    public enum Sensor {
        MQ2("GAS_LEAK_SUSPECTED", "MQ-2", AlertSourceType.MQ2_ADC_SENSOR),
        MQ135("AIR_QUALITY_WARNING", "MQ-135", AlertSourceType.MQ135_ADC_SENSOR);

        final String alertType;
        final String label;
        final AlertSourceType source;

        Sensor(String alertType, String label, AlertSourceType source) {
            this.alertType = alertType;
            this.label = label;
            this.source = source;
        }
    }

    public enum Direction { RISE, FALL }
    public enum Level { NORMAL, WARNING, CRITICAL }

    public record Policy(boolean enabled, Direction direction, Integer warning, Integer critical,
                         Integer warningClear, Integer criticalClear) {
        boolean valid() {
            if (direction == null || !inRange(warning) || !inRange(critical)
                    || !inRange(warningClear) || !inRange(criticalClear)) return false;
            int sign = direction == Direction.RISE ? 1 : -1;
            return warningClear * sign < warning * sign && warning * sign <= criticalClear * sign
                    && criticalClear * sign < critical * sign;
        }

        private static boolean inRange(Integer adc) { return adc != null && adc >= 0 && adc <= 1023; }

        private boolean reaches(int adc, int threshold) {
            return direction == Direction.RISE ? adc >= threshold : adc <= threshold;
        }

        private boolean clears(int adc, int threshold) {
            return direction == Direction.RISE ? adc <= threshold : adc >= threshold;
        }

        Level evaluate(Level previous, int adc) {
            if (reaches(adc, critical)) return Level.CRITICAL;
            if (previous == Level.CRITICAL && !clears(adc, criticalClear)) return Level.CRITICAL;
            if (previous != Level.NORMAL) return clears(adc, warningClear) ? Level.NORMAL : Level.WARNING;
            return reaches(adc, warning) ? Level.WARNING : Level.NORMAL;
        }
    }

    private record State(Integer adc, Level level, Instant observedAt, Instant archivedAt, Long alertId) {}
    public record Reading(Sensor sensorType, String unit, Integer adc, String status, Instant observedAt, Policy policy) {}
    public record HistoryPoint(int adc, String status, Instant observedAt) {}

    private static final long HISTORY_INTERVAL_SECONDS = 5;
    private static final long HISTORY_RETENTION_DAYS = 7;
    private static final Policy UNCONFIGURED = new Policy(false, null, null, null, null, null);

    private final JdbcClient db;
    private final JdbcTemplate jdbc;
    private final RobotRepository robots;
    private final HouseAccess access;
    private final HousePolicyService housePolicies;
    private final ObjectProvider<AlertEngineService> alertEngine;
    private final AlertDistributionService distribution;
    private final EnvironmentSettings settings;
    private final Clock clock;

    public MqAdcMonitoring(JdbcClient db, JdbcTemplate jdbc, RobotRepository robots, HouseAccess access,
                           HousePolicyService housePolicies, ObjectProvider<AlertEngineService> alertEngine, AlertDistributionService distribution,
                           EnvironmentSettings settings, Clock clock) {
        this.db = db;
        this.jdbc = jdbc;
        this.robots = robots;
        this.access = access;
        this.housePolicies = housePolicies;
        this.alertEngine = alertEngine;
        this.distribution = distribution;
        this.settings = settings;
        this.clock = clock;
    }

    @Transactional
    public void accept(Long robotId, Instant observedAt, Integer mq2, Integer mq135) {
        Instant now = clock.instant();
        if (observedAt == null || observedAt.isAfter(now.plusSeconds(1)) || stale(observedAt, now)) return;
        // Serialize both ADC channels and their alert transitions for this robot.
        var robot = robots.lock(robotId).filter(r -> r.getHouse() != null).orElse(null);
        if (robot == null) return;
        Long houseId = robot.getHouse().getHouseId();
        evaluate(houseId, robotId, Sensor.MQ2, observedAt, mq2);
        evaluate(houseId, robotId, Sensor.MQ135, observedAt, mq135);
    }

    private void evaluate(Long houseId, Long robotId, Sensor sensor, Instant at, Integer adc) {
        State previous = state(houseId, robotId, sensor);
        // Repeated MQTT envelopes can differ by a few milliseconds for one Mega sample.
        if (previous != null && !at.isAfter(previous.observedAt().plusMillis(5))) return;
        Policy policy = policy(houseId, sensor);
        Level before = previous == null ? Level.NORMAL : previous.level();
        Long alertId = previous == null ? null : previous.alertId();
        Level level = adc == null || !policy.enabled() ? before : policy.evaluate(before, adc);
        Instant archived = previous == null ? null : previous.archivedAt();
        if (adc != null && policy.enabled()) {
            if (level == Level.NORMAL && alertId != null) {
                distribution.resolveEnvironmentAlert(alertId, LocalDateTime.ofInstant(at, ZoneOffset.UTC));
                alertId = null;
            } else if (level != Level.NORMAL && alertId == null) {
                alertId = alertEngine.getObject().accept(observation(houseId, robotId, sensor, at, adc, level, policy)).alertId();
            } else if (level == Level.CRITICAL && before != Level.CRITICAL) {
                alertEngine.getObject().updateGasAlert(alertId, observation(houseId, robotId, sensor, at, adc, level, policy));
            }
        }
        if (adc != null && (archived == null || level != before || !at.isBefore(archived.plusSeconds(HISTORY_INTERVAL_SECONDS)))) {
            jdbc.update("""
                    INSERT INTO mq_adc_history(house_id,robot_id,sensor_type,adc,level,observed_at)
                    VALUES (?,?,?,?,?,?)
                    """, houseId, robotId, sensor.name(), adc, policy.enabled() ? level.name() : "DISABLED", utc(at));
            archived = at;
        }
        if (previous == null) {
            jdbc.update("""
                    INSERT INTO mq_adc_state(house_id,robot_id,sensor_type,adc,level,observed_at,archived_at,alert_id)
                    VALUES (?,?,?,?,?,?,?,?)
                    """, houseId, robotId, sensor.name(), adc, level.name(), utc(at), utc(archived), alertId);
        } else {
            jdbc.update("""
                    UPDATE mq_adc_state SET adc=?,level=?,observed_at=?,archived_at=?,alert_id=?
                    WHERE house_id=? AND robot_id=? AND sensor_type=?
                    """, adc, level.name(), utc(at), utc(archived), alertId, houseId, robotId, sensor.name());
        }
    }

    private AlertObservation observation(Long house, Long robot, Sensor sensor, Instant at, int adc, Level level, Policy p) {
        int limit = level == Level.CRITICAL ? p.critical() : p.warning();
        String severity = level == Level.CRITICAL ? "CRITICAL" : "WARNING";
        return new AlertObservation(AlertCategory.ENVIRONMENTAL, sensor.source, robot, house,
                "mq-adc:" + house + ":" + robot + ":" + sensor + ":" + at, at, sensor.alertType,
                sensor.label + ": tín hiệu môi trường bất thường", sensor.label + ": " + adc + " ADC",
                null, BigDecimal.valueOf(adc), "ADC", BigDecimal.valueOf(limit), List.of(), null, null, severity);
    }

    @Transactional(readOnly = true)
    public List<Reading> readings(Long account, Long house, Long robot) {
        requireRobot(account, house, robot);
        Instant now = clock.instant();
        return java.util.Arrays.stream(Sensor.values()).map(sensor -> {
            Policy policy = policy(house, sensor);
            State state = state(house, robot, sensor);
            String status = state == null || state.adc() == null ? "UNAVAILABLE"
                    : stale(state.observedAt(), now) ? "STALE"
                    : !policy.enabled() ? "DISABLED" : state.level().name();
            Integer adc = state == null || stale(state.observedAt(), now) ? null : state.adc();
            return new Reading(sensor, "ADC", adc, status, state == null ? null : state.observedAt(), policy);
        }).toList();
    }

    @Transactional(readOnly = true)
    public List<HistoryPoint> history(Long account, Long house, Long robot, Sensor sensor) {
        housePolicies.require(account, house, HousePolicyService.Permission.HISTORY);
        requireRobot(account, house, robot);
        return db.sql("""
                SELECT adc,level,observed_at FROM mq_adc_history
                WHERE house_id=? AND robot_id=? AND sensor_type=? ORDER BY observed_at DESC LIMIT 120
                """).params(house, robot, sensor.name()).query((row, n) -> new HistoryPoint(row.getInt("adc"),
                row.getString("level"), instant(row.getObject("observed_at", OffsetDateTime.class)))).list();
    }

    @Transactional
    public Policy configure(Long account, Long house, Sensor sensor, Policy policy) {
        access.lock(house);
        access.owner(account, house);
        if (!policy.valid()) throw error(400, "MQ_ADC_POLICY_INVALID", "Ngưỡng ADC không phù hợp chiều tăng/giảm hoặc ngưỡng hồi phục.");
        if (jdbc.update("""
                UPDATE mq_adc_policy SET enabled=?,direction=?,warning=?,critical=?,warning_clear=?,critical_clear=?
                WHERE house_id=? AND sensor_type=?
                """, policy.enabled(), policy.direction().name(), policy.warning(), policy.critical(),
                policy.warningClear(), policy.criticalClear(), house, sensor.name()) == 0) {
            jdbc.update("""
                    INSERT INTO mq_adc_policy(house_id,sensor_type,enabled,direction,warning,critical,warning_clear,critical_clear)
                    VALUES (?,?,?,?,?,?,?,?)
                    """, house, sensor.name(), policy.enabled(), policy.direction().name(), policy.warning(),
                    policy.critical(), policy.warningClear(), policy.criticalClear());
        }
        return policy;
    }

    private void requireRobot(Long account, Long house, Long robot) {
        access.member(account, house);
        robots.findByRobotIdAndHouseHouseId(robot, house).orElseThrow(
                () -> error(404, "ROBOT_NOT_FOUND", "Không tìm thấy Robot trong nhà này."));
    }

    private Policy policy(Long house, Sensor sensor) {
        return db.sql("""
                SELECT enabled,direction,warning,critical,warning_clear,critical_clear
                FROM mq_adc_policy WHERE house_id=? AND sensor_type=?
                """).params(house, sensor.name()).query((row, n) -> new Policy(row.getBoolean("enabled"),
                Direction.valueOf(row.getString("direction")), row.getInt("warning"), row.getInt("critical"),
                row.getInt("warning_clear"), row.getInt("critical_clear"))).optional().orElse(UNCONFIGURED);
    }

    private State state(Long house, Long robot, Sensor sensor) {
        return db.sql("""
                SELECT adc,level,observed_at,archived_at,alert_id FROM mq_adc_state
                WHERE house_id=? AND robot_id=? AND sensor_type=?
                """).params(house, robot, sensor.name()).query((row, n) -> new State(row.getObject("adc", Integer.class),
                Level.valueOf(row.getString("level")), instant(row.getObject("observed_at", OffsetDateTime.class)),
                instant(row.getObject("archived_at", OffsetDateTime.class)), row.getObject("alert_id", Long.class)))
                .optional().orElse(null);
    }

    private boolean stale(Instant at, Instant now) {
        return at.isBefore(now.minusSeconds(settings.getStaleSeconds()));
    }

    private static OffsetDateTime utc(Instant at) { return at == null ? null : at.atOffset(ZoneOffset.UTC); }
    private static Instant instant(OffsetDateTime at) { return at == null ? null : at.toInstant(); }

    @Scheduled(fixedDelay = 3600000, initialDelay = 3600000)
    public void prune() {
        jdbc.update("DELETE FROM mq_adc_history WHERE observed_at < ?",
                utc(clock.instant().minus(HISTORY_RETENTION_DAYS, ChronoUnit.DAYS)));
    }
}
