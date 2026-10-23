package com.hsmibot.workflow.mqtt;

public interface MqttWire {
    boolean ready();
    void publish(String topic, String payload, long expirySeconds);
}
