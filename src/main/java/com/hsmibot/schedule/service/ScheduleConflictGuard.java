package com.hsmibot.schedule.service;

import com.hsmibot.common.api.ApiException;
import com.hsmibot.schedule.entity.Schedule;
import com.hsmibot.schedule.repository.ScheduleRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

@Component
class ScheduleConflictGuard {
    private static final int LOOKAHEAD_DAYS = 90;
    private static final DateTimeFormatter DISPLAY_TIME = DateTimeFormatter.ofPattern("dd/MM/uuuu HH:mm:ss");

    private final ScheduleRepository schedules;
    private final ScheduleDurationEstimator durations;

    ScheduleConflictGuard(ScheduleRepository schedules, ScheduleDurationEstimator durations) {
        this.schedules = schedules;
        this.durations = durations;
    }

    /** Called under the House lock to serialize decisions for concurrently enabled schedules. */
    void check(Schedule candidate, Long houseId, boolean includeLegacy, LocalDateTime now) {
        var repeat = new ScheduleRecurrence(candidate);
        var first = repeat.atOrAfter(candidate.getNextRunAt(), now);
        if (first == null) return;

        Long robotId = candidate.getRobotId();
        Map<Long, Long> reservations = new HashMap<>();
        long duration = reservation(candidate, robotId, reservations);
        var through = first.plusDays(LOOKAHEAD_DAYS);
        var others = schedules.activeForRobot(houseId, robotId, includeLegacy).stream()
            .filter(other -> !Objects.equals(other.getScheduleId(), candidate.getScheduleId()))
            .filter(other -> other.getWorkflow() != null)
            .map(other -> new Window(other, reservation(other, robotId, reservations)))
            .toList();

        LocalDateTime previousEnd = null;
        LocalDateTime previous = null;
        for (var start = first; start != null && start.isBefore(through); start = repeat.nextAfter(start)) {
            if (previousEnd != null && start.isBefore(previousEnd)) {
                throw conflict(candidate, candidate, start, previous, previousEnd, duration, true);
            }
            var end = start.plusSeconds(duration);
            for (var other : others) {
                // Intervals are half open. An earlier occurrence ending exactly at start is allowed.
                var otherStart = other.firstAtOrAfter(start.minusSeconds(other.seconds).plusNanos(1));
                if (otherStart != null && otherStart.isBefore(end)) {
                    throw conflict(candidate, other.schedule, start, otherStart,
                        otherStart.plusSeconds(other.seconds), other.seconds, false);
                }
            }
            previousEnd = end;
            previous = start;
        }
    }

    private long reservation(Schedule schedule, Long robotId, Map<Long, Long> cache) {
        return cache.computeIfAbsent(schedule.getWorkflow().getWorkflowId(),
            workflow -> durations.estimate(robotId, workflow).reservationSeconds());
    }

    private ApiException conflict(Schedule candidate, Schedule other, LocalDateTime start, LocalDateTime otherStart,
                                  LocalDateTime suggested, long spacing, boolean sameSchedule) {
        var details = new LinkedHashMap<String, String>();
        if (other.getScheduleId() != null) details.put("conflictingScheduleId", other.getScheduleId().toString());
        details.put("conflictingScheduleName", other.getScheduleName());
        details.put("candidateAt", start.atOffset(ZoneOffset.UTC).toString());
        details.put("conflictingAt", otherStart.atOffset(ZoneOffset.UTC).toString());
        details.put("suggestedStartAt", suggested.atOffset(ZoneOffset.UTC).toString());
        details.put("minimumGapSeconds", Long.toString(spacing));
        details.put("sameSchedule", Boolean.toString(sameSchedule));
        String message = sameSchedule
            ? "Hai lượt của lịch này quá gần nhau. Hãy để cách nhau ít nhất " + spacing + " giây."
            : "Trùng với lịch “" + other.getScheduleName() + "”. Có thể đặt lượt này từ "
              + suggested.atOffset(ZoneOffset.UTC).atZoneSameInstant(ZoneId.of(candidate.getTimezone()))
                  .format(DISPLAY_TIME) + " (" + candidate.getTimezone() + ").";
        return new ApiException(HttpStatus.CONFLICT, "SCHEDULE_CONFLICT", message, details);
    }

    private static final class Window {
        private final Schedule schedule;
        private final ScheduleRecurrence recurrence;
        private final long seconds;
        private LocalDateTime next;

        private Window(Schedule schedule, long seconds) {
            this.schedule = schedule;
            this.recurrence = new ScheduleRecurrence(schedule);
            this.seconds = seconds;
            this.next = schedule.getNextRunAt();
        }

        private LocalDateTime firstAtOrAfter(LocalDateTime from) {
            if (next != null && next.isBefore(from)) next = recurrence.atOrAfter(next, from);
            return next;
        }
    }
}
