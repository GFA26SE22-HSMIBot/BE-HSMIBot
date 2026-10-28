package com.hsmibot.workflow.service;
import org.springframework.stereotype.Component;
import org.springframework.beans.factory.annotation.Value;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import static com.hsmibot.house.service.HouseAccess.error;
@Component
public class GatewayCredentials {
 private final String secret;
 public GatewayCredentials(@Value("${app.robot.gateway.shared-secret:}") String secret){this.secret=secret;}
 public void validateKey(String provided){if(secret.isBlank()||provided==null||!MessageDigest.isEqual(secret.getBytes(StandardCharsets.UTF_8),provided.getBytes(StandardCharsets.UTF_8)))throw error(401,"GATEWAY_UNAUTHORIZED","Robot Gateway credential không hợp lệ.");}
}
