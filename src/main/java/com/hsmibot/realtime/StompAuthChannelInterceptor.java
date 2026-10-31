package com.hsmibot.realtime;

import com.hsmibot.house.service.HouseAccess;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.MessageDeliveryException;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.messaging.support.MessageHeaderAccessor;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;
import java.security.Principal;
import java.util.List;

@Component
public class StompAuthChannelInterceptor implements ChannelInterceptor {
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
            throw denied("CLIENT_SEND_DENIED", "Realtime chỉ nhận từ Backend; lệnh nghiệp vụ đi REST.");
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

    private void authorizeSubscribe(StompHeaderAccessor accessor) {
        Principal user = accessor.getUser();
        if (!(user instanceof JwtAuthenticationToken jwt) || jwt.getToken() == null) {
            throw denied("UNAUTHORIZED", "Vui lòng đăng nhập lại.");
        }
        var target = StompDestinations.parse(accessor.getDestination())
                .orElseThrow(() -> denied("FORBIDDEN", "Destination realtime không được phép."));
        try {
            access.member(Long.parseLong(jwt.getToken().getSubject()), target.houseId());
        } catch (RuntimeException e) {
            throw denied("FORBIDDEN", "Bạn không có quyền truy cập nhà này.");
        }
    }

    private static MessageDeliveryException denied(String code, String message) {
        return new MessageDeliveryException(code + ": " + message);
    }
}
