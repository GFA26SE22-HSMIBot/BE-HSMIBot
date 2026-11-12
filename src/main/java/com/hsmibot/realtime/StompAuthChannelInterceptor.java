package com.hsmibot.realtime;

import com.hsmibot.house.service.HouseAccess;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.MessageDeliveryException;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.messaging.support.MessageHeaderAccessor;
import com.hsmibot.robot.service.TeleopService;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;
import java.security.Principal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

@Component
public class StompAuthChannelInterceptor implements ChannelInterceptor {
    // Not the authority: TeleopService re-checks membership through its admission, which revocation clears.
    // A shorter window puts a database round trip on the receiving thread, ahead of a 350 ms Teleop frame.
    public static final long AUTH_CACHE_SECONDS = Duration.ofNanos(TeleopService.ADMISSION_TTL_NANOS).toSeconds();
    private final JwtDecoder jwtDecoder;
    private final HouseAccess access;

    public StompAuthChannelInterceptor(JwtDecoder jwtDecoder, HouseAccess access) {
        this.jwtDecoder = jwtDecoder;
        this.access = access;
    }

    @Override
    public Message<?> preSend(Message<?> message, MessageChannel channel) {
        StompHeaderAccessor accessor = MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor.class);
        if (accessor == null || accessor.getCommand() == null) return message;
        StompCommand command = accessor.getCommand();
        if (command == StompCommand.CONNECT) {
            accessor.setUser(authenticate(accessor));
            return message;
        }
        if (command == StompCommand.SEND) {
            // Runs on the receiving thread, before the inbound executor queue and the membership check,
            // so Teleop ages a frame from its real arrival. Always overwritten: a client cannot supply it.
            long ingressNanos = System.nanoTime();
            if (accessor.isMutable()) {
                accessor.setHeader(TeleopService.INGRESS_HEADER, ingressNanos);
            } else {
                accessor = StompHeaderAccessor.wrap(message);
                accessor.setHeader(TeleopService.INGRESS_HEADER, ingressNanos);
                message = MessageBuilder.createMessage(message.getPayload(), accessor.getMessageHeaders());
            }
            authorizeSend(accessor);
            return message;
        }
        if (command == StompCommand.SUBSCRIBE) {
            authorizeSubscribe(accessor);
        }
        return message;
    }

    private Principal authenticate(StompHeaderAccessor accessor) {
        String header = accessor.getFirstNativeHeader("Authorization");
        if (header == null || header.isBlank()) header = accessor.getFirstNativeHeader("access-token");
        if (header == null || header.isBlank()) throw denied("UNAUTHORIZED", "Vui lòng đăng nhập lại.");
        String token = header.startsWith("Bearer ") ? header.substring(7).trim() : header.trim();
        try {
            var jwt = jwtDecoder.decode(token);
            long accountId = Long.parseLong(jwt.getSubject());
            access.account(accountId);
            return new JwtAuthenticationToken(jwt, List.of());
        } catch (RuntimeException e) {
            throw denied("UNAUTHORIZED", "Vui lòng đăng nhập lại.");
        }
    }

    private static final java.util.regex.Pattern TELEOP_DEST = java.util.regex.Pattern.compile("^/app/houses/(\\d+)/teleop.*$");

    private void authorizeSend(StompHeaderAccessor accessor) {
        Principal user = accessor.getUser();
        if (!(user instanceof JwtAuthenticationToken jwt) || jwt.getToken() == null) {
            throw denied("UNAUTHORIZED", "Vui lòng đăng nhập lại.");
        }
        String dest = accessor.getDestination();
        if (dest != null) {
            var matcher = TELEOP_DEST.matcher(dest);
            if (matcher.matches()) {
                long accountId = Long.parseLong(jwt.getToken().getSubject());
                long houseId = Long.parseLong(matcher.group(1));
                if (isCachedMember(accessor, accountId, houseId)) {
                    return;
                }
                try {
                    access.member(accountId, houseId);
                    cacheMember(accessor, accountId, houseId);
                    return;
                } catch (RuntimeException e) {
                    throw denied("FORBIDDEN", "Bạn không có quyền điều khiển Robot trong nhà này.");
                }
            }
        }
        throw denied("CLIENT_SEND_DENIED", "Realtime chỉ nhận từ Backend; lệnh nghiệp vụ đi REST.");
    }

    private void authorizeSubscribe(StompHeaderAccessor accessor) {
        Principal user = accessor.getUser();
        if (!(user instanceof JwtAuthenticationToken jwt) || jwt.getToken() == null) {
            throw denied("UNAUTHORIZED", "Vui lòng đăng nhập lại.");
        }
        var target = StompDestinations.parse(accessor.getDestination())
                .orElseThrow(() -> denied("FORBIDDEN", "Destination realtime không được phép."));
        long accountId = Long.parseLong(jwt.getToken().getSubject());
        try {
            access.member(accountId, target.houseId());
            cacheMember(accessor, accountId, target.houseId());
        } catch (RuntimeException e) {
            throw denied("FORBIDDEN", "Bạn không có quyền truy cập nhà này.");
        }
    }

    private static boolean isCachedMember(StompHeaderAccessor accessor, long accountId, long houseId) {
        Map<String, Object> attrs = accessor.getSessionAttributes();
        if (attrs == null) return false;
        Object val = attrs.get("teleop.member." + accountId + "." + houseId);
        return val instanceof Instant expiry && expiry.isAfter(Instant.now());
    }

    private static void cacheMember(StompHeaderAccessor accessor, long accountId, long houseId) {
        Map<String, Object> attrs = accessor.getSessionAttributes();
        if (attrs != null) {
            attrs.put("teleop.member." + accountId + "." + houseId, Instant.now().plusSeconds(AUTH_CACHE_SECONDS));
        }
    }

    private static MessageDeliveryException denied(String code, String message) {
        return new MessageDeliveryException(code + ": " + message);
    }
}
