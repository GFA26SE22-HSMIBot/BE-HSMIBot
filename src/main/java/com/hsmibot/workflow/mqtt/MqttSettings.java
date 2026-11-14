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
    // Explicit opt-in feature switch. There is no expiring deadline to renew: every real guard
    // (Robot START/localization, ROS graph, motor lease, Mission validation) lives elsewhere.
    private boolean navigationEnabled;
    // Telemetry is display-only state; it never grants or extends execution authority.
    private int telemetryOnlineSeconds = 5;
    private int telemetryPersistSeconds = 10;
    private int telemetryHistorySeconds = 60;
    private Integer batteryEmptyMillivolts;
    private Integer batteryFullMillivolts;

    public boolean navigationAuthorized() {
        return enabled && navigationEnabled;
    }

    public String commands() { return topicPrefix + "/commands"; }
    public String commandAcks() { return topicPrefix + "/command-acks"; }
    public String results() { return topicPrefix + "/step-results"; }
    public String resultAcks() { return topicPrefix + "/result-acks"; }
    public String cancels() { return topicPrefix + "/cancels"; }
    public String telemetry() { return topicPrefix + "/telemetry"; }
    public String teleop() { return topicPrefix + "/teleop"; }
    public String teleopAcks() { return topicPrefix + "/teleop-acks"; }
    /** Localization operations (SET_INITIAL_POSE, CONFIRM_LOCALIZATION, AUTO_LOCALIZE); never Mission execution. */
    public String operations() { return topicPrefix + "/operations"; }
    public String operationAcks() { return topicPrefix + "/operation-acks"; }
    public String configurationSyncRequests() { return topicPrefix + "/config-sync/requests"; }

    public void validate() {
        if (!enabled) return;
        if (telemetryOnlineSeconds < 2 || telemetryOnlineSeconds > 60 || telemetryPersistSeconds < 1
                || telemetryHistorySeconds < 10 || (batteryEmptyMillivolts == null) != (batteryFullMillivolts == null)
                || (batteryEmptyMillivolts != null && (batteryEmptyMillivolts <= 0 || batteryFullMillivolts <= batteryEmptyMillivolts))) {
            throw new IllegalStateException("MQTT telemetry bounds or battery millivolt range invalid");
        }
        if (robotDatabaseId == null || robotDatabaseId <= 0 || !uri.startsWith("ssl://")
                || username.isBlank() || password.isBlank() || clientId.isBlank() || retrySeconds < 1
                || !topicPrefix.matches("[A-Za-z0-9_/-]+") || topicPrefix.startsWith("/")
                || topicPrefix.endsWith("/")) {
            throw new IllegalStateException("MQTT requires TLS ssl://, credentials, robot-database-id and concrete topics");
        }
    }
}
