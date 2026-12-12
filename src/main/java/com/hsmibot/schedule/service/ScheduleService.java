package com.hsmibot.schedule.service;

import com.hsmibot.common.api.ApiException;
import com.hsmibot.house.service.HouseAccess;
import com.hsmibot.house.service.HousePolicyService;
import com.hsmibot.mission.repository.MissionRepository;
import com.hsmibot.robot.entity.Robot;
import com.hsmibot.robot.repository.RobotRepository;
import com.hsmibot.schedule.dto.ScheduleDtos.DurationEstimate;
import com.hsmibot.schedule.dto.ScheduleDtos.Execution;
import com.hsmibot.schedule.dto.ScheduleDtos.View;
import com.hsmibot.schedule.dto.ScheduleDtos.Write;
import com.hsmibot.schedule.entity.Schedule;
import com.hsmibot.schedule.entity.ScheduleExecution;
import com.hsmibot.schedule.repository.ScheduleExecutionRepository;
import com.hsmibot.schedule.repository.ScheduleRepository;
import com.hsmibot.workflow.entity.Workflow;
import com.hsmibot.workflow.entity.WorkflowStatus;
import com.hsmibot.workflow.repository.WorkflowRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.DateTimeException;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

import static com.hsmibot.house.service.HouseAccess.error;

@Service
@RequiredArgsConstructor
public class ScheduleService {
    private static final int CATCH_UP_BATCH = 500;
    private static final int DEFAULT_GRACE_SECONDS = 300;
    private static final String DEFERRED = "ROBOT_BUSY_DEFERRED";
    private static final Set<String> UNAVAILABLE = Set.of("ROBOT_OFFLINE", "ROBOT_ERROR", "ROBOT_STATUS_UNKNOWN", "ROBOT_MODE_MAPPING");

    private final HouseAccess access;
    private final HousePolicyService policies;
    private final ScheduleRepository schedules;
    private final ScheduleExecutionRepository executions;
    private final MissionRepository missions;
    private final ScheduledMissionTrigger trigger;
    private final WorkflowRepository workflows;
    private final RobotRepository robots;
    private final ScheduleConflictGuard conflicts;
    private final ScheduleDurationEstimator durations;
    private final Clock clock;

    @Transactional
    public View create(Long accountId, Long houseId, Write request) {
        var house = access.lock(houseId);
        policies.require(accountId, houseId, HousePolicyService.Permission.WORKFLOW_MANAGE);
        var schedule = new Schedule();
        schedule.setHouse(house);
        schedule.setCreatedByAccountId(accountId);
        apply(schedule, request, houseId);
        checkConflicts(schedule, houseId);
        return view(schedules.save(schedule));
    }

    @Transactional(readOnly = true)
    public Page<View> list(Long accountId, Long houseId, Pageable page) {
        return list(accountId, houseId, null, null, page);
    }

    @Transactional(readOnly = true)
    public Page<View> list(Long accountId, Long houseId, String status, String search, Pageable page) {
        access.member(accountId, houseId);
        Pageable deterministicPage = withTieBreaker(page, "scheduleId");
        boolean hasStatus = status != null && !status.isBlank();
        boolean hasSearch = search != null && !search.isBlank();
        if (!hasStatus && !hasSearch) {
            return schedules.findByHouseHouseId(houseId, deterministicPage).map(this::view);
        }
        org.springframework.data.jpa.domain.Specification<Schedule> spec = (root, query, cb) -> {
            var predicates = new java.util.ArrayList<jakarta.persistence.criteria.Predicate>();
            predicates.add(cb.equal(root.get("house").get("houseId"), houseId));
            if (hasStatus) {
                predicates.add(cb.equal(root.get("status"), status.trim().toUpperCase(java.util.Locale.ROOT)));
            }
            if (hasSearch) {
                String pattern = "%" + search.trim().toLowerCase(java.util.Locale.ROOT) + "%";
                predicates.add(cb.or(
                    cb.like(cb.lower(root.get("scheduleName")), pattern),
                    cb.like(cb.lower(cb.coalesce(root.get("description"), "")), pattern)
                ));
            }
            return cb.and(predicates.toArray(jakarta.persistence.criteria.Predicate[]::new));
        };
        return schedules.findAll(spec, deterministicPage).map(this::view);
    }

