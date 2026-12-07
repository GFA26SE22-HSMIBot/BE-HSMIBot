package com.hsmibot.workflow.mqtt;

import com.hsmibot.mission.entity.Mission;
import com.hsmibot.mission.entity.MissionStep;
import com.hsmibot.mission.entity.MissionTask;
import com.hsmibot.mission.execution.MissionExecutionService;
import com.hsmibot.robot.entity.Robot;
import com.hsmibot.workflow.entity.GatewayCommand;
import com.hsmibot.workflow.repository.GatewayCommandRepository;
import com.hsmibot.workflow.repository.GatewayMessageRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Retry keeps the original command and stops at expiresAt. The clock moves; nothing sleeps. */
class MqttCommandRetryTest {
    static final Instant START = Instant.parse("2026-11-06T06:00:00Z");
    static final long MISSION_ID = 201L;
    static final long COMMAND_ID = 101L;
    final MutableClock clock = new MutableClock(START);
    final MqttSettings settings = new MqttSettings();
    final GatewayCommandRepository commands = mock(GatewayCommandRepository.class);
    final MissionExecutionService execution = mock(MissionExecutionService.class);
    final JsonMapper json = JsonMapper.builder().build();
    final MqttMediaCoordinator coordinator = mock(MqttMediaCoordinator.class);
    final MqttCommandService mqtt = new MqttCommandService(commands, mock(GatewayMessageRepository.class),
            mock(com.hsmibot.media.repository.MediaRepository.class), execution, settings, new MqttContract(json),
            mock(MqttCancelPublisher.class), coordinator, clock);
    GatewayCommand command;

    @BeforeEach void commandDueAtStart() {
        when(coordinator.forMission(org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.any()))
                .thenAnswer(invocation -> ((java.util.function.Supplier<?>) invocation.getArgument(1)).get());
        settings.setRobotDatabaseId(7L);
        settings.setRetrySeconds(5);
        var robot = new Robot();
        robot.setRobotId(7L);
        var mission = new Mission();
        mission.setMissionId(MISSION_ID);
        mission.setRobot(robot);
        mission.setStatus("RUNNING");
        var task = new MissionTask();
        task.setMission(mission);
        var step = new MissionStep();
        step.setMissionStepId(301L);
        step.setMissionTask(task);
        step.setStepType("CONDITION");
        step.setAction("WAIT");
        step.setStatus("QUEUED");
        command = new GatewayCommand();
        command.setCommandId(COMMAND_ID);
        command.setRobot(robot);
        command.setMissionStep(step);
        command.setAction("WAIT");
        command.setStatus("QUEUED");
        command.setPayload("{}");
        command.setCreatedAt(local(START));
        command.setExpiresAt(local(START.plusSeconds(10)));
        when(execution.lock(MISSION_ID)).thenReturn(mission);
        when(commands.forMission(MISSION_ID)).thenReturn(List.of(command));
        doAnswer(call -> { command.setStatus("EXPIRED"); return null; }).when(execution).expire(command);
    }

    @Test void retryBeforeExpiryRepublishesTheSameCommandAndStopsOnExpiry() {
        var first = mqtt.prepare(MISSION_ID);
        assertThat(commandId(first.payload())).isEqualTo(COMMAND_ID);
        assertThat(json.readTree(first.payload()).path("commands").get(0).path("input").path("duration_seconds").asInt()).isEqualTo(1);
        assertThat(command.getAttempts()).isEqualTo(1);
        assertThat(command.getExpiresAt()).isEqualTo(local(START.plusSeconds(10)));

        clock.advance(Duration.ofSeconds(4));
        assertThat(mqtt.prepare(MISSION_ID)).as("still inside the retry interval").isNull();
        assertThat(command.getAttempts()).isEqualTo(1);

        clock.advance(Duration.ofSeconds(1));
        var second = mqtt.prepare(MISSION_ID);
        assertThat(commandId(second.payload())).isEqualTo(COMMAND_ID);
        assertThat(command.getCommandId()).isEqualTo(COMMAND_ID);
        assertThat(command.getAttempts()).isEqualTo(2);
        assertThat(command.getExpiresAt()).isEqualTo(local(START.plusSeconds(10)));

        clock.advance(Duration.ofSeconds(5));
        assertThat(mqtt.prepare(MISSION_ID)).as("exactly expiresAt").isNull();
        verify(execution).expire(command);

        clock.advance(Duration.ofSeconds(1));
        assertThat(mqtt.prepare(MISSION_ID)).as("after expiresAt").isNull();
        verify(execution).expire(command);
    }

    @Test void anAcknowledgedCommandIsNotRetried() {
        command.setStatus("ACKED");
        command.setDeliveredAt(local(START));
        assertThat(mqtt.prepare(MISSION_ID)).isNull();
        verify(execution, never()).expire(command);
        assertThat(command.getCommandId()).isEqualTo(COMMAND_ID);
    }

    long commandId(String payload) {
        return json.readTree(payload).path("commands").get(0).path("commandId").asLong();
    }

    static LocalDateTime local(Instant instant) { return LocalDateTime.ofInstant(instant, ZoneOffset.UTC); }

    static final class MutableClock extends Clock {
        private Instant instant;
        MutableClock(Instant instant) { this.instant = instant; }
        void advance(Duration step) { instant = instant.plus(step); }
        public Instant instant() { return instant; }
        public ZoneId getZone() { return ZoneOffset.UTC; }
        public Clock withZone(ZoneId zone) { return this; }
    }
}
