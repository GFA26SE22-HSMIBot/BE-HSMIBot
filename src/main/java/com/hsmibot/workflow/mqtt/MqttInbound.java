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
    private final MqttResultAckCache resultAcks;
    private final RobotTelemetryService telemetry;
    private final TeleopService teleop;
    private final LocalizationService localization;
    public MqttInbound(MqttSettings settings, MqttContract contract, MqttCommandService service,
            MqttCancelPublisher cancels, MqttResultAckCache resultAcks, RobotTelemetryService telemetry, TeleopService teleop,
            LocalizationService localization) {
        this.settings=settings; this.contract=contract; this.service=service; this.cancels=cancels; this.resultAcks=resultAcks;
        this.telemetry=telemetry; this.teleop=teleop;
        this.localization=localization;
    }
    /**
     * Cache hit: publish RESULT_ACK without queueing the mqtt-inbound DB path.
     * @return true when the message is fully handled (caller must MQTT-PUBACK)
     */
    public boolean acknowledgeCachedResult(byte[] payload, MqttWire wire) {
        var n=contract.parse(payload,"STEP_RESULT");
        String hash=MqttPayloadHashes.hash(n);
        String ack=resultAcks.lookup(n.path("commandId").asLong(),hash);
        if (ack==null) return false;
        cancels.resolved(n.path("commandId").asLong());
        wire.publish(settings.resultAcks(),ack,86400);
        return true;
    }
    /** Best-effort commandId for STEP_RESULT coalesce; null means "do not coalesce". */
    public Long resultCommandId(byte[] payload) {
        try {
            var n=contract.parse(payload,"STEP_RESULT");
            if (!n.path("commandId").isIntegralNumber()) return null;
            return n.path("commandId").asLong();
        } catch (RuntimeException e) {
            return null;
        }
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
        if ("STEP_RESULT".equals(type)) {
            String hash=MqttPayloadHashes.hash(n);
            String cached=resultAcks.lookup(n.path("commandId").asLong(),hash);
            if (cached!=null) {
                cancels.resolved(n.path("commandId").asLong());
                wire.publish(settings.resultAcks(),cached,86400);
                return;
            }
        }
        // service is a separate Spring transaction proxy: commit (including flush) precedes publish.
        long receiveStarted=System.nanoTime();
        String ack=service.receive(n);
        timingLog.info("mission_mqtt_inbound missionId={} commandId={} type={} persistedMs={} receivedAtEpochMs={}",
                n.path("missionId").asLong(),n.path("commandId").asLong(),type,
                java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-receiveStarted),System.currentTimeMillis());
        if (ack!=null) {
            cancels.resolved(n.path("commandId").asLong());
            if ("STEP_RESULT".equals(type)) resultAcks.remember(n.path("commandId").asLong(),MqttPayloadHashes.hash(n),ack);
            wire.publish(settings.resultAcks(),ack,86400);
        }
    }
}
