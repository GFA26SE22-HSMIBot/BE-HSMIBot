package com.hsmibot.workflow.mqtt;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@Component
@ConditionalOnProperty(name="app.robot.mqtt.enabled",havingValue="true")
public class MqttOutbox {
    private static final Logger log=LoggerFactory.getLogger(MqttOutbox.class);
    private final MqttCommandService service;
    private final MqttWire wire;
    private final MqttSettings settings;
    public MqttOutbox(MqttCommandService service,MqttWire wire,MqttSettings settings) {
        this.service=service; this.wire=wire; this.settings=settings;
    }
    @Scheduled(fixedDelayString="${app.robot.mqtt.scan-delay-ms:1000}")
    @org.springframework.transaction.annotation.Transactional(propagation=org.springframework.transaction.annotation.Propagation.NEVER)
    public void drain() {
        boolean connected=wire.ready();
        for (Long missionId:service.pending()) {
            try {
                var publication=service.prepare(missionId,connected); // database commit before any network I/O
                if (publication!=null) {
                    log.info("MQTT commands mission {} payload {}",missionId,publication.payload());
                    wire.publish(settings.commands(),publication.payload(),publication.expirySeconds());
                }
            } catch (RuntimeException e) {
                // Do not log credentials or arbitrary exception text. Retry the committed rows.
                log.warn("MQTT mission {} delivery deferred ({})",missionId,e.getClass().getSimpleName());
            }
        }
    }
}
