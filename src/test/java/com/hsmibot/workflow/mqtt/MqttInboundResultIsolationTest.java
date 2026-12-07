package com.hsmibot.workflow.mqtt;

import com.hsmibot.navigation.LocalizationService;
import com.hsmibot.robot.service.RobotTelemetryService;
import com.hsmibot.robot.service.TeleopService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import java.nio.charset.StandardCharsets;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Cached RESULT_ACK answers skip MqttCommandService so a replay storm cannot monopolize mqtt-inbound. */
class MqttInboundResultIsolationTest {
    static final String RESULT = """
            {"schemaVersion":2,"type":"STEP_RESULT","robotId":"hsmibot","commandId":260,"missionId":177,"missionStepId":299,"status":"FAILED","output":null,"error":"CANCELED_BY_BACKEND"}""";
    static final String ACK = """
            {"schemaVersion":2,"type":"RESULT_ACK","robotId":"hsmibot","commandId":260,"missionId":177,"missionStepId":299,"status":"ACCEPTED"}""";

    final JsonMapper json = JsonMapper.builder().build();
    final MqttSettings settings = new MqttSettings();
    final MqttContract contract = new MqttContract(json);
    final MqttCommandService service = mock(MqttCommandService.class);
    final MqttCancelPublisher cancels = mock(MqttCancelPublisher.class);
    final MqttResultAckCache cache = new MqttResultAckCache();
    final MqttWire wire = mock(MqttWire.class);
    MqttInbound inbound;

    @BeforeEach void inbound() {
        inbound = new MqttInbound(settings, contract, service, cancels, cache,
                mock(RobotTelemetryService.class), mock(TeleopService.class), mock(LocalizationService.class));
    }

    @Test void firstResultPersistsThroughServiceAndRemembersTheAck() {
        when(service.receive(any())).thenReturn(ACK);
        inbound.accept(settings.results(), RESULT.getBytes(StandardCharsets.UTF_8), false, 1, wire);
        verify(service, times(1)).receive(any());
        verify(wire).publish(eq(settings.resultAcks()), eq(ACK), eq(86400L));
        verify(cancels).resolved(260L);
        assertThat(cache.remembered(260L)).isTrue();
    }

    @Test void cachedResultSkipsServiceEntirely() {
        when(service.receive(any())).thenReturn(ACK);
        byte[] payload = RESULT.getBytes(StandardCharsets.UTF_8);
        inbound.accept(settings.results(), payload, false, 1, wire);
        inbound.accept(settings.results(), payload, false, 1, wire);
        verify(service, times(1)).receive(any());
        verify(wire, times(2)).publish(eq(settings.resultAcks()), eq(ACK), eq(86400L));
    }

    @Test void acknowledgeCachedResultIsTrueOnlyAfterRemember() {
        byte[] payload = RESULT.getBytes(StandardCharsets.UTF_8);
        assertThat(inbound.acknowledgeCachedResult(payload, wire)).isFalse();
        verify(wire, never()).publish(any(), any(), anyLong());
        cache.remember(260L, MqttPayloadHashes.hash(contract.parse(payload, "STEP_RESULT")), ACK);
        assertThat(inbound.acknowledgeCachedResult(payload, wire)).isTrue();
        verify(wire).publish(eq(settings.resultAcks()), eq(ACK), eq(86400L));
        verify(service, never()).receive(any());
    }

    @Test void resultCommandIdReadsWireIdentity() {
        assertThat(inbound.resultCommandId(RESULT.getBytes(StandardCharsets.UTF_8))).isEqualTo(260L);
        assertThat(inbound.resultCommandId("not-json".getBytes(StandardCharsets.UTF_8))).isNull();
    }
}
