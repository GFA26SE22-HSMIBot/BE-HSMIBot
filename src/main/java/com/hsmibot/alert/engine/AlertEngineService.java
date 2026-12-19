package com.hsmibot.alert.engine;

import com.hsmibot.alert.api.AlertDispatchResponse;
import com.hsmibot.alert.entity.Alert;
import com.hsmibot.alert.entity.AlertObservationEntity;
import com.hsmibot.alert.entity.AlertSeverityHistory;
import com.hsmibot.alert.repository.AlertObservationRepository;
import com.hsmibot.alert.repository.AlertRepository;
import com.hsmibot.alert.repository.AlertSeverityHistoryRepository;
import com.hsmibot.alert.service.AlertDistributionService;
import com.hsmibot.environment.entity.EnvironmentEpisode;
import com.hsmibot.environment.repository.EnvironmentEpisodeRepository;
import com.hsmibot.realtime.HouseRealtimePublisher;
import com.hsmibot.robot.entity.Robot;
import com.hsmibot.robot.repository.RobotRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Multi-source alert correlator. Backend is the sole severity authority for FIRE_SAFETY /
 * INTRUSION / ENVIRONMENTAL observations routed here.
 */
@Service
public class AlertEngineService {
    private static final Logger log = LoggerFactory.getLogger(AlertEngineService.class);

    private final AlertEngineSettings settings;
    private final AlertRepository alerts;
    private final AlertObservationRepository observations;
    private final AlertSeverityHistoryRepository history;
    private final AlertDistributionService distribution;
    private final AlertLocationResolver locationResolver;
    private final RobotRepository robots;
    private final HouseRealtimePublisher realtime;
    private final EnvironmentEpisodeRepository environmentEpisodes;
    @org.springframework.beans.factory.annotation.Value("${app.fire.live.incident-correlation-window:PT10M}")
    private java.time.Duration liveFireWindow = java.time.Duration.ofMinutes(10);

    public AlertEngineService(AlertEngineSettings settings, AlertRepository alerts,
                              AlertObservationRepository observations, AlertSeverityHistoryRepository history,
                              AlertDistributionService distribution, AlertLocationResolver locationResolver,
                              RobotRepository robots,
                              HouseRealtimePublisher realtime, EnvironmentEpisodeRepository environmentEpisodes) {
        this.settings = settings;
        this.alerts = alerts;
        this.observations = observations;
        this.history = history;
        this.distribution = distribution;
        this.locationResolver = locationResolver;
        this.robots = robots;
        this.realtime = realtime;
        this.environmentEpisodes = environmentEpisodes;
    }

    public boolean enabled() {
        return settings.isEnabled();
    }

    @Transactional
    public AlertEngineResult accept(AlertObservation obs) {
        if (obs == null) throw new IllegalArgumentException("observation required");
        Robot robot = robots.findById(obs.robotId()).filter(r -> r.getHouse() != null).orElse(null);
        if (robot == null) {
            log.warn("AlertEngine skipped: robot {} missing house", obs.robotId());
            return new AlertEngineResult(null, "NORMAL", false, false, false, true, "UNKNOWN", null);
        }
        Long houseId = robot.getHouse().getHouseId();

        var existingObs = observations.findByObservationKey(obs.observationKey());
        if (existingObs.isPresent()) {
            Alert a = existingObs.get().getAlert();
            return new AlertEngineResult(a.getAlertId(), a.getSeverity(), false, false, true, true,
                    a.getLocationStatus(), a.getZoneNameSnapshot());
        }

        Instant observedAt = obs.observedAt();
        if (obs.category() == AlertCategory.FIRE_SAFETY
                && (obs.sourceType() == AlertSourceType.SMOKE_SENSOR || obs.sourceType() == AlertSourceType.TEMPERATURE_SENSOR)
                && Instant.now().isAfter(observedAt.plus(settings.getSensorMaxAge()))) {
            log.info("AlertEngine skipped stale sensor sample {}", obs.observationKey());
            return new AlertEngineResult(null, "NORMAL", false, false, false, true, "UNKNOWN", null);
        }

        LocationResolution location = locationResolver.atCapture(houseId, obs.robotId(), observedAt);

        return switch (obs.category()) {
            case FIRE_SAFETY -> acceptFire(robot, houseId, obs, location);
            case PRESENCE -> throw new IllegalArgumentException("Use acceptPerson for validated presence observations");
            case INTRUSION -> acceptIntrusion(robot, houseId, obs, location);
            case ENVIRONMENTAL -> acceptEnvironmental(robot, houseId, obs, location);
        };
    }

