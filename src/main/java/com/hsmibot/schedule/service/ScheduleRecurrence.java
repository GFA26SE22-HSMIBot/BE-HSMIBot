package com.hsmibot.schedule.service;

import com.hsmibot.schedule.entity.Schedule;
import org.springframework.scheduling.support.CronExpression;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;

/** Shared recurrence rules for the worker and the calendar check. Times in the database are UTC. */
final class ScheduleRecurrence {
    private final Integer interval;
    private final CronExpression cron;
    private final ZoneId zone;
    private final LocalDateTime end;

    ScheduleRecurrence(Schedule schedule) {
        boolean fixedInterval = "INTERVAL".equals(schedule.getScheduleType());
        interval = fixedInterval ? schedule.getRepeatInterval() : null;
        cron = fixedInterval ? null : CronExpression.parse(schedule.getCronExpression());
        zone = ZoneId.of(schedule.getTimezone());
        end = schedule.getEndAt();
    }

    LocalDateTime nextAfter(LocalDateTime from) {
        if (interval != null) return beforeEnd(from.plusSeconds(interval));
        var next = cron.next(from.atZone(ZoneOffset.UTC).withZoneSameInstant(zone));
        return beforeEnd(next == null ? null : next.withZoneSameInstant(ZoneOffset.UTC).toLocalDateTime());
    }

    /** Jump directly into a time window while preserving the phase of an existing interval. */
    LocalDateTime atOrAfter(LocalDateTime anchor, LocalDateTime from) {
        if (!anchor.isBefore(from)) return beforeEnd(anchor);
        if (interval == null) return nextAfter(from.minusNanos(1));
        long wholeIntervals = Duration.between(anchor, from).dividedBy(Duration.ofSeconds(interval));
        var result = anchor.plusSeconds(wholeIntervals * interval);
        return beforeEnd(result.isBefore(from) ? result.plusSeconds(interval) : result);
    }

    private LocalDateTime beforeEnd(LocalDateTime time) {
        return time == null || end != null && !time.isBefore(end) ? null : time;
    }
}
