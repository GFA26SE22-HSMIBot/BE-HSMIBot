package com.hsmibot.robot;

import com.hsmibot.common.api.ApiException;
import com.hsmibot.robot.api.RobotVisionController;
import com.hsmibot.robot.service.RobotCameraAccess;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.jwt.Jwt;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class RobotVisionControllerTest {
    private static final String KEY = "test-signing-key-for-vision-ticket";
    private final RobotCameraAccess access = mock(RobotCameraAccess.class);
    private final RobotVisionController controller = new RobotVisionController(access, KEY);
    private final Jwt jwt = Jwt.withTokenValue("test").header("alg", "HS256").subject("42").build();

    @Test
    void issuesShortLivedRobotScopedTicketWithAiSignatureFormat() throws Exception {
        var response = controller.ticket(jwt, 5L);
        verify(access).requireViewable(42L, 5L);
        assertThat(response.getHeaders().getCacheControl()).isEqualTo("no-store");
        var ticket = response.getBody().data();
        String[] parsed = ticket.token().split("\\.");
        assertThat(parsed).hasSize(4);
        assertThat(parsed[0]).isEqualTo("5");
        assertThat(Instant.ofEpochSecond(Long.parseLong(parsed[1]))).isEqualTo(ticket.expiresAt());
        assertThat(ticket.expiresAt()).isBetween(Instant.now().plusSeconds(110), Instant.now().plusSeconds(120));

        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(KEY.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        String encoded = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(mac.doFinal(String.join(".", parsed[0], parsed[1], parsed[2])
                        .getBytes(StandardCharsets.UTF_8)));
        assertThat(parsed[3]).isEqualTo(encoded);
    }

    @Test
    void deniesTicketWhenCameraPermissionIsDenied() {
        doThrow(new ApiException(HttpStatus.FORBIDDEN, "HOUSE_POLICY_DENIED", "Denied"))
                .when(access).requireViewable(42L, 5L);
        assertThatThrownBy(() -> controller.ticket(jwt, 5L)).isInstanceOf(ApiException.class);
    }
}