    private AlertEngineResult acceptFire(Robot robot, Long houseId, AlertObservation obs, LocationResolution location) {
        Instant since = Instant.now().minus(settings.getCorrelationWindow());
        var correlated = location.correlationKey() == null ? List.<Alert>of()
                : alerts.findOpenCorrelated(houseId, AlertCategory.FIRE_SAFETY.name(), location.correlationKey(), since);
        Alert target = correlated.isEmpty() ? null : correlated.getFirst();
        if (target == null && obs.sourceType() == AlertSourceType.AI_FIRE) {
            var byRobot = alerts.findOpenFireForRobot(houseId, Long.toString(obs.robotId()),
                    LocalDateTime.ofInstant(Instant.now().minus(liveFireWindow), ZoneOffset.UTC));
            if (!byRobot.isEmpty()) target = byRobot.getFirst();
            if (target == null) {
                var unknown = alerts.findOpenUnknownForRobot(houseId, obs.robotId(),
                        LocalDateTime.ofInstant(Instant.now().minus(liveFireWindow), ZoneOffset.UTC));
                if (!unknown.isEmpty()) target = unknown.getFirst();
            }
        }
        boolean trustedLocation = target != null && ("RESOLVED".equals(location.locationStatus())
                || "UNNAMED".equals(location.locationStatus()));
        boolean ai = obs.sourceType() == AlertSourceType.AI_FIRE || (trustedLocation && target.isHasAiFire());
        boolean smoke = obs.sourceType() == AlertSourceType.SMOKE_SENSOR || (trustedLocation && target.isHasSmoke());
        boolean temp = obs.sourceType() == AlertSourceType.TEMPERATURE_SENSOR || (trustedLocation && target.isHasTemperature());
        String matrixSeverity = FireSeverityMatrix.severity(ai, smoke, temp);
        if (obs.sensorSeverityHint() != null
                && FireSeverityMatrix.rank(obs.sensorSeverityHint()) > FireSeverityMatrix.rank(matrixSeverity)) {
            matrixSeverity = obs.sensorSeverityHint().toUpperCase();
        }
        if ("NORMAL".equals(matrixSeverity)) {
            return new AlertEngineResult(null, "NORMAL", false, false, false, true,
                    location.locationStatus(), location.zoneNameSnapshot());
        }
        if (target == null) {
            return createFireAlert(robot, houseId, obs, location, ai, smoke, temp, matrixSeverity);
        }
        return updateFireAlert(robot, houseId, target, obs, location, ai, smoke, temp, matrixSeverity);
    }

    private AlertEngineResult createFireAlert(Robot robot, Long houseId, AlertObservation obs,
                                              LocationResolution location, boolean ai, boolean smoke, boolean temp,
                                              String severity) {
        String type = ai ? "FIRE"
                : (smoke && temp ? "FIRE_DETECTED"
                : smoke ? (obs.alertType() != null ? obs.alertType() : "SMOKE_DETECTED")
                : (obs.alertType() != null ? obs.alertType() : "TEMPERATURE_HIGH"));
        String title = ai ? "Phát hiện dấu hiệu cháy"
                : (obs.title() != null ? obs.title() : "Cảnh báo cháy / nhiệt");
        String message = buildFireMessage(severity, zonePrefix(location), ai, smoke, temp, obs.message());
        if (obs.sourceType() == AlertSourceType.AI_FIRE) message += gasContext(obs, location);
        // Keep caller observationKey as Alert.dedupeKey so episode/live resume paths stay compatible.
        String dedupe = obs.observationKey();
        LocalDateTime cooldownUntil = obs.notificationCooldownUntil() == null
                ? LocalDateTime.ofInstant(Instant.now().plusSeconds(120), ZoneOffset.UTC)
                : LocalDateTime.ofInstant(obs.notificationCooldownUntil(), ZoneOffset.UTC);

        AlertDispatchResponse dispatch = distribution.distributeEnvironmentAlert(
                robot, type, severity, title, message, dedupe,
                obs.notificationCooldownKey(),
                LocalDateTime.ofInstant(obs.observedAt(), ZoneOffset.UTC),
                cooldownUntil,
                obs.mediaIds(), alert -> {
                    initializeAlert(alert, robot, obs, location);
                    alert.setHasAiFire(ai);
                    alert.setHasSmoke(smoke);
                    alert.setHasTemperature(temp);
                });
        if (dispatch == null || dispatch.alertId() == null) {
            return new AlertEngineResult(null, severity, false, false, false, true,
                    location.locationStatus(), location.zoneNameSnapshot());
        }
        Alert alert = alerts.findById(dispatch.alertId()).orElseThrow();
        // Cooldown returned an older OPEN alert: escalate in-place instead of dropping evidence.
        if (dispatch.cooldownSuppressed() && "OPEN".equals(alert.getStatus())
                && AlertCategory.FIRE_SAFETY.name().equals(alert.getCategory())) {
            return updateFireAlert(robot, houseId, alert, obs, location, ai, smoke, temp, severity);
        }
        persistObservation(alert, obs, location);
        if (!dispatch.deduplicated() && !dispatch.cooldownSuppressed()) {
            recordHistory(alert, null, severity, "Tạo sự cố FIRE_SAFETY từ " + obs.sourceType(), obs);
        }
        return new AlertEngineResult(alert.getAlertId(), severity, !dispatch.deduplicated() && !dispatch.cooldownSuppressed(),
                false, dispatch.deduplicated(), dispatch.cooldownSuppressed(),
                location.locationStatus(), location.zoneNameSnapshot());
    }