    @Transactional(readOnly = true)
    public View get(Long accountId, Long houseId, Long id) {
        access.member(accountId, houseId);
        return view(schedules.findByHouseHouseIdAndScheduleId(houseId, id).orElseThrow(ScheduleService::notFound));
    }

    @Transactional(readOnly = true)
    public DurationEstimate durationEstimate(Long accountId, Long houseId, Long workflowId, Long robotId) {
        access.member(accountId, houseId);
        activeWorkflow(houseId, workflowId);
        return durations.estimate(fixedRobot(houseId, robotId), workflowId);
    }

    @Transactional
    public View update(Long accountId, Long houseId, Long id, Write request) {
        return update(accountId, houseId, id, request, false);
    }

    @Transactional
    public View update(Long accountId, Long houseId, Long id, Write request, boolean applyWhileActive) {
        var schedule = lockForOwner(accountId, houseId, id);
        boolean active = "ACTIVE".equals(schedule.getStatus()) && Boolean.TRUE.equals(schedule.getEnabled());
        if (active && !applyWhileActive)
            throw error(409, "SCHEDULE_ACTIVE_EDIT_DENIED", "Tạm dừng lịch trước khi sửa.");
        var before = view(schedule);
        apply(schedule, request, houseId);
        boolean wasWaiting = DEFERRED.equals(before.lastError()) && before.nextRunAt() != null;
        boolean stopWaiting = wasWaiting && schedule.getBusyDelaySeconds() == 0;
        if (active && schedule.getEnabled() && !stopWaiting && sameRecurrence(before, schedule)) {
            schedule.setNextRunAt(before.nextRunAt());
            schedule.setRetryCount(Math.min(before.retryCount(), schedule.getMaxRetries()));
        } else if (wasWaiting) {
            var pending = executions.findByScheduleScheduleIdAndScheduledAt(id, before.nextRunAt()).orElse(null);
            skip(schedule, before.nextRunAt(), pending, "SCHEDULE_UPDATED");
        }
        checkConflicts(schedule, houseId);
        return view(schedule);
    }

    private static boolean sameRecurrence(View before, Schedule after) {
        boolean samePattern = "CRON".equals(after.getScheduleType())
            ? Objects.equals(before.cronExpression(), after.getCronExpression())
            : Objects.equals(before.repeatInterval(), after.getRepeatInterval());
        return Objects.equals(before.workflowId(), after.getWorkflow().getWorkflowId())
            && Objects.equals(before.robotId(), after.getRobotId())
            && Objects.equals(before.scheduleType(), after.getScheduleType())
            && samePattern
            && Objects.equals(before.timezone(), after.getTimezone())
            && Objects.equals(before.startAt(), after.getStartAt())
            && Objects.equals(before.endAt(), after.getEndAt());
    }

    @Transactional
    public View toggle(Long accountId, Long houseId, Long id, boolean enabled) {
        var schedule = lockForOwner(accountId, houseId, id);
        if (enabled) {
            activeWorkflow(houseId, schedule.getWorkflow() == null ? null : schedule.getWorkflow().getWorkflowId());
            schedule.setRobotId(fixedRobot(houseId, schedule.getRobotId()));
            if (!"ACTIVE".equals(schedule.getStatus()) || !Boolean.TRUE.equals(schedule.getEnabled())) {
                schedule.setEnabled(true);
                schedule.setStatus("ACTIVE");
                schedule.setRetryCount(0);
                schedule.setNextRunAt(firstUpcoming(schedule));
            }
            checkConflicts(schedule, houseId);
        } else {
            if (DEFERRED.equals(schedule.getLastError()) && schedule.getNextRunAt() != null) {
                var pending = executions.findByScheduleScheduleIdAndScheduledAt(id, schedule.getNextRunAt()).orElse(null);
                skip(schedule, schedule.getNextRunAt(), pending, "SCHEDULE_PAUSED");
            }
            schedule.setEnabled(false);
            schedule.setStatus("PAUSED");
        }
        return view(schedule);
    }

