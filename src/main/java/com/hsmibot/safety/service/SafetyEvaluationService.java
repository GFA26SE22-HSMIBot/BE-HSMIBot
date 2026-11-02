package com.hsmibot.safety.service;

import com.hsmibot.alert.service.AlertDistributionService;
import com.hsmibot.house.entity.SensorThreshold;
import com.hsmibot.house.repository.SensorThresholdRepository;
import com.hsmibot.mission.entity.Mission;
import com.hsmibot.mission.entity.MissionEvent;
import com.hsmibot.mission.entity.MissionStep;
import com.hsmibot.mission.repository.MissionEventRepository;
import com.hsmibot.safety.SafetyRules;
import com.hsmibot.safety.entity.SafetyEvaluation;
import com.hsmibot.safety.repository.SafetyEvaluationRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Judges one READ_ENVIRONMENT result. A single abnormal reading alerts before the
 * mission continues. A failed read alerts immediately. A mission that finishes with
 * only in-threshold readings gets one all-clear alert.
 */
@Service
public class SafetyEvaluationService {
    public static final String TEMPERATURE_UNAVAILABLE = "DHT22 temperature data is unavailable";
    public static final String HUMIDITY_UNAVAILABLE = "DHT22 humidity data is unavailable";
    private static final String SMOKE = "SMOKE";
    private static final String TEMPERATURE = "TEMPERATURE";
    private static final String ADC = "ADC_COUNT";
    private static final String CELSIUS = "CELSIUS";

    private final SafetyEvaluationRepository states;
    private final SensorThresholdRepository thresholds;
    private final MissionEventRepository events;
    private final AlertDistributionService alerts;
    private final SafetyRules rules;
    private final JsonMapper json;
    private final Clock clock;

    public SafetyEvaluationService(SafetyEvaluationRepository states, SensorThresholdRepository thresholds,
                                   MissionEventRepository events, AlertDistributionService alerts,
                                   SafetyRules rules, JsonMapper json, Clock clock) {
        this.states = states;
        this.thresholds = thresholds;
        this.events = events;
        this.alerts = alerts;
        this.rules = rules;
        this.json = json;
        this.clock = clock;
    }