    private AlertEngineResult updateFireAlert(Robot robot, Long houseId, Alert alert, AlertObservation obs,
                                              LocationResolution location, boolean ai, boolean smoke, boolean temp,
                                              String severity) {
        String previous = alert.getSeverity();
        boolean escalated = FireSeverityMatrix.isEscalation(previous, severity);
        boolean wasUnknown = "UNKNOWN_PERSON".equals(alert.getAlertType())
                || AlertCategory.INTRUSION.name().equals(alert.getCategory());
        String unknownContext = wasUnknown ? alert.getMessage() : null;
        if (wasUnknown) {
            alert.setCategory(AlertCategory.FIRE_SAFETY.name());
            alert.setAlertType("FIRE");
            alert.setTitle("Người lạ và dấu hiệu cháy");
            alert.setSeverity(FireSeverityMatrix.severity(true, false, false));
            escalated = true;
        }
        alert.setHasAiFire(alert.isHasAiFire() || ai);
        alert.setHasSmoke(alert.isHasSmoke() || smoke);
        alert.setHasTemperature(alert.isHasTemperature() || temp);
        if (alert.getLastDetectedAt() == null || obs.observedAt().isAfter(alert.getLastDetectedAt())) {
            alert.setLastDetectedAt(obs.observedAt());
        }
        if (alert.isHasAiFire() && !"FIRE".equals(alert.getAlertType())) {
            alert.setAlertType("FIRE");
            alert.setTitle("Phát hiện dấu hiệu cháy");
        }
        if (escalated) alert.setSeverity(severity);
        String message = buildFireMessage(alert.getSeverity(),
                zonePrefix(alert.getLocationStatus(), alert.getZoneNameSnapshot()),
                alert.isHasAiFire(), alert.isHasSmoke(), alert.isHasTemperature(), obs.message());
        if (wasUnknown && unknownContext != null && !unknownContext.isBlank()) {
            message = unknownContext + " Đồng thời camera phát hiện dấu hiệu cháy.";
        }
        if (obs.sourceType() == AlertSourceType.AI_FIRE) message += gasContext(obs, location);
        alert.setMessage(message);
        // Keep original location snapshot; do not overwrite first-detection pose.
        alerts.save(alert);
        persistObservation(alert, obs, location);
        if (escalated) {
            recordHistory(alert, previous, severity,
                    "Nâng cấp: " + obs.sourceType() + " — " + reasonFor(alert), obs);
            distribution.linkEvidenceToAlert(alert.getAlertId(), obs.mediaIds());
            realtime.alertUpdated(alert, houseId, previous, severity, "ESCALATED");
        } else {
            distribution.linkEvidenceToAlert(alert.getAlertId(), obs.mediaIds());
            realtime.alertUpdated(alert, houseId, previous, alert.getSeverity(), "EVIDENCE");
        }
        return new AlertEngineResult(alert.getAlertId(), alert.getSeverity(), false, escalated, false, !escalated,
                alert.getLocationStatus(), alert.getZoneNameSnapshot());
    }