    @Transactional
    public void delete(Long accountId, Long houseId, Long id) {
        var schedule = lockForOwner(accountId, houseId, id);
        if (!executions.findTop100ByScheduleScheduleIdOrderByScheduledAtDesc(id).isEmpty())
            throw error(409, "SCHEDULE_HAS_HISTORY", "Lịch đã có lịch sử. Hãy tạm dừng lịch.");
        schedules.delete(schedule);
    }

    @Transactional(readOnly = true)
    public List<Execution> history(Long accountId, Long houseId, Long id) {
        get(accountId, houseId, id);
        return executions.findTop100ByScheduleScheduleIdOrderByScheduledAtDesc(id).stream().map(this::execution).toList();
    }

    @Transactional(readOnly = true)
    public Page<Execution> historyPage(Long accountId, Long houseId, Long id, Pageable page) {
        get(accountId, houseId, id);
        return executions.findByScheduleScheduleId(id, withTieBreaker(page, "executionId")).map(this::execution);
    }

    private static Pageable withTieBreaker(Pageable page, String tieBreakerField) {
        if (page == null || page.isUnpaged()) return page;
        Sort sort = page.getSort();
        if (sort.isUnsorted()) {
            return PageRequest.of(page.getPageNumber(), page.getPageSize(), Sort.by(Sort.Direction.DESC, tieBreakerField));
        }
        if (sort.getOrderFor(tieBreakerField) != null) return page;
        Sort.Direction primary = sort.iterator().next().getDirection();
        return PageRequest.of(page.getPageNumber(), page.getPageSize(), sort.and(Sort.by(primary, tieBreakerField)));
    }

    private Schedule lockForOwner(Long accountId, Long houseId, Long id) {
        policies.require(accountId, houseId, HousePolicyService.Permission.WORKFLOW_MANAGE);
        // The worker holds the Schedule row while its separate Mission transaction locks the House.
        var schedule = schedules.lockInHouse(houseId, id).orElseThrow(ScheduleService::notFound);
        access.lock(houseId);
        policies.require(accountId, houseId, HousePolicyService.Permission.WORKFLOW_MANAGE);
        return schedule;
    }

    private void checkConflicts(Schedule schedule, Long houseId) {
        if (Boolean.TRUE.equals(schedule.getEnabled()) && schedule.getNextRunAt() != null) {
            boolean onlyRobot = robots.findByHouseHouseIdOrderByRobotId(houseId).size() == 1;
            conflicts.check(schedule, houseId, onlyRobot, now());
        }
    }

