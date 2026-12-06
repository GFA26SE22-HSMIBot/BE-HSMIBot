package com.hsmibot.workflow.mqtt;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

/** Keep slow background jobs on the shared scheduler from delaying Mission command scans. */
@Configuration(proxyBeanMethods=false)
@ConditionalOnProperty(name="app.robot.mqtt.enabled",havingValue="true")
class MqttOutboxScheduler {
    @Bean(name="missionOutboxScheduler",defaultCandidate=false)
    ThreadPoolTaskScheduler missionOutboxScheduler() {
        var scheduler=new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix("mission-outbox-");
        return scheduler;
    }
}
