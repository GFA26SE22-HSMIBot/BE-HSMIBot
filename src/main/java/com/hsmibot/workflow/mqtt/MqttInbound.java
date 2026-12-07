package com.hsmibot.workflow.mqtt;

import com.hsmibot.navigation.LocalizationService;
import com.hsmibot.robot.service.RobotTelemetryService;
import com.hsmibot.robot.service.TeleopService;
import org.springframework.stereotype.Component;

@Component
public class MqttInbound {
    private static final org.slf4j.Logger timingLog=org.slf4j.LoggerFactory.getLogger(MqttInbound.class);
    private final MqttSettings settings;
    private final MqttContract contract;
    private final MqttCommandService service;
    private final MqttCancelPublisher cancels;
    private final RobotTelemetryService telemetry;
    private final TeleopService teleop;
    private final LocalizationService localization;
    public MqttInbound(MqttSettings settings, MqttContract contract, MqttCommandService service,
            MqttCancelPublisher cancels, RobotTelemetryService telemetry, TeleopService teleop, LocalizationService localization) {
        this.settings=settings; this.contract=contract; this.service=service; this.cancels=cancels; this.telemetry=telemetry; this.teleop=teleop;
        this.localization=localization;
    }
    @org.springframework.transaction.annotation.Transactional(propagation=org.springframework.transaction.annotation.Propagation.NEVER)
    public void accept(String topic, byte[] payload, boolean retained, int qos, MqttWire wire) {
        // Telemetry is QoS 0 latest-state and never touches execution state.
        if (settings.telemetry().equals(topic)) { telemetry.accept(payload, retained); return; }
        if (settings.teleopAcks().equals(topic)) { teleop.acceptAck(payload, retained, qos); return; }
        // Localization ACKs only update the in-memory request registry, never Mission execution.
        if (settings.operationAcks().equals(topic)) { localization.acceptAck(payload, retained, qos); return; }
        if (retained || qos != 1) throw MqttContract.invalid();
        String type;
        if (settings.commandAcks().equals(topic)) type="COMMAND_ACK";
        else if (settings.results().equals(topic)) type="STEP_RESULT";
        else throw MqttContract.invalid();
        var n=contract.parse(payload,type);
        // service is a separate Spring transaction proxy: commit (including flush) precedes publish.
        long receiveStarted=System.nanoTime();
        String ack=service.receive(n);
        timingLog.info("mission_mqtt_inbound missionId={} commandId={} type={} persistedMs={} receivedAtEpochMs={}",
                n.path("missionId").asLong(),n.path("commandId").asLong(),type,
                java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-receiveStarted),System.currentTimeMillis());
        if (ack!=null) {
            cancels.resolved(n.path("commandId").asLong());
            wire.publish(settings.resultAcks(),ack,86400);
        }
    }
}
