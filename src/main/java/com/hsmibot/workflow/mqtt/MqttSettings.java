package com.hsmibot.workflow.mqtt;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;
import lombok.Getter;
import lombok.Setter;

@Component
@ConfigurationProperties("app.robot.mqtt")
@Getter @Setter
public class MqttSettings {
    private boolean enabled;
    private Long robotDatabaseId;
    private String uri = "";
    private String username = "";
    private String password = "";
    private String clientId = "hsmibot-backend";
    private String topicPrefix = "hsmibot/v2/robots/hsmibot";
    private int retrySeconds = 5;

    public String commands() { return topicPrefix + "/commands"; }
    public String commandAcks() { return topicPrefix + "/command-acks"; }
    public String results() { return topicPrefix + "/step-results"; }
    public String resultAcks() { return topicPrefix + "/result-acks"; }

    public void validate() {
        if (!enabled) return;
        if (robotDatabaseId == null || robotDatabaseId <= 0 || !uri.startsWith("ssl://")
                || username.isBlank() || password.isBlank() || clientId.isBlank() || retrySeconds < 1
                || !topicPrefix.matches("[A-Za-z0-9_/-]+") || topicPrefix.startsWith("/")
                || topicPrefix.endsWith("/")) {
            throw new IllegalStateException("MQTT requires TLS ssl://, credentials, robot-database-id and concrete topics");
        }
    }
}