    private void apply(Schedule schedule, Write request, Long houseId) {
        String type = upperOr(request.scheduleType(), "CRON");
        String selection = upperOr(request.robotSelection(), "FIXED");
        String misfire = upperOr(request.misfirePolicy(), "SKIP");
        String timezone = request.timezone() == null ? "Asia/Ho_Chi_Minh" : request.timezone();
        ZoneId zone;
        try {
            zone = ZoneId.of(timezone);
        } catch (DateTimeException e) {
            throw error(400, "INVALID_TIMEZONE", "Timezone phải là IANA ZoneId hợp lệ.");
        }
        if (!Set.of("CRON", "INTERVAL").contains(type))
            throw error(400, "INVALID_SCHEDULE_TYPE", "scheduleType chỉ nhận CRON hoặc INTERVAL.");
        if (!"FIXED".equals(selection))
            throw error(400, "INVALID_ROBOT_SELECTION", "robotSelection chỉ nhận FIXED.");
        if ("CRON".equals(type) && !CronExpression.isValidExpression(request.cronExpression()))
            throw error(400, "INVALID_CRON", "cronExpression không hợp lệ.");
        if ("INTERVAL".equals(type) && (request.repeatInterval() == null || request.repeatInterval() < 1))
            throw error(400, "INVALID_REPEAT_INTERVAL", "INTERVAL cần repeatInterval dương.");
        if (!Set.of("SKIP", "FIRE_NOW").contains(misfire))
            throw error(400, "INVALID_MISFIRE_POLICY", "misfirePolicy chỉ nhận SKIP hoặc FIRE_NOW.");
        var start = toUtc(request.startAt(), zone);
        var end = toUtc(request.endAt(), zone);
        if (start != null && end != null && !end.isAfter(start))
            throw error(400, "INVALID_SCHEDULE_WINDOW", "Thời điểm kết thúc phải sau thời điểm bắt đầu.");

        schedule.setWorkflow(activeWorkflow(houseId, request.workflowId()));
        schedule.setRobotId(fixedRobot(houseId, request.robotId()));
        schedule.setScheduleName(request.name());
        schedule.setDescription(request.description());
        schedule.setScheduleType(type);
        schedule.setRobotSelection("FIXED");
        schedule.setCronExpression(request.cronExpression());
        schedule.setTimezone(timezone);
        schedule.setStartAt(start);
        schedule.setEndAt(end);
        schedule.setRepeatInterval(request.repeatInterval());
        schedule.setEnabled(request.enabled() == null || request.enabled());
        schedule.setStatus(schedule.getEnabled() ? "ACTIVE" : "PAUSED");
        schedule.setMisfirePolicy(misfire);
        schedule.setMaxRetries(request.maxRetries() == null ? 0 : request.maxRetries());
        if (request.busyDelaySeconds() != null) schedule.setBusyDelaySeconds(request.busyDelaySeconds());
        schedule.setRetryCount(0);
        schedule.setNextRunAt(schedule.getEnabled() ? firstUpcoming(schedule) : null);
    }

    @Transactional
    public void processDue() {
        for (var schedule : schedules.lockDue(now(), 50)) catchUp(schedule);
    }

    private void catchUp(Schedule schedule) {
        var recurrence = new ScheduleRecurrence(schedule);
        for (int remaining = CATCH_UP_BATCH; remaining > 0; remaining--) {
            var occurrence = schedule.getNextRunAt();
            if (occurrence == null || occurrence.isAfter(now())) return;
            if (schedule.getEndAt() != null && !occurrence.isBefore(schedule.getEndAt())) {
                advance(schedule, null);
                return;
            }
            var next = recurrence.nextAfter(occurrence);
            if (!processOccurrence(schedule, occurrence, next)) return;
            advance(schedule, next);
        }
    }

    /** A false result keeps the current occurrence pending until the next poll. */
    private boolean processOccurrence(Schedule schedule, LocalDateTime occurrence, LocalDateTime next) {
        var entry = executions.findByScheduleScheduleIdAndScheduledAt(schedule.getScheduleId(), occurrence).orElse(null);
        if (entry != null && !"FAILED".equals(entry.getStatus())) return true;
        // Preserve configured failure retries for existing schedules using the default skip policy.
        var deadline = entry != null && schedule.getBusyDelaySeconds() == 0 ? null : deadline(schedule, occurrence, next);
        Long robotId = resolveRobotId(schedule);
        Long owner = schedule.getHouse().getOwnerAccount().getAccountId();
        String key = key(schedule, occurrence);

        // Recover a Mission that committed before its separate Schedule history transaction did.
        if (robotId != null) {
            var prior = missions.findByRobotRobotIdAndRequestedByAccountIdAndRequestKey(robotId, owner, key);
            if (prior.isPresent()) {
                triggered(schedule, occurrence, entry, prior.get().getMissionId());
                return true;
            }
        }
        if (deadline != null && !now().isBefore(deadline)) {
            expireOccurrence(schedule, occurrence, entry);
            return true;
        }
        if (entry != null) {
            if (entry.getAttempt() > schedule.getMaxRetries()) return true;
            if (entry.getCompletedAt() != null && now().isBefore(entry.getCompletedAt().plusSeconds(60))) return false;
        }
        if (robotId == null) {
            skip(schedule, occurrence, entry, "ROBOT_STATUS_UNKNOWN");
            return true;
        }
        Long missionId;
        try {
            missionId = trigger.trigger(owner, schedule.getHouse().getHouseId(), robotId,
                schedule.getWorkflow().getWorkflowId(), schedule.getScheduleName(), key, deadline);
        } catch (ApiException e) {
            if ("ROBOT_BUSY".equals(e.code())) {
                if (schedule.getBusyDelaySeconds() > 0 && now().isBefore(deadline)) {
                    schedule.setLastError(DEFERRED);
                    return false;
                }
                skip(schedule, occurrence, entry, schedule.getBusyDelaySeconds() > 0 ? "ROBOT_BUSY_DELAY_EXPIRED" : "ROBOT_BUSY");
                return true;
            }
            if ("SCHEDULE_TRIGGER_WINDOW_EXPIRED".equals(e.code())) {
                expireOccurrence(schedule, occurrence, entry);
                return true;
            }
            if (UNAVAILABLE.contains(e.code()) || "ROBOT_NOT_FOUND".equals(e.code())) {
                skip(schedule, occurrence, entry, "ROBOT_NOT_FOUND".equals(e.code()) ? "ROBOT_STATUS_UNKNOWN" : e.code());
                return true;
            }
            return failed(schedule, occurrence, entry, e.getMessage());
        } catch (RuntimeException e) {
            return failed(schedule, occurrence, entry, e.getMessage());
        }
        triggered(schedule, occurrence, entry, missionId);
        return true;
    }

