package com.hsmibot.workflow.mqtt;

import org.springframework.context.annotation.*;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

@Configuration(proxyBeanMethods=false)
public class NavigationScheduling {
    // Keep the 50 ms loop off the existing outbox/maintenance scheduler. Other jobs retain
    // Boot's default scheduler because this qualified bean is not a default candidate.
    @Bean(name="navigationScheduler",defaultCandidate=false)
    ThreadPoolTaskScheduler navigationScheduler() {
        var scheduler=new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1); scheduler.setThreadNamePrefix("mqtt-navigation-");
        return scheduler;
    }
}
