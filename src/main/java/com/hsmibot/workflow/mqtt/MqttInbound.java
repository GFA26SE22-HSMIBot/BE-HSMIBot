package com.hsmibot.workflow.mqtt;

import org.springframework.stereotype.Component;

@Component
public class MqttInbound {
    private final MqttSettings settings;
    private final MqttContract contract;
    private final MqttCommandService service;
    public MqttInbound(MqttSettings settings, MqttContract contract, MqttCommandService service) {
        this.settings=settings; this.contract=contract; this.service=service;
    }
    @org.springframework.transaction.annotation.Transactional(propagation=org.springframework.transaction.annotation.Propagation.NEVER)
    public void accept(String topic, byte[] payload, boolean retained, int qos, MqttWire wire) {
        if (retained || qos != 1) throw MqttContract.invalid();
        String type;
        if (settings.commandAcks().equals(topic)) type="COMMAND_ACK";
        else if (settings.results().equals(topic)) type="STEP_RESULT";
        else throw MqttContract.invalid();
        var n=contract.parse(payload,type);
        // service is a separate Spring transaction proxy: commit (including flush) precedes publish.
        String ack=service.receive(n);
        if (ack!=null) wire.publish(settings.resultAcks(),ack,86400);
    }
}