    private LocalDateTime deadline(Schedule schedule, LocalDateTime occurrence, LocalDateTime next) {
        int seconds = schedule.getBusyDelaySeconds();
        var until = occurrence.plusSeconds(seconds > 0 ? seconds : DEFAULT_GRACE_SECONDS);
        if (seconds > 0 && next != null && next.isBefore(until)) until = next;
        var end = schedule.getEndAt();
        return end != null && end.isBefore(until) ? end : until;
    }

    private void expireOccurrence(Schedule schedule, LocalDateTime occurrence, ScheduleExecution entry) {
        if (DEFERRED.equals(schedule.getLastError())) {
            skip(schedule, occurrence, entry, "ROBOT_BUSY_DELAY_EXPIRED");
        } else if (entry == null) {
            skip(schedule, occurrence, null, "MISFIRE_WINDOW_EXPIRED");
        } else {
            schedule.setRetryCount(0);
        }
    }

    private void triggered(Schedule schedule, LocalDateTime occurrence, ScheduleExecution entry, Long missionId) {
        missions.findById(missionId).orElseThrow().setSchedule(schedule);
        var result = row(schedule, occurrence, entry);
        result.setMissionId(missionId);
        close(result, "TRIGGERED", null);
        schedule.setLastRunAt(occurrence);
        schedule.setLastError(null);
        schedule.setRetryCount(0);
    }

    private boolean failed(Schedule schedule, LocalDateTime occurrence, ScheduleExecution entry, String reason) {
        var result = row(schedule, occurrence, entry);
        close(result, "FAILED", reason);
        schedule.setLastError(reason);
        boolean done = result.getAttempt() > schedule.getMaxRetries();
        schedule.setRetryCount(done ? 0 : result.getAttempt());
        return done;
    }

    private void skip(Schedule schedule, LocalDateTime occurrence, ScheduleExecution entry, String reason) {
        close(row(schedule, occurrence, entry), "SKIPPED", reason);
        schedule.setLastError(reason);
        schedule.setRetryCount(0);
    }

    private ScheduleExecution row(Schedule schedule, LocalDateTime occurrence, ScheduleExecution existing) {
        if (existing != null) {
            existing.setAttempt(existing.getAttempt() + 1);
            return existing;
        }
        var fresh = new ScheduleExecution();
        fresh.setSchedule(schedule);
        fresh.setScheduledAt(occurrence);
        fresh.setIdempotencyKey(key(schedule, occurrence));
        fresh.setAttempt(1);
        fresh.setCreatedAt(now());
        return fresh;
    }

    private void close(ScheduleExecution entry, String status, String reason) {
        entry.setStatus(status);
        entry.setErrorMessage(reason);
        entry.setCompletedAt(now());
        executions.save(entry);
    }