    /** Runs after the step row is stored, and before the next step is dispatched. */
    @Transactional
    public void afterStep(MissionStep step) {
        if (step == null || step.getMissionStepId() == null || !"READ_ENVIRONMENT".equals(step.getAction())) return;
        if (!"COMPLETED".equals(step.getStatus()) && !"FAILED".equals(step.getStatus())) return;
        if (states.existsByMissionStep_MissionStepId(step.getMissionStepId())) return;
        Mission mission = step.getMissionTask().getMission();
        var robot = mission.getRobot();
        var house = robot == null ? null : robot.getHouse();
        if (house == null || house.getHouseId() == null) return;

        Decision decision = "FAILED".equals(step.getStatus())
                ? failure(step.getErrorMessage())
                : success(house.getHouseId(), step.getOutputData());
        Long alertId = null;
        for (Notice notice : decision.notices()) alertId = publish(step, notice);
        var row = new SafetyEvaluation();
        row.setHouse(house);
        row.setRobot(robot);
        row.setMission(mission);
        row.setMissionStep(step);
        row.setOutcome(decision.outcome());
        row.setDetail(decision.detail());
        row.setAlertId(alertId);
        row.setEvaluatedAt(LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC));
        states.save(row);
    }

    /** One informational alert after a completed mission whose judged readings all stayed inside threshold. */
    @Transactional
    public void onMissionCompleted(Mission mission) {
        if (mission == null || mission.getMissionId() == null) return;
        String key = "safety-mission:" + mission.getMissionId() + ":ENVIRONMENT_NORMAL";
        if (events.findByIdempotencyKey(key).isPresent()) return;
        List<SafetyEvaluation> rows = states.findByMission_MissionId(mission.getMissionId());
        boolean judgedNormal = rows.stream().anyMatch(row -> SafetyEvaluation.NORMAL.equals(row.getOutcome()));
        boolean blocked = rows.stream().anyMatch(row -> SafetyEvaluation.ALERTED.equals(row.getOutcome()));
        if (!judgedNormal || blocked) return;
        MissionStep step = rows.stream().filter(row -> SafetyEvaluation.NORMAL.equals(row.getOutcome()))
                .map(SafetyEvaluation::getMissionStep).findFirst().orElse(null);
        if (step == null) return;
        String detail = rows.stream().filter(row -> SafetyEvaluation.NORMAL.equals(row.getOutcome()))
                .map(SafetyEvaluation::getDetail).reduce((a, b) -> a + " " + b).orElse("");
        publish(step, new Notice("ENVIRONMENT_NORMAL", "INFO", "Môi trường trong ngưỡng",
                "Tuần tra đã xong. Các chỉ số đã cấu hình ngưỡng đều nằm trong giới hạn. " + detail, key, "ENVIRONMENT", null, null));
    }

    private Decision failure(String error) {
        String text = error == null ? "" : error.trim();
        String sensor;
        String message;
        if (TEMPERATURE_UNAVAILABLE.equals(text)) {
            sensor = TEMPERATURE;
            message = "DHT22 không trả nhiệt độ.";
        } else if (HUMIDITY_UNAVAILABLE.equals(text)) {
            sensor = "HUMIDITY";
            message = "DHT22 không trả độ ẩm.";
        } else {
            sensor = "ENVIRONMENT";
            message = "Không đọc được cảm biến môi trường.";
            if (!text.isEmpty()) message = message + " " + text;
        }
        return new Decision(SafetyEvaluation.ALERTED, sensor,
                List.of(new Notice("SENSOR_UNAVAILABLE", "HIGH", "Cảm biến không đọc được", message,
                        null, sensor, null, null)));
    }

    private Decision success(Long houseId, String output) {
        JsonNode body;
        try {
            body = output == null || output.isBlank() ? null : json.readTree(output);
        } catch (RuntimeException invalid) {
            body = null;
        }
        if (body == null || !body.isObject()) return failure("Kết quả đọc môi trường không hợp lệ.");
        boolean smokeRequested = requested(body, SMOKE);
        boolean temperatureRequested = requested(body, TEMPERATURE);
        Reading smoke = smokeRequested ? reading(body, "smoke", houseId, SMOKE, ADC, rules.smoke()) : Reading.notRequested();
        Reading temperature = temperatureRequested ? reading(body, "temperature", houseId, TEMPERATURE, CELSIUS, rules.temperature()) : Reading.notRequested();
        List<Notice> notices = new ArrayList<>();
        if (smoke.unavailable()) notices.add(unavailable(SMOKE, "Không có giá trị khói trong kết quả đọc."));
        if (temperature.unavailable()) notices.add(unavailable(TEMPERATURE, "Không có giá trị nhiệt độ trong kết quả đọc."));
        boolean smokeHit = smoke.warning();
        boolean temperatureHit = temperature.warning();
        if (smokeHit && temperatureHit) {
            boolean critical = smoke.critical() || temperature.critical();
            notices.add(new Notice("FIRE_RISK_DETECTED", critical ? "CRITICAL" : "HIGH", "Nguy cơ cháy",
                    "Khói " + smoke.value() + " ADC và nhiệt độ " + temperature.value() + " °C cùng vượt ngưỡng trong một lần đo.",
                    null, "FIRE", null, null));
        } else if (smokeHit) {
            notices.add(new Notice("SMOKE_DETECTED", smoke.critical() ? "CRITICAL" : "HIGH", "Phát hiện khói",
                    "Khói " + smoke.value() + " ADC vượt ngưỡng " + smoke.warningThreshold() + " ADC.",
                    null, SMOKE, smoke.value(), ADC));
        } else if (temperatureHit) {
            notices.add(new Notice("TEMPERATURE_HIGH", temperature.critical() ? "CRITICAL" : "HIGH", "Nhiệt độ cao",
                    "Nhiệt độ " + temperature.value() + " °C vượt ngưỡng " + temperature.warningThreshold() + " °C.",
                    null, TEMPERATURE, temperature.value(), CELSIUS));
        }
        boolean judged = smoke.judged() || temperature.judged();
        String outcome = notices.isEmpty() ? (judged ? SafetyEvaluation.NORMAL : SafetyEvaluation.UNEVALUATED) : SafetyEvaluation.ALERTED;
        return new Decision(outcome, describe(smoke, temperature), List.copyOf(notices));
    }

    private static Notice unavailable(String sensor, String message) {
        return new Notice("SENSOR_UNAVAILABLE", "HIGH", "Cảm biến không đọc được", message, null, sensor, null, null);
    }

    private static String describe(Reading smoke, Reading temperature) {
        List<String> parts = new ArrayList<>();
        if (smoke.judged()) parts.add("Khói " + smoke.value() + " ADC, " + (smoke.warning() ? "vượt ngưỡng." : "trong ngưỡng."));
        else if (smoke.requested()) parts.add("Khói chưa có ngưỡng ADC_COUNT nên không được đánh giá.");
        if (temperature.judged()) parts.add("Nhiệt độ " + temperature.value() + " °C, " + (temperature.warning() ? "vượt ngưỡng." : "trong ngưỡng."));
        else if (temperature.requested()) parts.add("Nhiệt độ chưa có ngưỡng CELSIUS nên không được đánh giá.");
        return String.join(" ", parts);
    }

    private Reading reading(JsonNode body, String field, Long houseId, String metric, String unit, SafetyRules.Comparison comparison) {
        JsonNode node = body.get(field);
        if (node == null || node.isNull() || !node.isNumber()) return Reading.missing();
        BigDecimal value = node.decimalValue();
        Optional<SensorThreshold> stored = thresholds.findByHouseHouseIdAndMetric(houseId, metric);
        if (stored.isEmpty() || !Boolean.TRUE.equals(stored.get().getEnabled()) || !unit.equals(stored.get().getUnit())
                || stored.get().getWarningValue() == null || stored.get().getCriticalValue() == null) {
            return Reading.notConfigured(value);
        }
        SensorThreshold threshold = stored.get();
        boolean warning = hits(value, threshold.getWarningValue(), comparison);
        boolean critical = hits(value, threshold.getCriticalValue(), comparison);
        return Reading.measured(value, threshold.getWarningValue(), warning, critical);
    }

    public static boolean hits(BigDecimal value, BigDecimal threshold, SafetyRules.Comparison comparison) {
        int order = value.compareTo(threshold);
        return comparison == SafetyRules.Comparison.LTE ? order <= 0 : order >= 0;
    }

    private static boolean requested(JsonNode body, String sensor) {
        JsonNode sensors = body.get("sensors");
        if (sensors == null || !sensors.isArray()) return true;
        if (sensors.isEmpty()) return false;
        for (JsonNode item : sensors) if (sensor.equals(item.asText())) return true;
        return false;
    }

    private Long publish(MissionStep step, Notice notice) {
        String sensor = notice.sensor() == null ? "NONE" : notice.sensor();
        String key = notice.key() == null ? "safety-step:" + step.getMissionStepId() + ":" + notice.type() + ":" + sensor : notice.key();
        MissionEvent event = events.findByIdempotencyKey(key).orElseGet(() -> events.save(event(step, notice, key)));
        return alerts.distributeMissionEvent(event).alertId();
    }

    private MissionEvent event(MissionStep step, Notice notice, String key) {
        Mission mission = step.getMissionTask().getMission();
        var event = new MissionEvent();
        event.setMission(mission);
        event.setMissionStep(step);
        event.setRobot(mission.getRobot());
        event.setEventType(notice.type());
        event.setSeverity(notice.severity());
        event.setSource("ROBOT");
        event.setTitle(notice.title());
        event.setDescription(notice.message());
        event.setSensorType(notice.sensor());
        event.setSensorValue(notice.value());
        event.setSensorUnit(notice.unit());
        event.setOccurredAt(LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC));
        event.setIdempotencyKey(key);
        return event;
    }

    private record Decision(String outcome, String detail, List<Notice> notices) {}

    private record Notice(String type, String severity, String title, String message, String key,
                          String sensor, BigDecimal value, String unit) {}

    private record Reading(boolean requested, boolean judged, boolean unavailable, BigDecimal value,
                           BigDecimal warningThreshold, boolean warning, boolean critical) {
        static Reading notRequested() { return new Reading(false, false, false, null, null, false, false); }
        static Reading missing() { return new Reading(true, false, true, null, null, false, false); }
        static Reading notConfigured(BigDecimal value) { return new Reading(true, false, false, value, null, false, false); }
        static Reading measured(BigDecimal value, BigDecimal warningThreshold, boolean warning, boolean critical) {
            return new Reading(true, true, false, value, warningThreshold, warning, critical);
        }
    }
}
