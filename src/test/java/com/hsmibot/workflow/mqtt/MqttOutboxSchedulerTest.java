package com.hsmibot.workflow.mqtt;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class MqttOutboxSchedulerTest {
    @Configuration(proxyBeanMethods = false)
    @EnableScheduling
    static class SchedulingTestConfig {
        static final CountDownLatch polled = new CountDownLatch(1);
        static final AtomicReference<String> pollThread = new AtomicReference<>();

        @Bean
        MqttCommandService commandService() {
            var service = mock(MqttCommandService.class);
            when(service.pending()).thenAnswer(ignored -> {
                pollThread.set(Thread.currentThread().getName());
                polled.countDown();
                return List.of();
            });
            return service;
        }

        @Bean MqttWire wire() { return mock(MqttWire.class); }
        @Bean MqttSettings settings() { return mock(MqttSettings.class); }
        @Bean(name = "taskScheduler")
        TaskScheduler sharedScheduler() {
            var scheduler = new ThreadPoolTaskScheduler();
            scheduler.setThreadNamePrefix("shared-scheduler-");
            return scheduler;
        }
    }

    @Test
    void enabledOutboxRunsOnDedicatedThread() {
        new ApplicationContextRunner()
            .withUserConfiguration(SchedulingTestConfig.class, MqttOutboxScheduler.class, MqttOutbox.class)
            .withPropertyValues("app.robot.mqtt.enabled=true", "app.robot.mqtt.scan-delay-ms=20")
            .run(context -> {
                assertThat(context).hasBean("missionOutboxScheduler");
                assertThat(SchedulingTestConfig.polled.await(2, TimeUnit.SECONDS)).isTrue();
                assertThat(SchedulingTestConfig.pollThread.get()).startsWith("mission-outbox-");
            });
    }
}