    private AlertEngineResult acceptIntrusion(Robot robot, Long houseId, AlertObservation obs,
                                              LocationResolution location) {
        String severity = "HIGH";
        String dedupe = obs.observationKey();
        LocalDateTime cooldownUntil = obs.notificationCooldownUntil() == null
                ? LocalDateTime.ofInstant(Instant.now().plusSeconds(60), ZoneOffset.UTC)
                : LocalDateTime.ofInstant(obs.notificationCooldownUntil(), ZoneOffset.UTC);

        var openFire = alerts.findOpenFireForRobot(houseId, Long.toString(robot.getRobotId()),
                LocalDateTime.ofInstant(Instant.now().minus(liveFireWindow), ZoneOffset.UTC));
        if (!openFire.isEmpty()) {
            Alert alert = openFire.getFirst();
            String previous = alert.getSeverity();
            alert.setCategory(AlertCategory.FIRE_SAFETY.name());
            alert.setAlertType("FIRE");
            alert.setSeverity("CRITICAL");
            alert.setTitle("Người lạ và dấu hiệu cháy");
            String unknownMessage = obs.message() == null
                    ? "AI Face Recognition phát hiện người chưa đăng ký."
                    : obs.message();
            alert.setMessage(zonePrefix(location) + unknownMessage
                    + " Đồng thời camera phát hiện dấu hiệu cháy.");
            alert.setCooldownUntil(cooldownUntil);
            alert.setLastDetectedAt(obs.observedAt());
            alerts.save(alert);
            distribution.linkEvidenceToAlert(alert.getAlertId(), obs.mediaIds());
            persistObservation(alert, obs, location);
            recordHistory(alert, previous, "CRITICAL", "Liên kết người lạ vào sự cố cháy đang mở", obs);
            realtime.alertUpdated(alert, houseId, previous, "CRITICAL", "CORRELATED");
            return new AlertEngineResult(alert.getAlertId(), "CRITICAL", false, true, false, false,
                    location.locationStatus(), location.zoneNameSnapshot());
        }

        String title = obs.title() != null ? obs.title() : "Phát hiện người lạ";
        String message = zonePrefix(location) + (obs.message() != null ? obs.message()
                : "AI Face Recognition phát hiện người chưa đăng ký. Robot tiếp tục tuần tra.");
        AlertDispatchResponse dispatch = distribution.distributeEnvironmentAlert(
                robot, "UNKNOWN_PERSON", severity, title, message, dedupe,
                obs.notificationCooldownKey(),
                LocalDateTime.ofInstant(obs.observedAt(), ZoneOffset.UTC),
                cooldownUntil, obs.mediaIds(), alert -> initializeAlert(alert, robot, obs, location));
        if (dispatch == null || dispatch.alertId() == null) {
            return new AlertEngineResult(null, severity, false, false, false, true,
                    location.locationStatus(), location.zoneNameSnapshot());
        }
        Alert alert = alerts.findById(dispatch.alertId()).orElseThrow();
        persistObservation(alert, obs, location);
        if (!dispatch.deduplicated() && !dispatch.cooldownSuppressed()) {
            recordHistory(alert, null, severity, "Tạo sự cố INTRUSION từ UNKNOWN", obs);
        }
        return new AlertEngineResult(alert.getAlertId(), severity,
                !dispatch.deduplicated() && !dispatch.cooldownSuppressed(), false,
                dispatch.deduplicated(), dispatch.cooldownSuppressed(),
                location.locationStatus(), location.zoneNameSnapshot());
    }

