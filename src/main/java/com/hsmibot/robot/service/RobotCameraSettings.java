package com.hsmibot.robot.service;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;
import java.time.Duration;

/**
 * The robot camera's MJPEG source comes only from server configuration (never from a request),
 * so clients cannot make the Backend fetch an arbitrary URL. An empty streamUrl disables live view.
 */
@Component
@ConfigurationProperties("app.robot.camera")
@Getter @Setter
public class RobotCameraSettings {
    /** Robot MJPEG endpoint over the tailnet, e.g. http://&lt;pi-tailscale-ip&gt;:8081/stream. */
    private String streamUrl = "";
    /** Database ID of the robot that owns streamUrl; one camera per Backend, like MQTT. */
    private Long robotDatabaseId;
    private Duration connectTimeout = Duration.ofSeconds(3);
    /** Upstream read and first-frame bound; a silent camera ends the stream. */
    private Duration frameTimeout = Duration.ofSeconds(5);
    /** Viewers reconnect after this, re-checking JWT and House policy. */
    private Duration maxSession = Duration.ofMinutes(10);
    private int maxViewers = 4;
    private int maxFrameBytes = 2 * 1024 * 1024;

    public boolean serves(Long robotId) {
        return streamUrl != null && !streamUrl.isBlank() && robotId != null && robotId.equals(robotDatabaseId);
    }
}
