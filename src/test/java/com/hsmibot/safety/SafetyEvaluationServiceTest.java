package com.hsmibot.safety;

import com.hsmibot.alert.api.AlertDispatchResponse;
import com.hsmibot.alert.service.AlertDistributionService;
import com.hsmibot.house.entity.House;
import com.hsmibot.house.entity.SensorThreshold;
import com.hsmibot.house.repository.SensorThresholdRepository;
import com.hsmibot.mission.entity.Mission;
import com.hsmibot.mission.entity.MissionEvent;
import com.hsmibot.mission.entity.MissionStep;
import com.hsmibot.mission.entity.MissionTask;
import com.hsmibot.mission.repository.MissionEventRepository;
import com.hsmibot.robot.entity.Robot;
import com.hsmibot.safety.entity.SafetyEvaluation;
import com.hsmibot.safety.repository.SafetyEvaluationRepository;
import com.hsmibot.safety.service.SafetyEvaluationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class SafetyEvaluationServiceTest {
    private final List<SafetyEvaluation> rows = new ArrayList<>();
    private final Map<String, MissionEvent> events = new HashMap<>();
    private final List<String> published = new ArrayList<>();
    private SensorThresholdRepository thresholds;
    private SafetyEvaluationService service;
    private long stepIds = 1;

    @BeforeEach
    void setUp() {
        var states = mock(SafetyEvaluationRepository.class);
        thresholds = mock(SensorThresholdRepository.class);
        var eventRepo = mock(MissionEventRepository.class);
        var alerts = mock(AlertDistributionService.class);
        when(states.existsByMissionStep_MissionStepId(any())).thenAnswer(call ->
                rows.stream().anyMatch(row -> row.getMissionStep().getMissionStepId().equals(call.getArgument(0))));
        when(states.findByMission_MissionId(any())).thenAnswer(call ->
                rows.stream().filter(row -> row.getMission().getMissionId().equals(call.getArgument(0))).toList());
        when(states.save(any())).thenAnswer(call -> { rows.add(call.getArgument(0)); return call.getArgument(0); });
        when(eventRepo.findByIdempotencyKey(any())).thenAnswer(call -> Optional.ofNullable(events.get(call.getArgument(0))));
        when(eventRepo.save(any())).thenAnswer(call -> {
            MissionEvent event = call.getArgument(0);
            event.setMissionEventId((long) events.size() + 1);
            events.put(event.getIdempotencyKey(), event);
            return event;
        });
        when(alerts.distributeMissionEvent(any())).thenAnswer(call -> {
            MissionEvent event = call.getArgument(0);
            published.add(event.getEventType() + ":" + event.getSensorType());
            return new AlertDispatchResponse(event.getMissionEventId(), 10L, 1, false, false, null);
        });
        var rules = new SafetyRules();
        service = new SafetyEvaluationService(states, thresholds, eventRepo, alerts, rules, new JsonMapper(),
                Clock.fixed(Instant.parse("2026-11-02T09:00:00Z"), ZoneOffset.UTC));
        when(thresholds.findByHouseHouseIdAndMetric(any(), any())).thenReturn(Optional.empty());
    }

    @Test void oneAbnormalSmokeReadingAlertsBeforeAnythingElse() {
        threshold("SMOKE", "ADC_COUNT", 500, 700);
        threshold("TEMPERATURE", "CELSIUS", 50, 65);
        service.afterStep(step("COMPLETED", output(550, 30), null));
        assertThat(published).containsExactly("SMOKE_DETECTED:SMOKE");
        assertThat(rows).singleElement().extracting(SafetyEvaluation::getOutcome).isEqualTo(SafetyEvaluation.ALERTED);
    }

    @Test void smokeAndTemperatureTogetherBecomeOneFireAlert() {
        threshold("SMOKE", "ADC_COUNT", 500, 700);
        threshold("TEMPERATURE", "CELSIUS", 50, 65);
        service.afterStep(step("COMPLETED", output(750, 70), null));
        assertThat(published).containsExactly("FIRE_RISK_DETECTED:FIRE");
    }

    @Test void repeatedStepResultDoesNotAlertTwice() {
        threshold("SMOKE", "ADC_COUNT", 500, 700);
        MissionStep step = step("COMPLETED", output(800, 20), null);
        service.afterStep(step);
        service.afterStep(step);
        assertThat(published).containsExactly("SMOKE_DETECTED:SMOKE");
    }

    @Test void temperatureFailureAlertsImmediatelyAndDoesNotInventSmoke() {
        service.afterStep(step("FAILED", null, SafetyEvaluationService.TEMPERATURE_UNAVAILABLE));
        assertThat(published).containsExactly("SENSOR_UNAVAILABLE:TEMPERATURE");
        assertThat(events.values()).singleElement().extracting(MissionEvent::getDescription).isEqualTo("DHT22 không trả nhiệt độ.");
    }

    @Test void otherFailureIsSensorUnavailableWithoutNamingDht22() {
        service.afterStep(step("FAILED", null, "EXECUTION_TIMEOUT"));
        assertThat(published).containsExactly("SENSOR_UNAVAILABLE:ENVIRONMENT");
        assertThat(events.values().iterator().next().getDescription()).doesNotContain("DHT22");
    }

    @Test void cleanMissionAlertsOnceAfterCompletion() {
        threshold("SMOKE", "ADC_COUNT", 500, 700);
        threshold("TEMPERATURE", "CELSIUS", 50, 65);
        MissionStep step = step("COMPLETED", output(120, 28), null);
        service.afterStep(step);
        assertThat(published).isEmpty();
        service.onMissionCompleted(step.getMissionTask().getMission());
        service.onMissionCompleted(step.getMissionTask().getMission());
        assertThat(published).containsExactly("ENVIRONMENT_NORMAL:ENVIRONMENT");
    }

    @Test void abnormalMissionDoesNotSendAllClear() {
        threshold("SMOKE", "ADC_COUNT", 500, 700);
        MissionStep step = step("COMPLETED", output(900, 25), null);
        service.afterStep(step);
        service.onMissionCompleted(step.getMissionTask().getMission());
        assertThat(published).containsExactly("SMOKE_DETECTED:SMOKE");
    }

    @Test void missingThresholdDoesNotAlertOrClaimNormal() {
        MissionStep step = step("COMPLETED", output(900, 80), null);
        service.afterStep(step);
        service.onMissionCompleted(step.getMissionTask().getMission());
        assertThat(published).isEmpty();
        assertThat(rows).singleElement().extracting(SafetyEvaluation::getOutcome).isEqualTo(SafetyEvaluation.UNEVALUATED);
    }

    @Test void humidityFailureNamesHumidityAndDoesNotJudgeSmoke() {
        service.afterStep(step("FAILED", null, SafetyEvaluationService.HUMIDITY_UNAVAILABLE));
        assertThat(published).containsExactly("SENSOR_UNAVAILABLE:HUMIDITY");
        assertThat(events.values()).singleElement().extracting(MissionEvent::getDescription).isEqualTo("DHT22 không trả độ ẩm.");
    }

    @Test void wrongUnitIsNotCompared() {
        threshold("SMOKE", "PPM", 10, 20);
        service.afterStep(step("COMPLETED", output(900, 20), null));
        service.onMissionCompleted(rows.getFirst().getMission());
        assertThat(published).isEmpty();
        assertThat(rows).singleElement().extracting(SafetyEvaluation::getOutcome).isEqualTo(SafetyEvaluation.UNEVALUATED);
    }

    @Test void disabledThresholdIsIgnored() {
        var threshold = new SensorThreshold();
        threshold.setUnit("ADC_COUNT");
        threshold.setWarningValue(new BigDecimal("100"));
        threshold.setCriticalValue(new BigDecimal("200"));
        threshold.setEnabled(false);
        when(thresholds.findByHouseHouseIdAndMetric(10L, "SMOKE")).thenReturn(Optional.of(threshold));
        service.afterStep(step("COMPLETED", output(900, 20), null));
        assertThat(published).isEmpty();
    }

    @Test void smokeThenTemperatureOnLaterMissionsStaySeparateAlerts() {
        threshold("SMOKE", "ADC_COUNT", 500, 700);
        threshold("TEMPERATURE", "CELSIUS", 50, 65);
        service.afterStep(step("COMPLETED", output(800, 25), null));
        service.afterStep(step("COMPLETED", output(100, 70), null));
        assertThat(published).containsExactly("SMOKE_DETECTED:SMOKE", "TEMPERATURE_HIGH:TEMPERATURE");
    }

    @Test void aStepThatIsNotEnvironmentDoesNotChangeSafetyState() {
        threshold("SMOKE", "ADC_COUNT", 500, 700);
        MissionStep move = step("COMPLETED", output(900, 80), null);
        move.setAction("MOVE_TO_POINT");
        service.afterStep(move);
        service.onMissionCompleted(move.getMissionTask().getMission());
        assertThat(rows).isEmpty();
        assertThat(published).isEmpty();
    }

    @Test void lowerReadingIsTheHazardOnlyWhenComparisonIsInverted() {
        assertThat(SafetyEvaluationService.hits(new BigDecimal("400"), new BigDecimal("500"), SafetyRules.Comparison.GTE)).isFalse();
        assertThat(SafetyEvaluationService.hits(new BigDecimal("400"), new BigDecimal("500"), SafetyRules.Comparison.LTE)).isTrue();
    }

    private void threshold(String metric, String unit, int warning, int critical) {
        var threshold = new SensorThreshold();
        threshold.setMetric(metric);
        threshold.setUnit(unit);
        threshold.setWarningValue(BigDecimal.valueOf(warning));
        threshold.setCriticalValue(BigDecimal.valueOf(critical));
        threshold.setEnabled(true);
        when(thresholds.findByHouseHouseIdAndMetric(10L, metric)).thenReturn(Optional.of(threshold));
    }

    private MissionStep step(String status, String output, String error) {
        var house = new House();
        house.setHouseId(10L);
        var robot = new Robot();
        robot.setRobotId(7L);
        robot.setHouse(house);
        var mission = new Mission();
        mission.setMissionId(3L);
        mission.setRobot(robot);
        var task = new MissionTask();
        task.setMission(mission);
        var step = new MissionStep();
        step.setMissionStepId(stepIds++);
        step.setMissionTask(task);
        step.setAction("READ_ENVIRONMENT");
        step.setStatus(status);
        step.setOutputData(output);
        step.setErrorMessage(error);
        return step;
    }

    private static String output(int smoke, double temperature) {
        ObjectNode node = new JsonMapper().createObjectNode();
        node.put("action", "READ_ENVIRONMENT");
        node.putArray("sensors").add("SMOKE").add("TEMPERATURE");
        node.put("sample_count", 3);
        node.put("smoke", smoke);
        node.put("temperature", temperature);
        node.put("humidity", 40);
        node.put("air_quality_raw", 100);
        return node.toString();
    }
}