    private AlertEngineResult acceptEnvironmental(Robot robot, Long houseId, AlertObservation obs,
                                                  LocationResolution location) {
        // Humidity / air-quality: do not fuse into FIRE_SAFETY. Keep independent env alerts.
        String severity = obs.sensorSeverityHint() != null ? obs.sensorSeverityHint() : "WARNING";
        String dedupe = obs.observationKey();
        LocalDateTime cooldownUntil = obs.notificationCooldownUntil() == null
                ? LocalDateTime.ofInstant(Instant.now().plusSeconds(600), ZoneOffset.UTC)
                : LocalDateTime.ofInstant(obs.notificationCooldownUntil(), ZoneOffset.UTC);
        String title = obs.title() != null ? obs.title() : "Cảnh báo môi trường";
        String message = zonePrefix(location) + (obs.message() != null ? obs.message() : title);
        AlertDispatchResponse dispatch = distribution.distributeEnvironmentAlert(
                robot, obs.alertType() != null ? obs.alertType() : "ENVIRONMENTAL",
                severity, title, message, dedupe, obs.notificationCooldownKey(),
                LocalDateTime.ofInstant(obs.observedAt(), ZoneOffset.UTC),
                cooldownUntil, obs.mediaIds(), alert -> initializeAlert(alert, robot, obs, location));
        if (dispatch == null || dispatch.alertId() == null) {
            return new AlertEngineResult(null, severity, false, false, false, true,
                    location.locationStatus(), location.zoneNameSnapshot());
        }
        Alert alert = alerts.findById(dispatch.alertId()).orElseThrow();
        persistObservation(alert, obs, location);
        if (!dispatch.deduplicated() && !dispatch.cooldownSuppressed()) {
            recordHistory(alert, null, severity, "Tạo sự cố ENVIRONMENTAL từ " + obs.sourceType(), obs);
        }
        return new AlertEngineResult(alert.getAlertId(), severity,
                !dispatch.deduplicated() && !dispatch.cooldownSuppressed(), false,
                dispatch.deduplicated(), dispatch.cooldownSuppressed(),
                location.locationStatus(), location.zoneNameSnapshot());
    }

    @Transactional
    public void updateGasAlert(Long alertId, AlertObservation obs) {
        var alert = alerts.findById(alertId).orElse(null);
        if (alert == null || !"OPEN".equals(alert.getStatus())
                || !obs.alertType().equals(alert.getAlertType())
                || !obs.robotId().equals(alert.getRobotId())
                || !obs.houseId().equals(alert.getHouse().getHouseId())) return;
        String previous = alert.getSeverity();
        String severity = obs.sensorSeverityHint();
        boolean escalated = FireSeverityMatrix.isEscalation(previous, severity);
        if (alert.getLastDetectedAt() == null || obs.observedAt().isAfter(alert.getLastDetectedAt())) {
            alert.setLastDetectedAt(obs.observedAt());
        }
        String zone = alert.getZoneNameSnapshot();
        alert.setMessage((zone == null ? "" : zone + " · ") + obs.message());
        if (escalated) {
            alert.setSeverity(severity);
            var location = locationResolver.atCapture(obs.houseId(), obs.robotId(), obs.observedAt());
            persistObservation(alert, obs, location);
            recordHistory(alert, previous, severity, "Vượt ngưỡng " + obs.thresholdValue() + " ppm", obs);
            distribution.reopenForRecipients(alertId);
            realtime.alertUpdated(alert, obs.houseId(), previous, severity, "ESCALATED");
        }
    }

    @Transactional
    public AlertDispatchResponse acceptPerson(Robot robot, AlertObservation observation) {
        Long houseId = robot.getHouse().getHouseId();
        var location = locationResolver.atCapture(houseId, robot.getRobotId(), observation.observedAt());
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        var dispatch = distribution.distributeEnvironmentAlert(robot, "PERSON_DETECTED", "WARNING",
                observation.title(), zonePrefix(location) + observation.message(), observation.observationKey(),
                observation.notificationCooldownKey(), now, now.plusMinutes(1), observation.mediaIds(),
                alert -> initializeAlert(alert, robot, observation, location));
        if (!dispatch.deduplicated() && !dispatch.cooldownSuppressed()) {
            recordHistory(alerts.getReferenceById(dispatch.alertId()), null, "WARNING",
                    "Phát hiện có người", observation);
        }
        return dispatch;
    }

    private void initializeAlert(Alert alert, Robot robot, AlertObservation observation, LocationResolution location) {
        alert.setCategory(observation.category().name());
        locationResolver.initialize(alert, robot.getRobotId(), observation.observedAt(), location);
    }

    private void persistObservation(Alert alert, AlertObservation obs, LocationResolution location) {
        try {
            AlertObservationEntity row = new AlertObservationEntity();
            row.setAlert(alert);
            row.setObservationKey(obs.observationKey());
            row.setSourceType(obs.sourceType().name());
            row.setObservedValue(obs.observedValue());
            row.setUnit(obs.unit());
            row.setThresholdValue(obs.thresholdValue());
            row.setConfidence(obs.confidence());
            row.setObservedAt(obs.observedAt());
            row.setZoneId(location.zone() == null ? null : location.zone().getZoneId());
            row.setZoneNameSnapshot(location.zoneNameSnapshot());
            row.setPositionX(location.positionX());
            row.setPositionY(location.positionY());
            row.setLocationStatus(location.locationStatus());
            if (!obs.mediaIds().isEmpty()) row.setMediaId(obs.mediaIds().getFirst());
            observations.save(row);
        } catch (DataIntegrityViolationException duplicate) {
            // idempotent
        }
    }

