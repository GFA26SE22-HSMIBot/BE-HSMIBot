package com.hsmibot.robot.service;

import com.hsmibot.common.api.ApiException;
import com.hsmibot.house.service.HouseAccess;
import com.hsmibot.robot.api.TeleopRequest;
import com.hsmibot.robot.repository.RobotRepository;
import com.hsmibot.workflow.mqtt.MqttSettings;
import com.hsmibot.workflow.mqtt.MqttWire;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;

@Service
public class TeleopService {
    private static final Logger log = LoggerFactory.getLogger(TeleopService.class);
    private final HouseAccess access;
    private final RobotRepository robots;
    private final MqttSettings mqttSettings;
    private final ObjectProvider<MqttWire> mqttWires;
    private final JsonMapper json = JsonMapper.builder().build();

    public TeleopService(HouseAccess access, RobotRepository robots,
                         MqttSettings mqttSettings, ObjectProvider<MqttWire> mqttWires) {
        this.access = access;
        this.robots = robots;
        this.mqttSettings = mqttSettings;
        this.mqttWires = mqttWires;
    }

    public void dispatchTeleop(Long accountId, Long houseId, TeleopRequest req) {
        access.member(accountId, houseId);

        double lx = req.linearX();
        double az = req.angularZ();
        if (Math.abs(lx) > 0.2001 || Math.abs(az) > 0.5001) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VELOCITY_LIMIT_EXCEEDED",
                    "Vận tốc vượt quá giới hạn an toàn (|linear.x| <= 0.20 m/s, |angular.z| <= 0.50 rad/s).");
        }

        // Build wire payload
        var node = json.createObjectNode()
                .put("schemaVersion", 2)
                .put("type", "TELEOP")
                .put("robotId", "hsmibot")
                .put("sentAt", Instant.now().toString());
        var lin = node.putObject("linear");
        lin.put("x", lx).put("y", 0.0).put("z", 0.0);
        var ang = node.putObject("angular");
        ang.put("x", 0.0).put("y", 0.0).put("z", az);

        String payload = node.toString();

        var wire = mqttWires.getIfAvailable();
        if (wire != null && wire.ready()) {
            wire.publish(mqttSettings.teleop(), payload, 1);
        } else {
            log.debug("Teleop MQTT wire unavailable; teleop command not forwarded over MQTT.");
        }
    }
}
