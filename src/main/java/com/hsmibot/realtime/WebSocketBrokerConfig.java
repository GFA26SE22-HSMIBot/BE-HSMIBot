package com.hsmibot.realtime;

import com.hsmibot.auth.config.AuthProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.messaging.simp.config.ChannelRegistration;
import org.springframework.messaging.simp.config.MessageBrokerRegistry;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.web.socket.config.annotation.EnableWebSocketMessageBroker;
import org.springframework.web.socket.config.annotation.StompEndpointRegistry;
import org.springframework.web.socket.config.annotation.WebSocketMessageBrokerConfigurer;

@Configuration
@EnableWebSocketMessageBroker
public class WebSocketBrokerConfig implements WebSocketMessageBrokerConfigurer {
    private final AuthProperties auth;
    private final StompAuthChannelInterceptor interceptor;
    private final TaskScheduler stompBrokerScheduler;

    public WebSocketBrokerConfig(AuthProperties auth, StompAuthChannelInterceptor interceptor,
            @org.springframework.beans.factory.annotation.Qualifier("stompBrokerScheduler") TaskScheduler stompBrokerScheduler) {
        this.auth = auth;
        this.interceptor = interceptor;
        this.stompBrokerScheduler = stompBrokerScheduler;
    }

    @Bean(name = "stompBrokerScheduler")
    public static TaskScheduler stompBrokerScheduler() {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix("stomp-heartbeat-");
        scheduler.initialize();
        return scheduler;
    }

    @Override
    public void registerStompEndpoints(StompEndpointRegistry registry) {
        var origins = auth.allowedOrigins() == null ? java.util.List.<String>of() : auth.allowedOrigins();
        registry.addEndpoint("/ws").setAllowedOrigins(origins.toArray(String[]::new));
    }

    @Override
    public void configureMessageBroker(MessageBrokerRegistry registry) {
        registry.enableSimpleBroker("/topic")
                .setHeartbeatValue(new long[]{10000, 10000})
                .setTaskScheduler(stompBrokerScheduler);
        registry.setApplicationDestinationPrefixes("/app");
        registry.setPreservePublishOrder(true);
    }

    @Override
    public void configureClientInboundChannel(ChannelRegistration registration) {
        registration.interceptors(interceptor);
    }
}
