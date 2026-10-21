package com.hsmibot.schedule.service;
import org.springframework.scheduling.annotation.Scheduled; import org.springframework.stereotype.Component; import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
@Component @ConditionalOnProperty(name="app.schedule.enabled",havingValue="true",matchIfMissing=true)
public class ScheduleWorker { private final ScheduleService service; public ScheduleWorker(ScheduleService service){this.service=service;} @Scheduled(fixedDelayString="${app.schedule.poll-delay:15000}") public void poll(){service.processDue();} }