    private void recordHistory(Alert alert, String previous, String next, String reason, AlertObservation obs) {
        AlertSeverityHistory row = new AlertSeverityHistory();
        row.setAlert(alert);
        row.setPreviousSeverity(previous);
        row.setNewSeverity(next);
        row.setReason(reason);
        row.setSourceType(obs.sourceType().name());
        row.setObservationKey(obs.observationKey());
        row.setChangedAt(Instant.now());
        history.save(row);
    }

    private static String reasonFor(Alert alert) {
        StringBuilder sb = new StringBuilder();
        if (alert.isHasAiFire()) sb.append("AI lửa");
        if (alert.isHasSmoke()) sb.append(sb.isEmpty() ? "" : " + ").append("khói");
        if (alert.isHasTemperature()) sb.append(sb.isEmpty() ? "" : " + ").append("nhiệt độ");
        return sb.isEmpty() ? "bằng chứng mới" : sb.toString();
    }

    private String gasContext(AlertObservation fire, LocationResolution location) {
        if (location.zone() == null) return "";
        Instant after = fire.observedAt().minus(settings.getSensorMaxAge());
        String evidence = environmentEpisodes.findByHouseHouseIdAndRobotRobotIdOrderByMetric(fire.houseId(), fire.robotId())
                .stream()
                .filter(ep -> EnvironmentEpisode.ACTIVE.equals(ep.getState()) && ep.getRecoverySince() == null
                        && ep.getLastValue() != null && ep.getLastObservedAt() != null)
                .filter(ep -> "GAS_LEAK_SUSPECTED".equals(ep.getAnomalyType())
                        || "AIR_QUALITY_WARNING".equals(ep.getAnomalyType()))
                .filter(ep -> {
                    Instant sampledAt = ep.getLastObservedAt().toInstant(ZoneOffset.UTC);
                    if (sampledAt.isBefore(after) || sampledAt.isAfter(fire.observedAt())) return false;
                    var sensorLocation = locationResolver.atCapture(fire.houseId(), fire.robotId(), sampledAt);
                    return sensorLocation.zone() != null
                            && location.zone().getZoneId().equals(sensorLocation.zone().getZoneId());
                })
                .map(ep -> ("LPG_PPM".equals(ep.getMetric()) ? "Propane tương đương " : "CO₂ tương đương ")
                        + ep.getLastValue().stripTrailingZeros().toPlainString() + " ppm")
                .collect(Collectors.joining(", "));
        return evidence.isEmpty() ? "" : " Dữ liệu môi trường cùng khu vực: " + evidence + ".";
    }

    private static String buildFireMessage(String severity, String locationPrefix,
                                           boolean ai, boolean smoke, boolean temp, String detail) {
        StringBuilder sb = new StringBuilder(locationPrefix);
        sb.append("Mức độ: ").append(severity).append(". ");
        sb.append("Nguồn: ");
        boolean first = true;
        if (ai) { sb.append("AI Camera"); first = false; }
        if (smoke) { sb.append(first ? "" : " + ").append("Sensor khói"); first = false; }
        if (temp) { sb.append(first ? "" : " + ").append("Sensor nhiệt độ"); }
        if (first) sb.append("không xác định");
        sb.append('.');
        if (detail != null && !detail.isBlank()) sb.append(' ').append(detail);
        return sb.toString();
    }

    private static String zonePrefix(LocationResolution location) {
        return zonePrefix(location.locationStatus(), location.zoneNameSnapshot());
    }

    static String zonePrefix(String status, String zoneName) {
        return switch (status == null ? "UNKNOWN" : status) {
            case "ESTIMATED" -> "Khu vực ước tính theo Mission: " + zoneName + ". ";
            case "RESOLVED" -> "Khu vực robot ghi nhận: " + zoneName + ". ";
            case "UNNAMED", "TRANSITION" -> "";
            default -> "Khu vực robot ghi nhận: chưa xác định. ";
        };
    }
}
