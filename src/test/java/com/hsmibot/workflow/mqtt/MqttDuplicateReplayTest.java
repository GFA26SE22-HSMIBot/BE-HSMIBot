package com.hsmibot.workflow.mqtt;

import com.hsmibot.common.api.ApiException;
import com.hsmibot.mission.entity.Mission;
import com.hsmibot.mission.entity.MissionStep;
import com.hsmibot.mission.entity.MissionTask;
import com.hsmibot.mission.execution.MissionExecutionService;
import com.hsmibot.robot.entity.Robot;
import com.hsmibot.workflow.entity.GatewayCommand;
import com.hsmibot.workflow.entity.GatewayMessage;
import com.hsmibot.workflow.repository.GatewayCommandRepository;
import com.hsmibot.workflow.repository.GatewayMessageRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.Optional;
import java.util.TreeMap;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** A stored receipt is answered without the mission/media lock that stalled the MQTT thread. */
class MqttDuplicateReplayTest {
    static final long COMMAND_ID = 243L;
    final JsonMapper json = JsonMapper.builder().build();
    final GatewayCommandRepository commands = mock(GatewayCommandRepository.class);
    final GatewayMessageRepository messages = mock(GatewayMessageRepository.class);
    final MqttMediaCoordinator coordinator = mock(MqttMediaCoordinator.class);
    final MqttContract contract = new MqttContract(json);
    final MqttCommandService mqtt = new MqttCommandService(commands, messages,
            mock(com.hsmibot.media.repository.MediaRepository.class), mock(MissionExecutionService.class),
            new MqttSettings(), contract, mock(MqttCancelPublisher.class), coordinator,
            Clock.fixed(Instant.parse("2026-12-07T12:00:00Z"), ZoneOffset.UTC));
    JsonNode result;

    @BeforeEach void storedResult() {
        var robot = new Robot();
        robot.setRobotId(9L);
        var mission = new Mission();
        mission.setMissionId(170L);
        mission.setRobot(robot);
        var task = new MissionTask();
        task.setMission(mission);
        var step = new MissionStep();
        step.setMissionStepId(280L);
        step.setMissionTask(task);
        var command = new GatewayCommand();
        command.setCommandId(COMMAND_ID);
        command.setRobot(robot);
        command.setMissionStep(step);
        result = json.readTree("""
                {"schemaVersion":2,"type":"STEP_RESULT","robotId":"hsmibot","commandId":243,"missionId":170,"missionStepId":280,"status":"SUCCEEDED","output":{},"error":null}""");
        var receipt = new GatewayMessage();
        receipt.setMessageId("mqtt:result:" + COMMAND_ID);
        receipt.setPayloadHash(hash(result));
        when(messages.findByMessageId("mqtt:result:" + COMMAND_ID)).thenReturn(Optional.of(receipt));
        when(commands.findForReplay(COMMAND_ID)).thenReturn(Optional.of(command));
    }

    @Test void aMatchingResultSkipsTheMissionLockAndRepeatsTheAck() {
        var ack = json.readTree(mqtt.receive(result));
        assertThat(ack.path("type").asText()).isEqualTo("RESULT_ACK");
        assertThat(ack.path("commandId").asLong()).isEqualTo(COMMAND_ID);
        assertThat(ack.path("status").asText()).isEqualTo("ACCEPTED");
        verify(coordinator, never()).forCommand(org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.any());
    }

    @Test void aDifferentPayloadConflictsWithoutTheMissionLock() {
        var other = result.deepCopy();
        ((tools.jackson.databind.node.ObjectNode) other).put("status", "FAILED");
        assertThatThrownBy(() -> mqtt.receive(other)).isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).code()).isEqualTo("MQTT_RESULT_CONFLICT");
        verify(coordinator, never()).forCommand(org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.any());
    }

    @Test void theFirstDeliveryStillEntersTheLockedPath() {
        when(messages.findByMessageId("mqtt:result:" + COMMAND_ID)).thenReturn(Optional.empty());
        when(coordinator.forCommand(org.mockito.ArgumentMatchers.eq(COMMAND_ID), org.mockito.ArgumentMatchers.any()))
                .thenReturn("locked");
        assertThat(mqtt.receive(result)).isEqualTo("locked");
    }

    private static String hash(JsonNode n) {
        var sorted = new TreeMap<String, JsonNode>();
        n.properties().forEach(e -> sorted.put(e.getKey(), e.getValue()));
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(sorted.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
