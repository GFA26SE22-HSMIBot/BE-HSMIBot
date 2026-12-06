package com.hsmibot.mission.execution;

import com.zaxxer.hikari.HikariDataSource;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.concurrent.TimeUnit;

/** Read-only, opt-in pool sampling for Mission latency diagnosis. */
@Component @RequiredArgsConstructor
@ConditionalOnProperty(name="app.mission.latency.pool-log-enabled",havingValue="true")
public class MissionPoolTiming {
    private static final Logger log=LoggerFactory.getLogger(MissionPoolTiming.class);
    private final HikariDataSource dataSource;
    private final MeterRegistry meters;

    @Scheduled(fixedDelayString="${app.mission.latency.pool-log-interval-ms:5000}")
    public void sample() {
        var pool=dataSource.getHikariPoolMXBean();
        if(pool==null)return;
        Timer acquire=meters.find("hikaricp.connections.acquire").timer();
        log.info("mission_pool_timing active={} idle={} pending={} total={} acquireCount={} acquireTotalMs={} acquireMaxMs={}",
            pool.getActiveConnections(),pool.getIdleConnections(),pool.getThreadsAwaitingConnection(),pool.getTotalConnections(),
            acquire==null?-1:acquire.count(),acquire==null?-1:Math.round(acquire.totalTime(TimeUnit.MILLISECONDS)),
            acquire==null?-1:Math.round(acquire.max(TimeUnit.MILLISECONDS)));
    }
}
