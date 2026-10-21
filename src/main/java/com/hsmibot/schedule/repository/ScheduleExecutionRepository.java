package com.hsmibot.schedule.repository;
import com.hsmibot.schedule.entity.ScheduleExecution; import org.springframework.data.jpa.repository.JpaRepository; import java.time.LocalDateTime; import java.util.*;
public interface ScheduleExecutionRepository extends JpaRepository<ScheduleExecution,Long> { Optional<ScheduleExecution> findByScheduleScheduleIdAndScheduledAt(Long scheduleId,LocalDateTime scheduledAt); List<ScheduleExecution> findTop100ByScheduleScheduleIdOrderByScheduledAtDesc(Long scheduleId); }