    private void advance(Schedule schedule, LocalDateTime next) {
        schedule.setNextRunAt(next);
        if (next == null) {
            schedule.setStatus("EXPIRED");
            schedule.setEnabled(false);
        }
    }

    private LocalDateTime firstUpcoming(Schedule schedule) {
        var now = now();
        var start = schedule.getStartAt();
        return new ScheduleRecurrence(schedule).nextAfter(start != null && start.isAfter(now) ? start.minusNanos(1) : now);
    }

    private Workflow activeWorkflow(Long houseId, Long workflowId) {
        if (workflowId == null) throw error(400, "WORKFLOW_REQUIRED", "Cần workflowId.");
        var workflow = workflows.findByHouseHouseIdAndWorkflowId(houseId, workflowId)
            .filter(w -> !Workflow.hidden(w))
            .orElseThrow(() -> error(404, "WORKFLOW_NOT_FOUND", "Workflow không thuộc House."));
        if (workflow.getStatus() != WorkflowStatus.ACTIVE)
            throw error(409, "WORKFLOW_NOT_ACTIVE", "Workflow phải ACTIVE.");
        return workflow;
    }

    private Long fixedRobot(Long houseId, Long requestedId) {
        if (requestedId != null) {
            return robots.findByRobotIdAndHouseHouseId(requestedId, houseId)
                .orElseThrow(() -> error(404, "ROBOT_NOT_FOUND", "Robot không thuộc House.")).getRobotId();
        }
        var choice = robots.findByHouseHouseIdOrderByRobotId(houseId);
        if (choice.isEmpty()) throw error(409, "ROBOT_NOT_FOUND", "Nhà chưa có Robot.");
        if (choice.size() != 1) throw error(409, "ROBOT_NOT_UNIQUE", "Hãy chọn Robot cho lịch này.");
        return choice.getFirst().getRobotId();
    }

    private Long resolveRobotId(Schedule schedule) {
        if (schedule.getRobotId() != null) return schedule.getRobotId();
        var robotsInHouse = robots.findByHouseHouseIdOrderByRobotId(schedule.getHouse().getHouseId());
        return robotsInHouse.size() == 1 ? robotsInHouse.getFirst().getRobotId() : null;
    }

    private LocalDateTime now() { return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC); }
    private static LocalDateTime toUtc(LocalDateTime value, ZoneId zone) {
        return value == null ? null : value.atZone(zone).withZoneSameInstant(ZoneOffset.UTC).toLocalDateTime();
    }
    private static String upperOr(String value, String fallback) {
        return value == null ? fallback : value.toUpperCase(Locale.ROOT);
    }
    private static String key(Schedule schedule, LocalDateTime occurrence) {
        return "schedule:" + schedule.getScheduleId() + ":" + occurrence;
    }
    private static ApiException notFound() { return error(404, "SCHEDULE_NOT_FOUND", "Không tìm thấy Schedule trong House."); }

    private View view(Schedule s) {
        return new View(s.getScheduleId(), s.getHouse().getHouseId(), s.getWorkflow() == null ? null : s.getWorkflow().getWorkflowId(),
            s.getRobotId(), s.getScheduleName(), s.getDescription(), s.getScheduleType(), s.getRobotSelection(), s.getTimezone(),
            s.getStartAt(), s.getEndAt(), s.getRepeatInterval(), s.getCronExpression(), s.getEnabled(), s.getStatus(),
            s.getMisfirePolicy(), s.getMaxRetries(), s.getRetryCount(), s.getNextRunAt(), s.getLastRunAt(), s.getLastError(),
            s.getBusyDelaySeconds());
    }

    private Execution execution(ScheduleExecution e) {
        return new Execution(e.getExecutionId(), e.getSchedule().getScheduleId(), e.getScheduledAt(), e.getMissionId(),
            e.getIdempotencyKey(), e.getStatus(), e.getAttempt(), e.getErrorMessage(), e.getCreatedAt(), e.getCompletedAt());
    }
}
